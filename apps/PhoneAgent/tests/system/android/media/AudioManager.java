package android.media;

/** The media stream as AudioService reports it. */
public class AudioManager {
    public static final int STREAM_MUSIC = 3;
    public static int volume, limit;
    public static boolean muted, fixed, background;

    private static void music(int stream) {
        if (stream != STREAM_MUSIC) throw new AssertionError("stream " + stream);
    }

    public int getStreamMinVolume(int stream) {
        music(stream);
        return 0;
    }

    public int getStreamMaxVolume(int stream) {
        music(stream);
        return 30;
    }

    public int getStreamVolume(int stream) {
        music(stream);
        return muted ? 0 : volume;
    }

    public boolean isStreamMute(int stream) {
        music(stream);
        return muted;
    }

    public boolean isVolumeFixed() {
        return fixed;
    }

    public void setStreamVolume(int stream, int index, int flags) {
        music(stream);
        if (flags != 0) throw new AssertionError("flags " + flags);
        // Android 17 drops the call without an error.
        if (background) return;
        volume = Math.min(index, limit);
        muted = index == 0;
    }
}
