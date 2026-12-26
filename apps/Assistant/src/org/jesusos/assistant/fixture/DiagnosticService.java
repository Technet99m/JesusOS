package org.jesusos.assistant.fixture;

import android.app.KeyguardManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;

/** Private second process standing in for a development thread. It has no network or storage. */
public final class DiagnosticService extends Service {
    static final int REQUEST = 1;
    static final int RECEIPT = 2;
    static final int REFUSED = 3;
    static final int LOOKUP = 4;

    private final DiagnosticInbox inbox = new DiagnosticInbox();
    private final Messenger messenger =
            new Messenger(new Handler(Looper.getMainLooper(), this::receive));

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    private boolean receive(Message message) {
        // A Linux UID includes the Android user, so this also rejects other profiles.
        if (message.sendingUid != Process.myUid()
                || (message.what != REQUEST && message.what != LOOKUP)
                || message.replyTo == null) {
            return true;
        }
        Bundle data = message.getData();
        String id = data.getString("id");
        DiagnosticInbox.Receipt receipt = null;
        if (!locked(this)) {
            long now = SystemClock.elapsedRealtime();
            String digest = data.getString("digest");
            if (message.what == LOOKUP) {
                receipt = inbox.lookup(id, digest, now);
            } else {
                receipt =
                        inbox.receive(
                                id,
                                data.getString("recipient"),
                                data.getString("payload"),
                                data.getLong("expires"),
                                digest,
                                now);
            }
        }
        Message reply = Message.obtain(null, receipt == null ? REFUSED : RECEIPT);
        reply.arg1 = Process.myPid();
        reply.arg2 = message.what;
        Bundle result = new Bundle();
        result.putString("id", id);
        if (receipt != null) {
            result.putString("digest", receipt.digest);
            result.putString("diagnosis", receipt.diagnosis);
            result.putBoolean("duplicate", receipt.duplicate);
        }
        reply.setData(result);
        try {
            message.replyTo.send(reply);
        } catch (RemoteException closed) {
            // The review screen has gone. There is nobody left to tell.
        }
        return true;
    }

    static boolean locked(Context context) {
        return !context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }
}
