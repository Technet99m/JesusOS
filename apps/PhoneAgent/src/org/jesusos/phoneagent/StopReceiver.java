package org.jesusos.phoneagent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The only externally invokable operation is cancellation. */
public final class StopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        AgentService.stop();
    }
}
