package android.app;

import android.content.Context;
import android.content.Intent;
import java.util.ArrayList;
import java.util.List;

/** Equal only to itself, as the same one from Android is. */
public final class PendingIntent {
    public static class CanceledException extends Exception {
        private static final long serialVersionUID = 1;
    }

    private final String creator;
    private final int uid;
    public final List<Intent> sent = new ArrayList<>();
    public boolean immutable, activity, cancelled, broken;

    public PendingIntent(String creator, int uid) {
        this.creator = creator;
        this.uid = uid;
    }

    public String getCreatorPackage() {
        return creator;
    }

    public int getCreatorUid() {
        return uid;
    }

    public boolean isImmutable() {
        return immutable;
    }

    public boolean isActivity() {
        return activity;
    }

    public void send(Context context, int code, Intent filled) throws CanceledException {
        if (cancelled) throw new CanceledException();
        sent.add(filled);
        if (broken) throw new IllegalStateException("private text");
    }
}
