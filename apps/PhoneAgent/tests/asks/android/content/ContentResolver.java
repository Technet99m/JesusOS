package android.content;

import android.net.Uri;

public final class ContentResolver {
    public volatile int changes;

    public void notifyChange(Uri uri, Object observer) {
        changes++;
    }
}
