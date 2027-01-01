package org.jesusos.phoneagent;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

import java.util.Map;
import java.util.TreeMap;

/** Everything a user may have to turn on for the actions and for Phone Use. */
final class Consents {
    private Consents() {}

    static Map<String, Consent> all(Context context) {
        Map<String, Consent> all = new TreeMap<>();
        add(
                all,
                new Consent(
                        "phone_access",
                        "Turn on Phone access in the settings of T3 Code. Agents can then use apps"
                                + " on this phone.",
                        () -> Access.allowed(context),
                        () ->
                                show(
                                        context,
                                        new Intent(Intent.ACTION_APPLICATION_PREFERENCES)
                                                .setPackage(Access.ASSISTANT))));
        add(
                all,
                new Consent(
                        "screen_access",
                        "Turn on Phone Use in Android's Accessibility settings. Agents can then"
                                + " read and touch the screen during a task.",
                        AgentService::connected,
                        () -> show(context, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        add(
                all,
                new Consent(
                        "bluetooth",
                        "Allow Nearby devices for Phone Use. Agents can then turn Bluetooth on or"
                                + " off. If Android shows no dialog, it is in Settings under Apps,"
                                + " Phone Use, Permissions.",
                        () -> Bluetooth.allowed(context),
                        () -> show(context, ConsentActivity.nearby(context))));
        add(
                all,
                new Consent(
                        "do_not_disturb",
                        "Turn on Phone Use in Android's list of apps with Do Not Disturb access."
                                + " Agents can then switch silent mode, and with it Do Not Disturb,"
                                + " on or off.",
                        () ->
                                context.getSystemService(NotificationManager.class)
                                        .isNotificationPolicyAccessGranted(),
                        () ->
                                show(
                                        context,
                                        new Intent(
                                                Settings
                                                        .ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))));
        add(
                all,
                new Consent(
                        "install_apps",
                        "Allow Phone Use to install unknown apps in Android's settings. The user"
                                + " still approves every single app.",
                        context.getPackageManager()::canRequestPackageInstalls,
                        () ->
                                show(
                                        context,
                                        new Intent(
                                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                Uri.fromParts(
                                                        "package",
                                                        context.getPackageName(),
                                                        null)))));
        add(
                all,
                new Consent(
                        "notification_access",
                        "Turn on notification access for Phone Use in Android's settings. Agents"
                                + " can then read notifications when asked, and answer one after a"
                                + " confirmation on the phone.",
                        () -> NotificationAccess.granted(context),
                        () ->
                                show(
                                        context,
                                        new Intent(
                                                        Settings
                                                                .ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                                .putExtra(
                                                        Settings
                                                                .EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                                        NotificationAccess.component(context)
                                                                .flattenToString()))));
        return all;
    }

    private static void add(Map<String, Consent> all, Consent consent) {
        all.put(consent.name, consent);
    }

    /** Android lets this process open a page from the background, because it is persistent. */
    static void show(Context context, Intent page) {
        context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
