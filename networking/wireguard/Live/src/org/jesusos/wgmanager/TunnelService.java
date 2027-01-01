package org.jesusos.wgmanager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.VpnService;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.StoreException;
import org.jesusos.wireguard.TunnelBackend;
import org.jesusos.wireguard.TunnelController;
import org.jesusos.wireguard.TunnelPolicy;
import org.jesusos.wireguard.TunnelProfile;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class TunnelService extends VpnService implements TunnelBackend {
    final class Local extends Binder {
        TunnelService service() {
            return TunnelService.this;
        }
    }

    private static final int POLL_MS = 100;
    private static final int POLL_FAILURE =
            OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL;

    private final Local binder = new Local();
    /** For the visible activity only, on the main thread. Nothing samples in the background. */
    final Traffic traffic = new Traffic();

    private final TunnelController controller = new TunnelController(this);
    private final Map<TunnelPolicy.Attempt, NativeDevice> devices = new HashMap<>();
    private ManagerSession manager;
    private ParcelFileDescriptor tun;
    private InetAddress sink;
    private Thread pump;
    private volatile boolean revoked;
    private boolean restoring;
    private boolean bootStart;

    private final BroadcastReceiver shutdown =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (!Intent.ACTION_SHUTDOWN.equals(intent.getAction())) return;
                    // Android 17's ShutdownThread sets FOREGROUND for a device shutdown.
                    // UserController also sends ACTION_SHUTDOWN when just a profile stops.
                    if ((intent.getFlags() & Intent.FLAG_RECEIVER_FOREGROUND) == 0) return;
                    synchronized (controller) {
                        if (revoked || devices.isEmpty()) return;
                        Set<String> active = new HashSet<>();
                        for (TunnelPolicy.Attempt attempt : devices.keySet())
                            active.add(attempt.id);
                        BootReceiver.saveAtShutdown(context, active);
                    }
                }
            };

    @Override
    public void onCreate() {
        super.onCreate();
        registerReceiver(shutdown, new IntentFilter(Intent.ACTION_SHUTDOWN), RECEIVER_NOT_EXPORTED);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return SERVICE_INTERFACE.equals(intent.getAction()) ? super.onBind(intent) : binder;
    }

    // A pause can arrive before the first open. Never consume a restore while unbinding.
    void discardPending() {
        synchronized (controller) {
            if (manager != null) manager.discard();
        }
    }

    ManagerSession session() throws StoreException {
        synchronized (controller) {
            if (revoked) throw new IllegalStateException();
            if (manager == null) {
                Set<String> saved = BootReceiver.take(this);
                manager = new ManagerSession(new AndroidVault(this), controller);
                if (!saved.isEmpty()) {
                    try {
                        // prepare() can displace another VPN. Check all transports first and
                        // prepare exactly once. Android rechecks ownership at each establish().
                        if (!BootReceiver.anotherVpnActive(this) && prepare(this) == null) {
                            restoring = true;
                            manager.restore(saved);
                        }
                    } catch (RuntimeException unavailable) {
                        // Leave manual startup available after a platform error.
                    } finally {
                        restoring = false;
                    }
                }
            }
            return manager;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            try {
                showForeground();
            } catch (RuntimeException denied) {
                BootReceiver.discard(this);
                stopSelf(id);
                return START_NOT_STICKY;
            }
            SessionActivity.WORK.execute(() -> restore(id));
        } else {
            synchronized (controller) {
                if (tun == null) stopSelf(id);
                else showForeground();
            }
        }
        return START_NOT_STICKY;
    }

    private void showForeground() {
        String channel = "wireguard";
        getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel(
                                channel, "WireGuard", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open =
                PendingIntent.getActivity(
                        this,
                        0,
                        new Intent(this, LiveActivity.class),
                        PendingIntent.FLAG_IMMUTABLE);
        startForeground(
                1,
                new Notification.Builder(this, channel)
                        .setSmallIcon(android.R.drawable.ic_lock_lock)
                        .setContentTitle("WireGuard VPN")
                        .setContentText("Manage tunnels and reserved routes")
                        .setOngoing(true)
                        .setContentIntent(open)
                        .build());
    }

    private void restore(int id) {
        synchronized (controller) {
            try {
                bootStart = true;
                session();
            } catch (StoreException | RuntimeException unavailable) {
                // The user can still start tunnels manually after storage recovers.
            } finally {
                bootStart = false;
                if (tun == null && stopSelfResult(id)) stopForeground(STOP_FOREGROUND_REMOVE);
            }
        }
    }

    @Override
    public void onRevoke() {
        synchronized (controller) {
            closeSession();
        }
        stopSelf();
    }

    private void closeSession() {
        revoked = true;
        controller.revoke();
        releaseTun();
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(shutdown);
        synchronized (controller) {
            // Destruction during shutdown is not a user request to disconnect.
            closeSession();
        }
        super.onDestroy();
    }

    boolean revoked() {
        return revoked;
    }

    private void releaseTun() {
        ParcelFileDescriptor previous = tun;
        tun = null;
        if (previous != null)
            try {
                previous.close();
            } catch (IOException ignored) {
            }
    }

    @Override
    public void capture(TunnelPolicy.Capture plan) {
        if (plan.reserved.isEmpty()) {
            releaseTun();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        if (revoked || (!restoring && prepare(this) != null)) throw new IllegalStateException();
        Builder builder =
                new Builder()
                        .setSession("WireGuard")
                        .setMtu(1280)
                        .setBlocking(false)
                        .setMetered(false);
        InetAddress nextSink = null;
        try {
            builder.addAddress(InetAddress.getByAddress(Packet.V4), 32);
            builder.addAddress(InetAddress.getByAddress(Packet.V6), 128);
            for (TunnelPolicy.Prefix p : plan.prefixes) builder.addRoute(p.network, p.length);
            if (plan.dnsMode == TunnelPolicy.DnsMode.TUNNEL) {
                for (InetAddress resolver : plan.dnsOwner.resolvers) builder.addDnsServer(resolver);
            } else if (plan.dnsMode == TunnelPolicy.DnsMode.BLOCK) {
                nextSink = InetAddress.getByAddress(new byte[] {(byte) 192, 0, 2, (byte) 253});
                builder.addDnsServer(nextSink);
            }
        } catch (IOException impossible) {
            throw new AssertionError();
        }
        // Start while the activity is visible. onStartCommand checks the committed TUN.
        if (tun == null && !bootStart) startService(new Intent(this, TunnelService.class));
        ParcelFileDescriptor next = builder.establish();
        if (next == null) throw new IllegalStateException();
        releaseTun();
        tun = next;
        sink = nextSink;
        if (pump == null) {
            pump = new Thread(this::forward, "WireGuard packets");
            pump.start();
        }
    }

    @Override
    public void start(TunnelPolicy.Attempt attempt, TunnelProfile profile, Events events) {
        NativeDevice device = new NativeDevice(this, attempt, profile, events);
        devices.put(attempt, device);
        // Ready for dispatch. The UI reports handshake time separately.
        events.online(attempt);
    }

    @Override
    public void stop(TunnelPolicy.Attempt attempt) {
        NativeDevice device = devices.remove(attempt);
        if (device != null) device.shutdown();
    }

    /** Current counters by tunnel number. A tunnel can lose its device in the packet pump. */
    Map<Integer, Traffic.Sample> stats() {
        synchronized (controller) {
            Map<Integer, Traffic.Sample> samples = new HashMap<>();
            for (NativeDevice device : devices.values()) {
                String id = device.attempt.id;
                long handshake = device.sample();
                TunnelPolicy.Status status = controller.status(id);
                samples.put(
                        Integer.parseInt(id.substring("lab-".length())),
                        new Traffic.Sample(handshake, status.txBytes, status.rxBytes));
            }
            return samples;
        }
    }

    private static StructPollfd poll(FileDescriptor fd, NativeDevice device) {
        StructPollfd item = new StructPollfd();
        item.fd = fd;
        item.events = (short) OsConstants.POLLIN;
        item.userData = device;
        return item;
    }

    private void forward() {
        byte[] buffer = new byte[65535];
        while (true) {
            StructPollfd[] inputs;
            synchronized (controller) {
                if (tun == null) {
                    pump = null;
                    return;
                }
                inputs = new StructPollfd[devices.size() + 1];
                inputs[0] = poll(tun.getFileDescriptor(), null);
                int i = 1;
                for (NativeDevice d : devices.values()) inputs[i++] = poll(d.channel, d);
            }
            try {
                if (Os.poll(inputs, POLL_MS) == 0) continue;
            } catch (ErrnoException changed) {
                if (changed.errno != OsConstants.EINTR) SystemClock.sleep(POLL_MS);
                continue;
            }
            // A shared TUN error cannot be attributed to any one tunnel. Keep capture
            // and all devices intact. Back off outside the lock until recovery or replacement.
            if ((inputs[0].revents & POLL_FAILURE) != 0) {
                SystemClock.sleep(POLL_MS);
                continue;
            }
            // Never hold the controller while waiting. Reject old handles after reconfiguration.
            synchronized (controller) {
                if (tun == null || tun.getFileDescriptor() != inputs[0].fd) continue;
                // Remove failed devices from the next poll before dispatching even a
                // simultaneous POLLIN. Only an explicit Stop can release their routes.
                for (int i = 1; i < inputs.length; i++) {
                    if ((inputs[i].revents & POLL_FAILURE) == 0) continue;
                    NativeDevice device = (NativeDevice) inputs[i].userData;
                    if (devices.get(device.attempt) == device) {
                        device.sample();
                        controller.block(device.attempt.id);
                    }
                }
                for (StructPollfd item : inputs) {
                    if ((item.revents & OsConstants.POLLIN) == 0) continue;
                    NativeDevice device = (NativeDevice) item.userData;
                    if (device != null && devices.get(device.attempt) != device) continue;
                    try {
                        int n = Os.read(item.fd, buffer, 0, buffer.length);
                        if (n <= 0 || n > 1280) continue;
                        Packet packet = new Packet(buffer, n);
                        InetAddress remote = packet.remote(device != null);
                        if (remote == null || remote.equals(sink)) continue;
                        if (device == null) {
                            NativeDevice owner = devices.get(controller.route(remote).attempt);
                            if (owner != null && owner.translate(packet, false))
                                Os.write(owner.channel, buffer, 0, n);
                        } else if (controller.accepts(device.attempt, remote)
                                && device.translate(packet, true)) {
                            Os.write(inputs[0].fd, buffer, 0, n);
                        }
                    } catch (IOException | ErrnoException dropped) {
                        // Nonblocking packet I/O. Never retry through another device.
                    }
                }
            }
        }
    }
}
