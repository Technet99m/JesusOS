package org.jesusos.phoneagent;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.UserManager;
import android.os.Vibrator;

/**
 * Android's ringer mode: 0 silent, 1 vibrate, 2 normal. Android ties silent to Do Not Disturb, so
 * entering or leaving it needs the access that only the owner can give. Do Not Disturb also reads
 * as silent here, and another mode ends it.
 */
final class RingerMode implements SystemControls.Control {
    private static final String[] MODES = {"silent", "vibrate", "normal"};
    private final AudioManager audio;
    private final NotificationManager notifications;
    private final UserManager users;
    private final Vibrator vibrator;

    RingerMode(Context context) {
        audio = context.getSystemService(AudioManager.class);
        notifications = context.getSystemService(NotificationManager.class);
        users = context.getSystemService(UserManager.class);
        vibrator = context.getSystemService(Vibrator.class);
    }

    @Override
    public SystemControls.Reading read() {
        int mode = audio.getRingerMode();
        return new SystemControls.Reading(mode, 0, 2, MODES[mode]);
    }

    @Override
    public String refusal() {
        if (users.hasUserRestriction(UserManager.DISALLOW_ADJUST_VOLUME)) return "denied";
        if (audio.isVolumeFixed()) return "fixed";
        return audio.getRingerMode() == AudioManager.RINGER_MODE_SILENT ? silence() : null;
    }

    @Override
    public String set(int mode) {
        if (mode == AudioManager.RINGER_MODE_SILENT && silence() != null) return silence();
        // Android would turn vibrate into silent.
        if (mode == AudioManager.RINGER_MODE_VIBRATE && !vibrator.hasVibrator())
            return "unsupported";
        audio.setRingerMode(mode);
        return null;
    }

    private String silence() {
        return notifications.isNotificationPolicyAccessGranted() ? null : "needs_consent";
    }
}
