package org.jesusos.wgmanager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.provider.Settings;

import java.util.Collections;
import java.util.Set;

/** BOOT_COMPLETED arrives after unlock, when the credential-protected vault is available. */
public final class BootReceiver extends BroadcastReceiver {
    private static SharedPreferences state(Context context) {
        return context.getSharedPreferences("tunnel-startup", Context.MODE_PRIVATE);
    }

    private static int boot(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    static void remember(Context context, Set<String> active) {
        state(context).edit().putInt("boot", boot(context)).putStringSet("active", active).apply();
    }

    static Set<String> pending(Context context) {
        SharedPreferences prefs = state(context);
        int previous = prefs.getInt("boot", -1);
        // Android can redeliver BOOT_COMPLETED when a force-stopped app is opened.
        if (previous < 0 || previous != boot(context) - 1) return Collections.emptySet();
        return prefs.getStringSet("active", Collections.emptySet());
    }

    static boolean anotherVpnActive(Context context) {
        ConnectivityManager networks = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = networks.getNetworkCapabilities(networks.getActiveNetwork());
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) || pending(context).isEmpty())
            return;
        try {
            if (anotherVpnActive(context) || VpnService.prepare(context) != null) return;
            context.startForegroundService(
                    new Intent(context, TunnelService.class)
                            .setAction(Intent.ACTION_BOOT_COMPLETED));
        } catch (IllegalStateException | SecurityException denied) {
            // A restricted app must wait for a manual start. Never launch UI at boot.
        }
    }
}
