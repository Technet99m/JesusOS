package org.jesusos.assistant;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The normal, post-unlock broadcast. Credentials and projects live in CE storage. */
public final class T3Boot extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        new Thread(
                        () -> {
                            try {
                                T3Runtime.start(app);
                            } catch (Exception ignored) {
                                // The next foreground launch retries and displays a fixed error.
                            } finally {
                                pending.finish();
                            }
                        },
                        "local-start")
                .start();
    }
}
