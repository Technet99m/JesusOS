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
        String action = intent == null ? null : intent.getAction();
        // The app may have been killed since. Android then starts this again without an intent, or
        // the user taps the notification that stayed behind.
        if (!DISMISS.equals(action)) reply.restore(true);
        // Android requires this for every start, even if the reply is already over.
        startForeground(
                LiveReply.NOTIFICATION,
                reply.notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        if (SHOW.equals(action)) reply.show();
        else if (STOP.equals(action)) reply.stop();
        else if (CHAT.equals(action)) reply.openChat();
        else if (DISMISS.equals(action)) reply.dismissFromNotification();
        reply.serve(this);
        return reply.live() ? START_STICKY : START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        LiveReply.get(this).left(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
