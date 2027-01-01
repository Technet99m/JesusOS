package android.content;

import android.media.AudioManager;
import android.os.UserManager;

/** Only what the background endpoint may use. Anything else fails to compile. */
public class Context {
    public ContentResolver getContentResolver() {
        return new ContentResolver();
    }

    public <T> T getSystemService(Class<T> type) {
        if (type == AudioManager.class) return type.cast(new AudioManager());
        if (type == UserManager.class) return type.cast(new UserManager());
        throw new IllegalArgumentException(type.getName());
    }
}
