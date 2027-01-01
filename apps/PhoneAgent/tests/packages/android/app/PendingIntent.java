package android.app;

import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;

public class PendingIntent {
    public static final int FLAG_MUTABLE = 1 << 25, FLAG_UPDATE_CURRENT = 1 << 27;
    private final Intent intent;

    private PendingIntent(Intent intent) {
        this.intent = intent;
    }

    public static PendingIntent getBroadcast(Context context, int code, Intent intent, int flags) {
        // Android 14 refuses a mutable intent that any app could receive.
        if (intent.type == null || flags != (FLAG_MUTABLE | FLAG_UPDATE_CURRENT))
            throw new IllegalArgumentException();
        return new PendingIntent(intent);
    }

    public IntentSender getIntentSender() {
        return new IntentSender(intent);
    }
}
