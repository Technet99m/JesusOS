package android.app;

import android.os.State;

public final class NotificationManager {
    public boolean isNotificationPolicyAccessGranted() {
        return State.is("policy_access");
    }
}
