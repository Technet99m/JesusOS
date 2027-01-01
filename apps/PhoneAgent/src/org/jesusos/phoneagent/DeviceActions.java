package org.jesusos.phoneagent;

import android.content.Context;

import java.util.Map;
import java.util.TreeMap;

/** Every action a local agent can ask for. Nothing outside this list is reachable. */
final class DeviceActions {
    private DeviceActions() {}

    static Map<String, DeviceAction> all(Context context, Map<String, Consent> consents) {
        Map<String, DeviceAction> actions = new TreeMap<>();
        actions.put("consent.open", new OpenConsent(consents));
        actions.put("phone_use.set_app_access", new AppAccess(context));
        PackageActions.addTo(context, actions, consents);
        NotificationActions.addTo(context, consents.get("notification_access"), actions);
        return actions;
    }
}
