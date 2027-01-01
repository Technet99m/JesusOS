package org.jesusos.wgmanager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.provider.Settings;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** BOOT_COMPLETED arrives after unlock, when the credential-protected vault is available. */
public final class BootReceiver extends BroadcastReceiver {
    private static final String SNAPSHOT = "tunnel-shutdown";

    private static SharedPreferences state(Context context) {
        return context.getSharedPreferences(SNAPSHOT, Context.MODE_PRIVATE);
    }

    private static int boot(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    // Only a running service can receive ACTION_SHUTDOWN. An app stopped from Android's
    // Active apps panel gets no teardown callback and must leave nothing to restore.
    static synchronized void saveAtShutdown(Context context, Set<String> active) {
        try {
            // Finish writing before returning the shutdown broadcast to Android.
            state(context)
                    .edit()
                    .putInt("boot", boot(context))
                    .putStringSet("active", active)
                    .commit();
        } catch (RuntimeException unavailable) {
            // Shutdown can proceed even when credential storage is unavailable.
        }
    }

    private static synchronized boolean pending(Context context) {
        int previous = state(context).getInt("boot", -1);
        // A locked boot may be followed by another reboot before BOOT_COMPLETED is sent.
        if (previous < 0) return false;
        if (previous < boot(context)) return true;
        // A profile can restart without a reboot. Drop its old selection before slot reuse.
        if (!context.deleteSharedPreferences(SNAPSHOT))
            throw new IllegalStateException("Cannot discard WireGuard startup state");
        return false;
    }

    /** Both the activity and boot worker come through here before any slot can be reused. */
    static synchronized Set<String> take(Context context) {
        try {
            if (!pending(context)) return Collections.emptySet();
            SharedPreferences prefs = state(context);
            Set<String> saved = new HashSet<>(prefs.getStringSet("active", Collections.emptySet()));
            if (context.deleteSharedPreferences(SNAPSHOT)) return saved;
        } catch (RuntimeException unavailable) {
            // A corrupt snapshot must not survive deletion and reuse of a profile slot.
            if (context.deleteSharedPreferences(SNAPSHOT)) return Collections.emptySet();
        }
        throw new IllegalStateException("Cannot discard WireGuard startup state");
    }

    @SuppressWarnings("deprecation") // One synchronous snapshot, including per-app VPNs.
    static boolean anotherVpnActive(Context context) {
        ConnectivityManager networks = context.getSystemService(ConnectivityManager.class);
        for (Network network : networks.getAllNetworks()) {
            NetworkCapabilities caps = networks.getNetworkCapabilities(network);
            if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            if (!pending(context)) return;
            Intent start =
                    new Intent(context, TunnelService.class)
                            .setAction(Intent.ACTION_BOOT_COMPLETED);
            if (context.startForegroundService(start) != null) return;
        } catch (RuntimeException denied) {
            // Don't replay a rejected start on a later boot.
        }
        discard(context);
    }

    static void discard(Context context) {
        try {
            take(context);
        } catch (RuntimeException unavailable) {
            // The UI also checks that the snapshot can be consumed before allowing edits.
        }
    }
}
