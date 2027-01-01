package org.jesusos.phoneagent;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.UserManager;

/** The volume of one audio stream in Android's own steps, for the output in use. */
final class Volume implements SystemControls.Control {
    private final AudioManager audio;
    private final NotificationManager notifications;
    private final UserManager users;
    private final int stream;

    Volume(Context context, int stream) {
        audio = context.getSystemService(AudioManager.class);
        notifications = context.getSystemService(NotificationManager.class);
        users = context.getSystemService(UserManager.class);
        this.stream = stream;
    }

    @Override
    public SystemControls.Reading read() {
        // 0 while muted, even if the lowest volume that can be set is 1.
        int value = audio.getStreamVolume(stream);
        boolean muted = value == 0 && audio.isStreamMute(stream);
        String mode = muted ? "muted" : audio.isVolumeFixed() ? "fixed" : "normal";
        return new SystemControls.Reading(
                value, audio.getStreamMinVolume(stream), audio.getStreamMaxVolume(stream), mode);
    }

    @Override
    public String refusal() {
        if (users.hasUserRestriction(UserManager.DISALLOW_ADJUST_VOLUME)) return "denied";
        if (audio.isVolumeFixed()) return "fixed";
        int ringer = audio.getRingerMode();
        // Vibrate and silent keep notifications at zero and ignore a new value.
        if (stream == AudioManager.STREAM_NOTIFICATION && ringer != AudioManager.RINGER_MODE_NORMAL)
            return "ringer";
        // A new ring volume ends silent mode, which needs the same access as ringer_mode.
        return stream == AudioManager.STREAM_RING
                        && ringer == AudioManager.RINGER_MODE_SILENT
                        && !notifications.isNotificationPolicyAccessGranted()
                ? "needs_consent"
                : null;
    }

    @Override
    public String set(int value) {
        audio.setStreamVolume(stream, value, 0); // No volume panel or sound.
        return null;
    }
}
