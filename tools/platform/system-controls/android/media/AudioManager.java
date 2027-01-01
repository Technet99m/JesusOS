package android.media;

import android.os.State;

/** Follows AudioService and its HardeningEnforcer in Android 17. */
public final class AudioManager {
    public static final int STREAM_VOICE_CALL = 0;
    public static final int STREAM_RING = 2;
    public static final int STREAM_MUSIC = 3;
    public static final int STREAM_ALARM = 4;
    public static final int STREAM_NOTIFICATION = 5;
    public static final int RINGER_MODE_SILENT = 0;
    public static final int RINGER_MODE_VIBRATE = 1;
    public static final int RINGER_MODE_NORMAL = 2;

    private static String name(int stream) {
        return stream == STREAM_MUSIC ? "volume" : "volume_" + stream;
    }

    public int getStreamMinVolume(int stream) {
        return stream == STREAM_ALARM ? 1 : State.get("volume_min");
    }

    public int getStreamMaxVolume(int stream) {
        return State.get("volume_max");
    }

    public int getStreamVolume(int stream) {
        return State.get(name(stream));
    }

    public boolean isStreamMute(int stream) {
        return getStreamVolume(stream) == 0;
    }

    public boolean isVolumeFixed() {
        return State.is("volume_fixed");
    }

    public int getRingerMode() {
        return State.get("ringer");
    }

    public void setRingerMode(int mode) {
        if (mode == RINGER_MODE_SILENT && !State.is("policy_access")) throw new SecurityException();
        if (State.is("audio_control")) State.put("ringer", mode);
    }

    public void setStreamVolume(int stream, int value, int flags) {
        if (flags != 0) throw new IllegalArgumentException("A background change shows no UI");
        // Without audio control the real call also returns normally and does nothing.
        if (State.is("audio_control")) State.put(name(stream), value);
    }
}
