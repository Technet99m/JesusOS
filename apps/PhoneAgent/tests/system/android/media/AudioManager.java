package android.media;

import android.os.State;

/** The streams as AudioService in Android 17 reports them. */
public class AudioManager {
    public static final int STREAM_VOICE_CALL = 0;
    public static final int STREAM_RING = 2;
    public static final int STREAM_MUSIC = 3;
    public static final int STREAM_ALARM = 4;
    public static final int STREAM_NOTIFICATION = 5;
    public static final int RINGER_MODE_SILENT = 0;
    public static final int RINGER_MODE_VIBRATE = 1;
    public static final int RINGER_MODE_NORMAL = 2;
    public static int volume, limit;
    public static boolean muted, fixed, background;

    /** Every stream but media, by its Android number. */
    public static final int[] levels = new int[6];

    public static int ringer;

    /** Do Not Disturb without alarms. The alarm volume reads 0, below its own minimum. */
    public static boolean alarmsOff;

    private static boolean ringing(int stream) {
        return stream == STREAM_RING || stream == STREAM_NOTIFICATION;
    }

    public int getStreamMinVolume(int stream) {
        return stream == STREAM_VOICE_CALL || stream == STREAM_ALARM ? 1 : 0;
    }

    public int getStreamMaxVolume(int stream) {
        return stream == STREAM_MUSIC ? 30 : 7;
    }

    public int getStreamVolume(int stream) {
        if (stream == STREAM_MUSIC) return muted ? 0 : volume;
        return isStreamMute(stream) ? 0 : levels[stream];
    }

    public boolean isStreamMute(int stream) {
        if (stream == STREAM_MUSIC) return muted;
        if (stream == STREAM_ALARM) return alarmsOff;
        return ringing(stream) && (ringer != RINGER_MODE_NORMAL || levels[stream] == 0);
    }

    public boolean isVolumeFixed() {
        return fixed;
    }

    public int getRingerMode() {
        return ringer;
    }

    public void setRingerMode(int mode) {
        if (background) return;
        silence(mode);
        ringer = mode;
    }

    public void setStreamVolume(int stream, int index, int flags) {
        if (flags != 0) throw new AssertionError("flags " + flags);
        // Android 17 drops the call without an error.
        if (background || (stream == STREAM_ALARM && alarmsOff)) return;
        if (stream == STREAM_MUSIC) {
            volume = Math.min(index, limit);
            muted = index == 0;
            return;
        }
        if (stream == STREAM_RING) setRingerMode(index == 0 ? RINGER_MODE_VIBRATE : 2);
        levels[stream] = index;
    }

    private static void silence(int mode) {
        if ((mode == RINGER_MODE_SILENT) != (ringer == RINGER_MODE_SILENT)
                && !State.is("policy_access"))
            throw new SecurityException("Not allowed to change Do Not Disturb state");
    }
}
