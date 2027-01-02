package org.jesusos.assistant;

import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.voice.VoiceInteractionSession;
import android.view.Display;
import android.widget.Toast;
import java.util.List;

/**
 * Receives the one screenshot Android takes for an assistant gesture, before any assistant window
 * is on screen. It offers a screenshot only for one eligible activity. Otherwise it opens the
 * prompt without one. Only the app's identity, capture time, displays and secure markers are read
 * from the assist data, never its text. All callbacks arrive on the main thread.
 */
final class JesusVoiceSession extends VoiceInteractionSession {
    // Android gives up on an app's assist data after two seconds.
    private static final long TIMEOUT_MS = 3_000;
    // The prompt must not feel slow. Without an answer by then, it can't offer to add a draft.
    private static final long FIELD_MS = 1_500;
    // How long an earlier card takes to disappear. It would hide the field from Phone Use.
    private static final long ASIDE_MS = 300;
    private static final int CONTEXT = SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT;
    // KEY_FOREGROUND_ACTIVITIES, which SDK 35 doesn't have.
    private static final String FOREGROUND = "android.service.voice.FOREGROUND_ACTIVITIES";

    // When Android last started collecting context. Callbacks don't say which gesture they answer.
    private static long lastRequest = -TIMEOUT_MS;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::openWithoutScreen;

    /** This gesture's turn to open the prompt. A newer invocation or the lock ends it. */
    private int claim;

    private boolean waiting;
    private boolean confirmed;
    private ComponentName expected;
    private Bitmap screenshot;

    /** Opens the prompt, once Phone Use answered or took too long. Null once that is settled. */
    private Runnable asking;

    private Bitmap picture;

    JesusVoiceSession(Context context) {
        super(context);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // The activities are the only UI.
        setUiEnabled(false);
    }

    @Override
    public void onShow(Bundle args, int flags) {
        super.onShow(args, flags);
        drop();
        ScreenCapture.clear();
        if (QuickChatSettings.ignored(getContext(), args)) {
            hide();
            return;
        }
        claim = LiveReply.get(getContext()).claim();
        ScreenCapture.stage = "gesture";
        long now = SystemClock.elapsedRealtime();
        boolean settled = now - lastRequest >= TIMEOUT_MS;
        if ((flags & CONTEXT) != 0) lastRequest = now;
        ComponentName visible = onlyActivity(args);
        if (!ScreenCapture.unlocked(getContext())) {
            hide();
        } else if (!ScreenCapture.optedIn(getContext())
                || (flags & SHOW_SOURCE_ASSIST_GESTURE) == 0) {
            ask();
        } else if ((flags & CONTEXT) == CONTEXT
                && settled
                && eligible(visible)
                && ScreenCapture.authorized(getContext())) {
            ScreenCapture.stage = "callbacks";
            expected = visible;
            waiting = true;
            handler.postDelayed(timeout, TIMEOUT_MS);
        } else {
            // "callbacks" also covers a gesture too soon after another to tell their data apart.
            ScreenCapture.stage =
                    (flags & CONTEXT) != CONTEXT ? "context" : settled ? "foreground" : "callbacks";
            openWithoutScreen();
        }
    }

    /** Belongs to this gesture, unlike an assist callback that a slow app may deliver late. */
    private static ComponentName onlyActivity(Bundle args) {
        if (args == null) return null;
        List<ComponentName> visible = args.getParcelableArrayList(FOREGROUND, ComponentName.class);
        return visible != null && visible.size() == 1 ? visible.get(0) : null;
    }

    private boolean eligible(ComponentName component) {
        if (component == null) return false;
        String name = component.getPackageName();
        return !name.equals(getContext().getPackageName())
                && !name.equals("android")
                && !name.equals("com.android.systemui");
    }

    /** Checks the app Android stamped on the data against the one it listed for this gesture. */
    private boolean matches(AssistState state) {
        AssistStructure structure = state.getAssistStructure();
        AssistContent content = state.getAssistContent();
        Bundle data = state.getAssistData();
        if (state.getIndex() != 0
                || state.getCount() != 1
                || structure == null
                || content == null
                || data == null
                || structure.isHomeActivity()
                || !expected.equals(structure.getActivityComponent())) return false;
        String name = expected.getPackageName();
        int uid = data.getInt(Intent.EXTRA_ASSIST_UID, -1);
        if (uid < 0
                || !name.equals(data.getString(Intent.EXTRA_ASSIST_PACKAGE))
                || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(uid))) {
            return false;
        }
        // Android replaces the activity's intent with an empty one if its window is secure.
        Intent intent = content.getIntent();
        boolean custom = content.isAppProvidedIntent();
        if (!custom
                && (intent == null
                        || intent.getComponent() == null
                        || !name.equals(intent.getComponent().getPackageName()))) return false;
        long age = SystemClock.uptimeMillis() - structure.getAcquisitionStartTime();
        return age >= 0 && age <= 2 * TIMEOUT_MS && openWindows(structure, custom);
    }

    /** Whether every window is on the main display and none is marked secure. */
    private static boolean openWindows(AssistStructure structure, boolean custom) {
        int count = structure.getWindowNodeCount();
        for (int i = 0; i < count; i++) {
            AssistStructure.WindowNode window = structure.getWindowNodeAt(i);
            if (window.getDisplayId() != Display.DEFAULT_DISPLAY
                    // A custom deep link replaces Android's secure-window signal. In
                    // that case require actual view traversal, not an omitted tree.
                    || (custom && window.getRootViewNode().getClassName() == null)
                    || window.getRootViewNode().isAssistBlocked()) return false;
        }
        return count > 0;
    }

    /** Gives up on this gesture, with all it holds, if its turn is over. */
    private boolean superseded() {
        if (LiveReply.get(getContext()).holds(claim)) return false;
        drop();
        hide();
        return true;
    }

    @Override
    public void onHandleAssist(AssistState state) {
        if (!waiting || superseded()) return;
        // A second answer means one of them belongs to another gesture.
        boolean matched;
        try {
            matched = !confirmed && matches(state);
        } catch (RuntimeException invalid) {
            matched = false;
        }
        if (!matched) {
            ScreenCapture.stage = "activity";
            openWithoutScreen();
            return;
        }
        ScreenCapture.stage = "screenshot";
        confirmed = true;
        openCapture();
    }

    @Override
    public void onHandleScreenshot(Bitmap bitmap) {
        if (waiting && superseded()) {
            if (bitmap != null) bitmap.recycle();
            return;
        }
        if (!waiting || bitmap == null || screenshot != null) {
            if (bitmap != null) bitmap.recycle();
            if (waiting) {
                ScreenCapture.stage = "unavailable";
                openWithoutScreen();
            }
            return;
        }
        ScreenCapture.stage = "identity";
        screenshot = bitmap;
        openCapture();
    }

    /** Waits for both callbacks, which can arrive in either order. */
    private void openCapture() {
        if (!confirmed || screenshot == null) return;
        Bitmap bitmap = screenshot;
        screenshot = null;
        if (!ScreenCapture.put(getContext(), bitmap, expected.getPackageName())) {
            openWithoutScreen();
            return;
        }
        ScreenCapture.stage = "ready";
        String name = expected.getPackageName();
        drop();
        // A connected test host still answers on the separate screen.
        if (AskOutbox.hostConnected(getContext()) || !LiveReply.available(getContext())) {
            open(
                    new Intent(getContext(), AskActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK));
            return;
        }
        LiveReply reply = LiveReply.get(getContext());
        boolean covered = reply.onScreen();
        Bitmap taken = reply.stepAside(ScreenCapture.take());
        String label = ScreenCapture.source().replace(" (" + name + ")", "");
        LiveReplySource[] field = {new LiveReplySource(name, label, null)};
        Runnable show =
                () -> {
                    asking = null;
                    picture = null;
                    hide();
                    reply.compose(claim, taken, field[0], false);
                };
        asking = show;
        picture = taken;
        handler.postDelayed(show, FIELD_MS);
        // Phone Use checks the focused editor now, before the prompt takes the focus from it.
        handler.postDelayed(
                () -> {
                    if (asking == show && !superseded()) find(show, name, field);
                },
                covered ? ASIDE_MS : 0);
    }

    private void find(Runnable show, String name, LiveReplySource[] field) {
        LiveReply reply = LiveReply.get(getContext());
        String previous = reply.field(name);
        DraftPermit.inspect(
                getContext(),
                name,
                field[0].label,
                previous,
                found -> {
                    // Another gesture, the lock screen or the timeout came first.
                    if (asking != show) return;
                    handler.removeCallbacks(show);
                    // A delayed confirmation belongs only to the conversation that asked.
                    if (previous == null
                            || !previous.equals(found.field)
                            || previous.equals(reply.field(name))) field[0] = found;
                    show.run();
                });
    }

    /** The gesture asked about a screen that could not be read. Opens a text prompt. */
    private void openWithoutScreen() {
        if (superseded()) return;
        if (ScreenCapture.unlocked(getContext()))
            Toast.makeText(getContext(), R.string.agent_capture_unavailable, Toast.LENGTH_SHORT)
                    .show();
        ask();
    }

    /** The prompt without a picture, over the current app. */
    private void ask() {
        drop();
        if (ScreenCapture.unlocked(getContext()))
            LiveReply.get(getContext()).compose(claim, null, LiveReplySource.NONE, false);
        hide();
    }

    private void open(Intent intent) {
        // startAssistantActivity would open a second copy in a separate assistant task.
        getContext().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        hide();
    }

    private void drop() {
        handler.removeCallbacks(timeout);
        if (asking != null) handler.removeCallbacks(asking);
        asking = null;
        if (picture != null) picture.recycle();
        picture = null;
        waiting = false;
        confirmed = false;
        expected = null;
        if (screenshot != null) screenshot.recycle();
        screenshot = null;
    }

    @Override
    public void onLockscreenShown() {
        drop();
        ScreenCapture.clear();
        super.onLockscreenShown();
    }

    @Override
    public void onHide() {
        drop();
        super.onHide();
    }

    @Override
    public void onDestroy() {
        drop();
        super.onDestroy();
    }
}
