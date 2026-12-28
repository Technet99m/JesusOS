package org.jesusos.wgmanager;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.StoreException;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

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

    private static final int FILE = 2, IMAGE = 3, CAMERA = 4, QR = 5;
    private static LiveActivity owner;
    private static final Executor DOCUMENTS = Executors.newSingleThreadExecutor();
    private int next;
    private int vpnNotice;
    private Uri picked;
    private AlertDialog dialog;
    private QrCamera scanner;
    private CancellationSignal reading;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (isFinishing()) return;
        FrameLayout actions = findViewById(R.id.import_actions);
        getLayoutInflater().inflate(R.layout.import_buttons, actions, true);
        actions.getChildAt(0).setClipToOutline(true);
        findViewById(R.id.paste).setOnClickListener(v -> paste());
        findViewById(R.id.file)
                .setOnClickListener(
                        v -> {
                            if (interactive()) pick(FILE);
                        });
        findViewById(R.id.qr)
                .setOnClickListener(
                        v -> {
                            if (interactive()) chooseQr();
                        });
        if (state == null) shortcut(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        shortcut(intent);
    }

    private void shortcut(Intent intent) {
        // Only the action selects UI. Never accept a configuration or URI here.
        String action = intent.getAction();
        next =
                "org.jesusos.wgmanager.action.IMPORT_FILE".equals(action)
                        ? FILE
                        : "org.jesusos.wgmanager.action.IMPORT_QR".equals(action) ? QR : 0;
        picked = null;
    }

    @Override
    void importsReady() {
        if (vpnNotice != 0) {
            notice(getString(vpnNotice), vpnNotice == R.string.denied);
            vpnNotice = 0;
        }
        findViewById(R.id.import_actions).setVisibility(View.VISIBLE);
        int action = next;
        Uri uri = picked;
        next = 0;
        picked = null;
        if (uri != null) read(uri, action == IMAGE);
        else if (action == FILE) pick(FILE);
        else if (action == QR) chooseQr();
        else if (action == CAMERA) camera();
    }

    private void pick(int code) {
        Intent picker =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(code == IMAGE ? "image/*" : "*/*")
                        .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(picker, code);
        } catch (ActivityNotFoundException | SecurityException failure) {
            message(R.string.no_picker);
        }
    }

    private void message(int id) {
        notice(getString(id), true);
    }

    private void chooseQr() {
        View sources = getLayoutInflater().inflate(R.layout.qr_sources, null);
        AlertDialog choices =
                new AlertDialog.Builder(this)
                        .setTitle(R.string.qr)
                        .setView(sources)
                        .setNegativeButton(R.string.cancel, null)
                        .create();
        dialog = choices;
        choices.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        sources.findViewById(R.id.image)
                .setOnClickListener(
                        v -> {
                            if (!canImport()) return;
                            choices.dismiss();
                            pick(IMAGE);
                        });
        sources.findViewById(R.id.camera)
                .setOnClickListener(
                        v -> {
                            if (!canImport()) return;
                            choices.dismiss();
                            if (checkSelfPermission(Manifest.permission.CAMERA)
                                    == PackageManager.PERMISSION_GRANTED) camera();
                            else
                                requestPermissions(
                                        new String[] {Manifest.permission.CAMERA}, CAMERA);
                        });
        choices.show();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != CAMERA) return;
        next = CAMERA;
        if (canImport()) importsReady();
    }

    private void camera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            message(R.string.no_camera);
            return;
        }
        scanner =
                new QrCamera(
                        this,
                        text -> {
                            if (text == null) message(R.string.no_camera);
                            else validateInput(text);
                        });
        scanner.show();
    }

    private void read(Uri uri, boolean image) {
        CancellationSignal token = new CancellationSignal();
        reading = token;
        AlertDialog progress =
                new AlertDialog.Builder(this)
                        .setMessage(R.string.reading)
                        .setNegativeButton(R.string.cancel, (d, i) -> cancelRead())
                        .setOnCancelListener(d -> cancelRead())
                        .create();
        dialog = progress;
        progress.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        progress.show();
        DOCUMENTS.execute(
                () -> {
                    if (token.isCanceled()) return;
                    String text = DocumentImport.read(getContentResolver(), uri, image, token);
                    handler.post(
                            () -> {
                                if (reading != token) return;
                                reading = null;
                                progress.dismiss();
                                if (text == null)
                                    message(image ? R.string.image_error : R.string.file_error);
                                else validateInput(text);
                            });
                });
    }

    private void cancelRead() {
        if (reading == null) return;
        CancellationSignal token = reading;
        reading = null;
        token.cancel();
    }

    @Override
    void connect() {
        // Settings and launcher tasks can both exist. Only one resumed
        // activity may use the service's pending review at a time.
        if (owner != null && owner != this) {
            finish();
            return;
        }
        owner = this;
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
        if (owner == this) owner = null;
        if (scanner != null) scanner.close();
        scanner = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
        cancelRead();
        picked = null;
        next = 0;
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
        if (code == FILE || code == IMAGE) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                next = code;
                picked = data.getData();
            }
            return;
        }
        if (code == 1) vpnNotice = result == RESULT_OK ? R.string.authorized : R.string.denied;
    }

    @Override
    void details(ManagerSession.Row row, TextView state) {
        long[] values = service.stats(row);
        if (values == null) {
            state.setTextColor(getColor(R.color.danger));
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
