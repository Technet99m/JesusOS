package org.jesusos.assistant;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/**
 * Keeps this app running while an agent works on something the user asked for, and puts the reply's
 * chip in the status bar. {@link LiveReply} decides everything. Not exported, so only this app and
 * its own notification can reach it.
 */
public final class ReplyService extends Service {
    static final String SHOW = "show", STOP = "stop", CHAT = "chat", DISMISS = "dismiss";

    static Intent action(Context context, String action) {
        return new Intent(context, ReplyService.class).setAction(action);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        LiveReply reply = LiveReply.get(this);
        // Android starts it again without an intent if the app was killed during a run.
        if (intent == null) reply.restore();
        // Android requires this for every start, even if the reply is already over.
        startForeground(
                LiveReply.NOTIFICATION,
                reply.notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        String action = intent == null ? null : intent.getAction();
        if (SHOW.equals(action)) reply.show();
        else if (STOP.equals(action)) reply.stop();
        else if (CHAT.equals(action)) reply.openChat();
        else if (DISMISS.equals(action)) reply.dismiss();
        reply.settle(this);
        return reply.live() ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
