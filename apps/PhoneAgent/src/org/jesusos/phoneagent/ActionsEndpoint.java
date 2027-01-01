package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Takes requests for {@link DeviceActions} from the local agent runtime, one per connection. The
 * open connection is the request: once the runtime closes it, no approval can count any more.
 */
final class ActionsEndpoint extends Thread {
    private static final String NAME = "org.jesusos.actions.v1";
    private static final int MAX_REQUEST = 16 * 1024; // As in phone-mcp.
    // The user decides about one action at a time, and a read may wait for news. The rest is quick.
    private static final int WORKERS = 6;
    private static final long FILE_MS = 60_000;
    private static final long FILE_PAUSE_MS = 10_000; // The runtime may be busy with other work.
    private static final long ASK_MS = 120_000;
    private static final int SOCKET_MS = 2000;
    private final Context context;
    private final ActionBroker broker;

    ActionsEndpoint(Context context) {
        super("device-actions");
        this.context = context;
        Map<String, Consent> consents = Consents.all(context);
        broker =
                new ActionBroker(
                        DeviceActions.all(context, consents),
                        consents,
                        (ask, call, gone) -> Asks.approve(context, ask, call, ASK_MS, gone),
                        new PhoneOwner(context),
                        SystemClock::elapsedRealtime);
    }

    @Override
    public void run() {
        LocalServerSocket listener = null;
        while (listener == null) {
            try {
                listener = new LocalServerSocket(NAME);
            } catch (IOException unavailable) {
                SystemClock.sleep(1000); // The name is still in use.
            }
        }
        LocalServerSocket open = listener;
        for (int i = 1; i < WORKERS; i++) {
            Thread worker = new Thread(() -> serve(open), "device-actions-" + i);
            worker.setDaemon(isDaemon());
            worker.start();
        }
        serve(open);
    }

    private void serve(LocalServerSocket listener) {
        while (true) {
            try (LocalSocket peer = listener.accept()) {
                if (Access.runtime(context, peer)) answer(peer);
            } catch (IOException | RuntimeException failed) {
                // The runtime reports a missing reply as an unknown outcome. Nothing is logged,
                // because a request can hold private text.
                SystemClock.sleep(20);
            }
        }
    }

    private void answer(LocalSocket peer) throws IOException {
        peer.setSoTimeout(SOCKET_MS);
        JSONObject request;
        try {
            request = JsonLine.read(peer.getInputStream(), MAX_REQUEST);
        } catch (IOException | JSONException malformed) {
            request = new JSONObject(); // Answered as invalid.
        }
        OutputStream out = peer.getOutputStream();
        String reply =
                "put".equals(request.opt("op"))
                        ? broker.take(request, () -> file(peer))
                        : broker.answer(request, new HungUp(peer));
        // HungUp leaves a millisecond and a file ten seconds, which Android applies to writes too.
        peer.setSoTimeout(SOCKET_MS);
        out.write((reply + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** Asks for the file only now, so a refusal never leaves the runtime in the middle of it. */
    private static InputStream file(LocalSocket peer) throws IOException {
        long end = SystemClock.elapsedRealtime() + FILE_MS;
        peer.getOutputStream().write("{\"ready\":true}\n".getBytes(StandardCharsets.UTF_8));
        return new FilterInputStream(peer.getInputStream()) {
            @Override
            public int read(byte[] out, int from, int length) throws IOException {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) throw new InterruptedIOException();
                peer.setSoTimeout((int) Math.min(left, FILE_PAUSE_MS));
                return super.read(out, from, length);
            }
        };
    }

    /** True for good once the runtime has closed its side, or sent more than its request. */
    private static final class HungUp implements BooleanSupplier {
        private final LocalSocket peer;
        private boolean gone;

        HungUp(LocalSocket peer) {
            this.peer = peer;
        }

        @Override
        public synchronized boolean getAsBoolean() {
            if (gone) return true;
            try {
                peer.setSoTimeout(1);
                peer.getInputStream().read();
                gone = true;
            } catch (IOException waiting) {
                // Nothing to read, so the runtime still waits for the answer.
            }
            return gone;
        }
    }

    private static final class PhoneOwner implements ActionBroker.Owner {
        private final UserManager users;
        private final PowerManager power;
        private final KeyguardManager keyguard;

        PhoneOwner(Context context) {
            users = context.getSystemService(UserManager.class);
            power = context.getSystemService(PowerManager.class);
            keyguard = context.getSystemService(KeyguardManager.class);
        }

        @Override
        public int user() {
            return Process.myUid() / 100_000;
        }

        @Override
        public boolean active() {
            return users.isUserForeground() && users.isUserUnlocked();
        }

        @Override
        public boolean present() {
            return active() && power.isInteractive() && !keyguard.isKeyguardLocked();
        }
    }
}
