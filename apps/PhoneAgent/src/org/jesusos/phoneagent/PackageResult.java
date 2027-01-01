package org.jesusos.phoneagent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Android's answer to an install or a removal. Not exported, only Android has its intent. */
public final class PackageResult extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        PackageOperations.result(context.getApplicationContext(), intent);
    }
}
