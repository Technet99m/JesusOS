package org.jesusos.testtarget;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserHandle;
import android.text.InputType;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.List;

/**
 * Lets the same-signed Phone Use demo fill in this one form while a Stop bar is visible.
 *
 * <p>Runs entirely on the UI thread. Checking the screen and acting on it cannot interleave with
 * Stop, user input or navigation, and nothing acts after the session ends.
 */
public final class PhoneUseBridge extends Service
        implements Application.ActivityLifecycleCallbacks, DisplayManager.DisplayListener {
    private static final String CONTROLLER = "org.jesusos.phoneuse";
    private static final long LIMIT_MS = 125_000;

    /** How long the form may take to come to the front when Phone Use wants to read it. */
    private static final long HANDOFF_MS = 5_000;

    // Keep in sync with ControlService in Phone Use.
    private static final int OPEN = 1;
    private static final int OBSERVE = 2;
    private static final int FILL = 3;
    private static final int ASK = 4;
    private static final int SUBMIT = 5;
    private static final int CLOSE = 6;
    private static final int OPENED = 11;
    private static final int OBSERVED = 12;
    private static final int ACTED = 13;
    private static final int STOPPED = 14;

    private static PhoneUseBridge instance;

    private final Handler handler = new Handler(Looper.getMainLooper(), this::receive);
    private final Runnable expire = () -> stop("EXPIRED");

    private final Runnable late = () -> stop("LEFT");
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    stop("LOCKED");
                }
            };

    private Messenger client;
    private IBinder.DeathRecipient death;
    private String session;
    private Gate gate;
    private MainActivity form;
    private int windows;
    private int rotation;
    private boolean resumed;
    private boolean wantsLook;
    private boolean filled;
    private boolean asking;
    private String confirmable;
    private boolean submitted;
    private View banner;

    /** Issues a revision for one look at the screen and accepts it for at most one input. */
    static final class Gate {
        private static final int MAX_TEXT = 240;

        /** The rules Phone Use applies to consented text, so that a fill cannot bypass them. */
        static boolean isFillable(String text) {
            if (text == null || text.trim().isEmpty() || text.length() > MAX_TEXT) return false;
            return text.codePoints()
                    .noneMatch(
                            c -> {
                                switch (Character.getType(c)) {
                                    case Character.CONTROL:
                                    case Character.FORMAT:
                                    case Character.LINE_SEPARATOR:
                                    case Character.PARAGRAPH_SEPARATOR:
                                    case Character.PRIVATE_USE:
                                    case Character.SURROGATE:
                                    case Character.UNASSIGNED:
                                        return true;
                                    default:
                                        return false;
                                }
                            });
        }

        private long latest;
        private Object seen;

        long issue(Object screen) {
            seen = screen;
            return ++latest;
        }

        boolean claim(long revision, Object screen) {
            boolean ok = seen != null && revision == latest && seen.equals(screen);
            seen = null;
            return ok;
        }
    }

    /** Any touch or key press, including on Stop, hands control back before it is delivered. */
    static boolean onUserInput(Activity activity) {
        if (instance == null || instance.form != activity || instance.client == null) return false;
        instance.stop("USER");
        return true;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        getApplication().registerActivityLifecycleCallbacks(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return Build.VERSION.SDK_INT >= 34 ? new Messenger(handler).getBinder() : null;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        stop("LOST"); // Also covers a controller crash.
        return false;
    }

    @Override
    public void onDestroy() {
        stop("LOST");
        getApplication().unregisterActivityLifecycleCallbacks(this);
        instance = null;
        super.onDestroy();
    }

    /** Checked for every message, in addition to the signature permission on the service. */
    private boolean isController(int uid) {
        PackageManager pm = getPackageManager();
        String[] packages = pm.getPackagesForUid(uid);
        if (packages == null || packages.length != 1 || !CONTROLLER.equals(packages[0])) {
            return false;
        }
        int flags;
        try {
            flags = pm.getApplicationInfo(CONTROLLER, 0).flags;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        return (flags & ApplicationInfo.FLAG_TEST_ONLY) != 0
                && UserHandle.getUserHandleForUid(uid).equals(Process.myUserHandle())
                && pm.checkSignatures(Process.myUid(), uid) == PackageManager.SIGNATURE_MATCH;
    }

    private boolean receive(Message message) {
        Bundle data = message.getData();
        String sender = data.getString("session");
        if (message.replyTo == null || sender == null || !isController(message.sendingUid)) {
            return true;
        }
        if (message.what == OPEN) {
            open(message.replyTo, sender);
            return true;
        }
        if (client == null || !sender.equals(session) || !client.equals(message.replyTo)) {
            return true;
        }
        switch (message.what) {
            case OBSERVE:
                wantsLook = true;
                handler.removeCallbacks(late);
                handler.postDelayed(late, HANDOFF_MS);
                look();
                break;
            case FILL:
            case ASK:
            case SUBMIT:
                act(message.what, data);
                break;
            case CLOSE:
                end();
                break;
            default:
                break;
        }
        return true;
    }

    private void open(Messenger controller, String name) {
        stop("LOST");
        client = controller;
        session = name;
        gate = new Gate();
        handler.postDelayed(expire, LIMIT_MS);
        registerReceiver(
                screenOff,
                new IntentFilter(Intent.ACTION_SCREEN_OFF),
                Context.RECEIVER_NOT_EXPORTED);
        getSystemService(DisplayManager.class).registerDisplayListener(this, handler);
        // Runs on a binder thread, and can arrive after this session was replaced.
        death =
                () ->
                        handler.post(
                                () -> {
                                    if (client == controller) stop("LOST");
                                });
        try {
            controller.getBinder().linkToDeath(death, 0);
        } catch (RemoteException e) {
            death = null;
            end();
            return;
        }
        if (isLocked()) {
            stop("LOCKED");
        } else {
            reply(OPENED, new Bundle());
        }
    }

    private boolean isLocked() {
        return !getSystemService(PowerManager.class).isInteractive()
                || getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    /** Includes half turns, which neither recreate the form nor change its configuration. */
    private boolean isRotated() {
        Display display = form.getDisplay();
        return display == null || display.getRotation() != rotation;
    }

    /** Why the form is no longer in front. */
    private String away() {
        if (isLocked()) return "LOCKED";
        return form != null && (form.isChangingConfigurations() || isRotated()) ? "STALE" : "LEFT";
    }

    /** Answers a pending look once the form is in front with the Stop bar visible. */
    private void look() {
        if (client == null || !wantsLook) return;
        if (isLocked()) {
            stop("LOCKED");
            return;
        }
        if (!isReady()) return;
        wantsLook = false;
        handler.removeCallbacks(late);
        String problem = problem();
        if (problem != null) {
            stop(problem);
            return;
        }
        Bundle data = new Bundle();
        data.putLong("revision", gate.issue(screen()));
        data.putInt("window", windows);
        data.putString("draft", feedback().getText().toString());
        data.putString("status", text(R.id.status));
        data.putInt("submissions", form.submissions);
        reply(OBSERVED, data);
    }

    private void act(int action, Bundle data) {
        String problem = isReady() ? problem() : away();
        if (problem == null && !gate.claim(data.getLong("revision"), screen())) problem = "STALE";
        if (problem != null) {
            stop(problem);
            return;
        }
        String draft = feedback().getText().toString();
        String text = data.getString("text");
        if (action == FILL && !filled && draft.isEmpty() && Gate.isFillable(text)) {
            filled = true;
            show(feedback());
            feedback().setText(text);
            if (feedback().getText().toString().equals(text)) {
                reply(ACTED, new Bundle());
            } else {
                stop("CHANGED");
            }
        } else if (action == ASK && filled && confirmable == null) {
            confirmable = draft;
            ask(data.getParcelable("confirm", PendingIntent.class));
        } else if (action == SUBMIT
                && !submitted
                && draft.equals(confirmable)
                && draft.equals(text)) {
            submitted = true;
            View submit = form.findViewById(R.id.submit);
            show(submit);
            submit.performClick();
            reply(ACTED, new Bundle());
        } else {
            stop("CHANGED");
        }
    }

    private void ask(PendingIntent confirm) {
        if (confirm == null
                || !confirm.isActivity()
                || !CONTROLLER.equals(confirm.getCreatorPackage())) {
            stop("CHANGED");
            return;
        }
        asking = true;
        Bundle options =
                ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        .toBundle();
        try {
            form.startIntentSender(confirm.getIntentSender(), null, 0, 0, 0, options);
        } catch (IntentSender.SendIntentException e) {
            stop("LOST");
        }
    }

    private boolean isReady() {
        return form != null
                && resumed
                && !asking
                && form.hasWindowFocus()
                && banner.isShown()
                && banner.getHeight() > 0;
    }

    private String problem() {
        if (isLocked()) return "LOCKED";
        if (isRotated()) return "STALE";
        EditText feedback = feedback();
        View submit = form.findViewById(R.id.submit);
        boolean secure =
                (form.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)
                        != 0;
        boolean plainText =
                (feedback.getInputType() & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                        && (feedback.getInputType() & InputType.TYPE_MASK_VARIATION)
                                == InputType.TYPE_TEXT_VARIATION_NORMAL;
        boolean hidden = ((CheckBox) form.findViewById(R.id.visual)).isChecked();
        return secure
                        || hidden
                        || !plainText
                        || !feedback.isShown()
                        || !feedback.isEnabled()
                        || !submit.isShown()
                        || !submit.isEnabled()
                ? "UNSUPPORTED"
                : null;
    }

    /** Everything an input depends on. Compared as a whole immediately before acting. */
    private List<Object> screen() {
        return Arrays.asList(
                windows,
                form.submissions,
                feedback().getText().toString(),
                String.valueOf(feedback().getError()),
                text(R.id.status),
                text(R.id.submit),
                form.findViewById(R.id.review_report).getVisibility());
    }

    private EditText feedback() {
        return form.findViewById(R.id.feedback);
    }

    private String text(int id) {
        return ((TextView) form.findViewById(id)).getText().toString();
    }

    private static void show(View view) {
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()));
    }

    private void reply(int what, Bundle data) {
        data.putString("session", session);
        Message message = Message.obtain(null, what);
        message.setData(data);
        try {
            client.send(message);
        } catch (RemoteException e) {
            end();
        }
    }

    private void stop(String reason) {
        if (client == null) return;
        Bundle data = new Bundle();
        data.putString("reason", reason);
        reply(STOPPED, data);
        end();
    }

    private void end() {
        if (client == null) return;
        if (death != null) client.getBinder().unlinkToDeath(death, 0);
        death = null;
        unregisterReceiver(screenOff);
        getSystemService(DisplayManager.class).unregisterDisplayListener(this);
        client = null;
        session = null;
        gate = null;
        form = null;
        resumed = false;
        wantsLook = false;
        filled = false;
        asking = false;
        confirmable = null;
        submitted = false;
        handler.removeCallbacks(expire);
        handler.removeCallbacks(late);
        if (banner == null) return;
        View old = banner;
        banner = null;
        // This can run while the window is dispatching an event to the bar.
        handler.post(
                () -> {
                    ViewGroup parent = (ViewGroup) old.getParent();
                    if (parent == null) return;
                    // A new session may already have its own bar in this window.
                    if (banner == null || banner.getParent() != parent) setContentMargin(old, 0);
                    parent.removeView(old);
                });
    }

    private void attach(MainActivity activity) {
        form = activity;
        windows++;
        Display display = activity.getDisplay();
        rotation = display == null ? -1 : display.getRotation(); // -1 never matches.
        LinearLayout bar =
                new LinearLayout(activity) {
                    @Override
                    public void onWindowFocusChanged(boolean focused) {
                        super.onWindowFocusChanged(focused);
                        if (banner != this) return;
                        if (focused) {
                            look();
                        } else if (resumed && !asking) {
                            stop(away()); // A dialog, the notification shade or another window.
                        }
                    }
                };
        int gap = Math.round(12 * getResources().getDisplayMetrics().density);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.rgb(0x1f, 0x29, 0x37));
        bar.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    android.graphics.Insets safe =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout());
                    view.setPadding(safe.left + gap, safe.top, safe.right + gap, 0);
                    return insets;
                });
        TextView label = new TextView(activity);
        label.setText(R.string.phone_use_active);
        label.setTextColor(Color.WHITE);
        bar.addView(
                label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button button = new Button(activity);
        button.setId(R.id.phone_use_stop);
        button.setText(R.string.phone_use_stop);
        button.setAllCaps(false);
        button.setOnClickListener(view -> stop("USER")); // Accessibility clicks.
        bar.addView(button);
        bar.addOnLayoutChangeListener(
                (view, l, t, r, b, ol, ot, or, ob) -> {
                    // The form already leaves room for the status bar.
                    int margin = view.getHeight() - view.getPaddingTop();
                    view.post(
                            () -> {
                                if (banner != view) return;
                                setContentMargin(view, margin);
                                look();
                            });
                });
        banner = bar;
        activity.addContentView(
                bar,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP));
        bar.requestApplyInsets();
    }

    private static void setContentMargin(View bar, int margin) {
        if (bar.getParent() == null) return;
        View content = ((ViewGroup) bar.getParent()).getChildAt(0);
        ViewGroup.MarginLayoutParams params =
                (ViewGroup.MarginLayoutParams) content.getLayoutParams();
        if (params.topMargin == margin) return;
        params.topMargin = margin;
        content.setLayoutParams(params);
    }

    @Override
    public void onActivityResumed(Activity activity) {
        if (client == null) return;
        if (form == null && activity instanceof MainActivity) {
            attach((MainActivity) activity);
        } else if (form != activity) {
            stop(form == null ? "UNSUPPORTED" : "LEFT");
            return;
        }
        resumed = true;
        asking = false;
        look();
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (activity != form) return;
        resumed = false;
        // Only the confirmation may cover the form, and only while the phone is in use.
        String reason = away();
        if (!asking || !reason.equals("LEFT")) stop(reason);
    }

    @Override
    public void onDisplayChanged(int display) {
        if (form != null && isRotated()) stop("STALE");
    }

    @Override
    public void onDisplayAdded(int display) {}

    @Override
    public void onDisplayRemoved(int display) {}

    @Override
    public void onActivityDestroyed(Activity activity) {
        if (activity == form) stop("STALE");
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle state) {}

    @Override
    public void onActivityStarted(Activity activity) {}

    @Override
    public void onActivityStopped(Activity activity) {}

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
}
