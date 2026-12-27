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
import java.util.List;

/**
 * Receives the one screenshot Android takes for an assistant gesture, before any assistant window
 * is on screen. It opens {@link AskActivity} if one eligible app activity was visible. Otherwise it
 * drops the screenshot and opens {@link AssistActivity} as usual. Only the app's identity, capture
 * time, displays and secure markers are read from the assist data, never its text. All callbacks
 * arrive on the main thread.
 */
final class JesusVoiceSession extends VoiceInteractionSession {
    // Android gives up on an app's assist data after two seconds.
    private static final long TIMEOUT_MS = 3_000;
    private static final int CONTEXT = SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT;
    // KEY_FOREGROUND_ACTIVITIES, which SDK 35 doesn't have.
    private static final String FOREGROUND = "android.service.voice.FOREGROUND_ACTIVITIES";

    // When Android last started collecting context. Callbacks don't say which gesture they answer.
    private static long lastRequest = -TIMEOUT_MS;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::openPanel;
    private boolean waiting;
    private boolean confirmed;
    private ComponentName expected;
    private Bitmap screenshot;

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
        ScreenCapture.stage = "gesture";
        long now = SystemClock.elapsedRealtime();
        boolean settled = now - lastRequest >= TIMEOUT_MS;
        if ((flags & CONTEXT) != 0) lastRequest = now;
        ComponentName visible = onlyActivity(args);
        if (!ScreenCapture.unlocked(getContext())) {
            hide();
        } else if (!ScreenCapture.optedIn(getContext())) {
            open(new Intent(getContext(), T3Activity.class));
        } else if ((flags & SHOW_SOURCE_ASSIST_GESTURE) == 0) {
            openPanel();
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
            openPanel();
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

    @Override
    public void onHandleAssist(AssistState state) {
        if (!waiting) return;
        // A second answer means one of them belongs to another gesture.
        boolean matched;
        try {
            matched = !confirmed && matches(state);
        } catch (RuntimeException invalid) {
            matched = false;
        }
        if (!matched) {
            ScreenCapture.stage = "activity";
            openPanel();
            return;
        }
        ScreenCapture.stage = "screenshot";
        confirmed = true;
        openCapture();
    }

    @Override
    public void onHandleScreenshot(Bitmap bitmap) {
        if (!waiting || bitmap == null || screenshot != null) {
            if (bitmap != null) bitmap.recycle();
            if (waiting) {
                ScreenCapture.stage = "unavailable";
                openPanel();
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
            openPanel();
            return;
        }
        ScreenCapture.stage = "ready";
        drop();
        open(new Intent(getContext(), AskActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private void openPanel() {
        drop();
        if (ScreenCapture.unlocked(getContext())) {
            if (ScreenCapture.optedIn(getContext()))
                android.widget.Toast.makeText(
                                getContext(),
                                R.string.agent_capture_unavailable,
                                android.widget.Toast.LENGTH_SHORT)
                        .show();
            open(new Intent(Intent.ACTION_ASSIST).setClass(getContext(), AssistActivity.class));
        } else {
            hide();
        }
    }

    private void open(Intent intent) {
        // startAssistantActivity would put AssistActivity in a separate assistant task. A second
        // instance could then overwrite the first one's saved threads.
        getContext().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        hide();
    }

    private void drop() {
        handler.removeCallbacks(timeout);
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
