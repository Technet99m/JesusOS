package android.content;

import android.media.AudioManager;
import android.os.UserManager;

public class Context {
    public ContentResolver getContentResolver() {
        return new ContentResolver();
    }

    public <T> T getSystemService(Class<T> type) {
        return type.cast(type == AudioManager.class ? new AudioManager() : new UserManager());
    }
}
