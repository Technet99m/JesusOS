package org.jesusos.wgmanager;

import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.VpnService;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.TextView;
import android.widget.Toast;

import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.StoreException;

public final class LiveActivity extends ManagerActivity implements ServiceConnection {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile TunnelService service;
    private boolean bound;
    private final Runnable refresh =
            new Runnable() {
                @Override
                public void run() {
                    if (service != null && service.revoked()) {
                        finish();
                        return;
                    }
                    refreshDetails();
                    handler.postDelayed(this, 1000);
                }
            };

    @Override
    void connect() {
        bound = bindService(new Intent(this, TunnelService.class), this, BIND_AUTO_CREATE);
        if (!bound) finish();
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        service = ((TunnelService.Local) binder).service();
        connected();
        handler.post(refresh);
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        finish();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        TunnelService previous = service;
        service = null;
        if (bound) {
            unbindService(this);
            bound = false;
        }
        super.onPause();
        if (previous != null)
            WORK.execute(
                    () -> {
                        try {
                            previous.session().discard();
                        } catch (StoreException | IllegalStateException ignored) {
                        }
                    });
    }

    @Override
    ManagerSession openSession() throws StoreException {
        return service.session();
    }

    @Override
    boolean prepared(ManagerSession.Row row, ManagerSession.Action action) {
        if (action != ManagerSession.Action.START && action != ManagerSession.Action.RESTART)
            return true;
        Intent prompt = VpnService.prepare(this);
        if (prompt == null) {
            if (action == ManagerSession.Action.RESTART) service.stats(row);
            return true;
        }
        startActivityForResult(prompt, 1);
        return false;
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 1)
            Toast.makeText(
                            this,
                            result == RESULT_OK
                                    ? "VPN authorized. Tap Start to connect."
                                    : "VPN permission denied",
                            Toast.LENGTH_LONG)
                    .show();
    }

    @Override
    void details(ManagerSession.Row row, TextView state) {
        long[] values = service.stats(row);
        if (values == null) {
            state.setText(R.string.reserved);
            return;
        }
        String handshake =
                values[0] == 0
                        ? "Waiting for handshake"
                        : "Handshake "
                                + Math.max(0, System.currentTimeMillis() / 1000 - values[0])
                                + "s ago";
        state.setText(getString(R.string.transfer, row.run, handshake, values[1], values[2]));
    }
}
