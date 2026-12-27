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
import android.service.voice.VoiceInteractionSession;
import java.util.List;

/**
 * Receives the one screenshot Android takes for an assistant gesture, before any assistant window
 * is on screen. It opens {@link VisualActivity} if Jelly was the only visible app, and otherwise
 * drops the screenshot and opens {@link AssistActivity} as usual. Only package names are read from
 * the assist data. All callbacks arrive on the main thread.
 */
final class JesusVoiceSession extends VoiceInteractionSession {
    private static final long TIMEOUT_MS = 3_000;
    private static final int CONTEXT = SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT;
    // KEY_FOREGROUND_ACTIVITIES, which SDK 35 doesn't have.
    private static final String FOREGROUND = "android.service.voice.FOREGROUND_ACTIVITIES";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::openPanel;
    private boolean waiting;
    private boolean confirmed;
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
        if ((flags & SHOW_SOURCE_ASSIST_GESTURE) == 0) {
            hide();
        } else if ((flags & CONTEXT) == CONTEXT
                && onlyJelly(args)
                && ScreenCapture.authorized(getContext())) {
            ScreenCapture.stage = "callbacks";
            waiting = true;
            handler.postDelayed(timeout, TIMEOUT_MS);
        } else {
            ScreenCapture.stage = (flags & CONTEXT) != CONTEXT ? "context" : "foreground";
            openPanel();
        }
    }

    /** Belongs to this gesture, unlike an assist callback that a slow app may deliver late. */
    private static boolean onlyJelly(Bundle args) {
        if (args == null) return false;
        List<ComponentName> visible = args.getParcelableArrayList(FOREGROUND, ComponentName.class);
        return visible != null && visible.size() == 1 && isJelly(visible.get(0));
    }

    private static boolean isJelly(ComponentName component) {
        return component != null && ScreenCapture.JELLY.equals(component.getPackageName());
    }

    @Override
    public void onHandleAssist(AssistState state) {
        if (!waiting) return;
        AssistStructure structure = state.getAssistStructure();
        AssistContent content = state.getAssistContent();
        // Android replaces the activity's intent with an empty one if its window is secure.
        Intent intent = content == null ? null : content.getIntent();
        if (state.getIndex() != 0
                || state.getCount() != 1
                || structure == null
                || !isJelly(structure.getActivityComponent())
                || intent == null
                || !isJelly(intent.getComponent())) {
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
        if (!waiting || bitmap == null) {
            if (bitmap != null) bitmap.recycle();
            if (waiting) {
                ScreenCapture.stage = "unavailable";
                openPanel();
            }
            return;
        }
        if (screenshot != null) screenshot.recycle();
        ScreenCapture.stage = "identity";
        screenshot = bitmap;
        openCapture();
    }

    /** Waits for both callbacks, which can arrive in either order. */
    private void openCapture() {
        if (!confirmed || screenshot == null) return;
        Bitmap bitmap = screenshot;
        screenshot = null;
        if (!ScreenCapture.put(getContext(), bitmap)) {
            openPanel();
            return;
        }
        ScreenCapture.stage = "ready";
        drop();
        open(
                new Intent(getContext(), VisualActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private void openPanel() {
        drop();
        if (ScreenCapture.unlocked(getContext())) {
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
        if (screenshot != null) screenshot.recycle();
        screenshot = null;
    }

    @Override
    public void onLockscreenShown() {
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
