package org.jesusos.phoneuse;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.UUID;

/** Owns the active session, its Stop notification and its connection to Feedback Lab. */
public final class ControlService extends Service implements ServiceConnection, Session.Target {
    static final String CHANNEL = "session";
    static final String EXTRA_REQUEST = "request";
    private static final String EXTRA_TEXT = "text";
    private static final String ACTION_STOP = "org.jesusos.phoneuse.STOP";
    private static final String TARGET = "org.jesusos.testtarget";

    // Keep in sync with PhoneUseBridge in Feedback Lab.
    private static final int OPEN = 1;
    private static final int OBSERVE = 2;
    private static final int FILL = 3;
    private static final int ASK = 4;
    private static final int SUBMIT = 5;
    private static final int CLOSE = 6;
    private static final int OPENED = 11;
    private static final int OBSERVED = 12;
    private static final int ACTED = 13;
    private static final int STOPPED = 14;

    /** Leaves time to read the screen and press Stop before each input. */
    private static final long PACE_MS = 2_000;

    // Main thread only.
    static Session active;
    static String lastResult = "";
    static Runnable onEnd;

    /** Set once this session has left the consent screen for Feedback Lab. */
    private static boolean handedOff;

    private final Handler handler = new Handler(Looper.getMainLooper(), this::receive);
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (active != null) active.stop(Session.Reason.LOCKED);
                }
            };
    private String token;
    private Messenger bridge;
    private boolean bound;
    private int targetUid;

    static void createChannel(Context context) {
        context.getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel(
                                CHANNEL,
                                context.getString(R.string.channel),
                                NotificationManager.IMPORTANCE_LOW));
    }

    /** Call only from the user's tap on the consent screen. */
    static void start(Context context, String text) {
        context.startForegroundService(
                new Intent(context, ControlService.class).putExtra(EXTRA_TEXT, text));
    }

    static boolean isLocked(Context context) {
        return !context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    /** Leaving the consent screen is only expected once Feedback Lab is opening. */
    static void onConsentLeft(Context context) {
        if (active == null || handedOff) return;
        active.stop(isLocked(context) ? Session.Reason.LOCKED : Session.Reason.LEFT);
    }

    @Override
    public boolean isLocked() {
        return isLocked(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            if (active != null) active.stop(Session.Reason.USER);
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(1, notification());
        if (active != null) return START_NOT_STICKY;
        String text = intent.getStringExtra(EXTRA_TEXT);
        if (!Session.isValidText(text)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        lastResult = "";
        token = UUID.randomUUID().toString();
        handedOff = false;
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        active = new Session(text, UUID.randomUUID().toString(), this, now());
        // The user can leave between the tap and this call.
        if (!ConsentActivity.inFront) onConsentLeft(this);
        tick();
        if (active != null) connect();
        return START_NOT_STICKY;
    }

    private Notification notification() {
        createChannel(this);
        PendingIntent stop =
                PendingIntent.getService(
                        this,
                        0,
                        new Intent(this, ControlService.class).setAction(ACTION_STOP),
                        PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_phone_use)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .setOngoing(true)
                .setDeleteIntent(stop) // Android 14 lets the user swipe this away.
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(
                        new Notification.Action.Builder(null, getString(R.string.stop), stop)
                                .build())
                .build();
    }

    private void connect() {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo target = pm.getApplicationInfo(TARGET, 0);
            targetUid = target.uid;
            // The package name alone does not establish the target's identity.
            if (pm.checkSignatures(getPackageName(), TARGET) == PackageManager.SIGNATURE_MATCH
                    && (target.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0) {
                Intent service = new Intent().setClassName(TARGET, TARGET + ".PhoneUseBridge");
                bound = true; // A failed bind still has to be released.
                if (bindService(service, this, BIND_AUTO_CREATE)) return;
            }
        } catch (PackageManager.NameNotFoundException | SecurityException e) {
            // Reported below.
        }
        active.stop(Session.Reason.UNAVAILABLE);
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        if (active == null || !active.live(now())) return;
        if (bridge != null) {
            active.stop(Session.Reason.LOST); // A restarted bridge has lost its state.
            return;
        }
        bridge = new Messenger(binder);
        send(OPEN, new Bundle());
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        if (active != null) active.stop(Session.Reason.LOST);
    }

    @Override
    public void onBindingDied(ComponentName name) {
        onServiceDisconnected(name);
    }

    @Override
    public void onNullBinding(ComponentName name) {
        if (active != null) active.stop(Session.Reason.UNAVAILABLE);
    }

    private boolean receive(Message message) {
        Bundle data = message.getData();
        if (active == null
                || message.sendingUid != targetUid
                || !data.getString("session", "").equals(token)) {
            return true;
        }
        if (!active.live(now())) return true; // Locking outranks what it causes in Feedback Lab.
        switch (message.what) {
            case OPENED:
                openTarget();
                break;
            case OBSERVED:
                active.observed(
                        new Session.Observation(
                                data.getLong("revision"),
                                data.getInt("window"),
                                data.getString("draft", ""),
                                data.getString("status", ""),
                                data.getInt("submissions")),
                        now());
                break;
            case ACTED:
                active.acted(now());
                break;
            case STOPPED:
                active.stop(Session.Reason.parse(data.getString("reason")));
                break;
            default:
                break;
        }
        return true;
    }

    private void openTarget() {
        if (!active.live(now())) return;
        if (handedOff || !ConsentActivity.inFront) {
            active.stop(handedOff ? Session.Reason.CHANGED : Session.Reason.LEFT);
            return;
        }
        handedOff = true;
        try {
            startActivity(
                    new Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LAUNCHER)
                            .setClassName(TARGET, TARGET + ".MainActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            active.stop(Session.Reason.UNAVAILABLE);
            return;
        }
        active.start(now());
    }

    @Override
    public void observe() {
        send(OBSERVE, new Bundle());
    }

    @Override
    public void fill(long revision, String text) {
        Bundle data = input(revision);
        data.putString("text", text);
        sendLater(FILL, data);
    }

    @Override
    public void askUser(long revision, String request) {
        Bundle data = input(revision);
        // Feedback Lab is in front, so it opens this app's private confirmation screen.
        data.putParcelable(
                "confirm",
                PendingIntent.getActivity(
                        this,
                        0,
                        new Intent(this, ConfirmActivity.class).putExtra(EXTRA_REQUEST, request),
                        PendingIntent.FLAG_IMMUTABLE
                                | PendingIntent.FLAG_ONE_SHOT
                                | PendingIntent.FLAG_CANCEL_CURRENT));
        send(ASK, data);
    }

    @Override
    public void submit(long revision, String text) {
        Bundle data = input(revision);
        data.putString("text", text);
        sendLater(SUBMIT, data);
    }

    private void sendLater(int what, Bundle data) {
        Session origin = active;
        handler.postDelayed(
                () -> {
                    if (origin == null || active != origin) return;
                    if (what == SUBMIT ? origin.beginSubmit(now()) : origin.live(now())) {
                        send(what, data);
                    }
                },
                PACE_MS);
    }

    /** The session ended. Drops queued input before telling Feedback Lab. */
    @Override
    public void close() {
        handler.removeCallbacksAndMessages(null);
        Session ended = active;
        active = null;
        if (ended != null) lastResult = ended.result();
        if (bridge != null) send(CLOSE, new Bundle());
        unregisterReceiver(screenOff);
        if (bound) unbindService(this);
        bound = false;
        bridge = null;
        if (onEnd != null) onEnd.run();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private static Bundle input(long revision) {
        Bundle data = new Bundle();
        data.putLong("revision", revision);
        return data;
    }

    private void send(int what, Bundle data) {
        data.putString("session", token);
        Message message = Message.obtain(null, what);
        message.setData(data);
        message.replyTo = new Messenger(handler);
        try {
            if (bridge != null) bridge.send(message);
        } catch (RemoteException e) {
            if (active != null) active.stop(Session.Reason.LOST);
        }
    }

    private void tick() {
        if (active != null && active.live(now())) handler.postDelayed(this::tick, 500);
    }

    static long now() {
        return SystemClock.elapsedRealtime();
    }

    @Override
    public void onTimeout(int startId) {
        if (active != null) active.stop(Session.Reason.EXPIRED);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (active != null) active.stop(Session.Reason.LOST);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
