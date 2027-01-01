package android.media;

import android.os.State;

/** Follows AudioService and its HardeningEnforcer in Android 17. */
public final class AudioManager {
    public static final int STREAM_MUSIC = 3;

    private static void media(int stream) {
        if (stream != STREAM_MUSIC) throw new IllegalArgumentException("Only media volume");
    }

    public int getStreamMinVolume(int stream) {
        media(stream);
        return State.get("volume_min");
    }

    public int getStreamMaxVolume(int stream) {
        media(stream);
        return State.get("volume_max");
    }

    public int getStreamVolume(int stream) {
        media(stream);
        return State.get("volume");
    }

    public boolean isStreamMute(int stream) {
        return getStreamVolume(stream) == 0;
    }

    public boolean isVolumeFixed() {
        return State.is("volume_fixed");
    }

    public void setStreamVolume(int stream, int value, int flags) {
        media(stream);
        if (flags != 0) throw new IllegalArgumentException("A background change shows no UI");
        // Without audio control the real call also returns normally and does nothing.
        if (State.is("audio_control")) State.put("volume", value);
    }
}
