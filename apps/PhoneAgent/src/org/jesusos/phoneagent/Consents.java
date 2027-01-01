package org.jesusos.phoneagent;

import android.content.Context;
import android.content.Intent;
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
