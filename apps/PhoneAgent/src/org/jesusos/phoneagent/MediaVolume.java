package org.jesusos.phoneagent;

import android.content.Context;
import android.media.AudioManager;
import android.os.UserManager;

/** Media volume in Android's own steps, for the output in use. */
final class MediaVolume implements SystemControls.Control {
    private static final int STREAM = AudioManager.STREAM_MUSIC;
    private final AudioManager audio;
    private final UserManager users;

    MediaVolume(Context context) {
        audio = context.getSystemService(AudioManager.class);
        users = context.getSystemService(UserManager.class);
    }

    @Override
    public int min() {
        return audio.getStreamMinVolume(STREAM);
    }

    @Override
    public int max() {
        return audio.getStreamMaxVolume(STREAM);
    }

    @Override
    public int value() {
        return audio.getStreamVolume(STREAM); // 0 while muted.
    }

    @Override
    public String mode() {
        if (audio.isVolumeFixed()) return "fixed";
        return audio.isStreamMute(STREAM) ? "muted" : "normal";
    }

    @Override
    public String refusal() {
        if (users.hasUserRestriction(UserManager.DISALLOW_ADJUST_VOLUME)) return "denied";
        return audio.isVolumeFixed() ? "fixed" : null;
    }

    @Override
    public void set(int value) {
        audio.setStreamVolume(STREAM, value, 0); // No volume panel or sound.
    }
}
