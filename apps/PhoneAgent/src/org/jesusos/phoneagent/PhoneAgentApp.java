package org.jesusos.phoneagent;

import android.app.Application;
import android.os.UserManager;

/**
 * The manifest keeps this process running from the owner's first unlock, so system controls
 * and device actions work without Phone Use, its accessibility service or an open window.
 */
public final class PhoneAgentApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        if (getSystemService(UserManager.class).isSystemUser()) {
            SystemControls.Gate gate =
                    (name, from, to, max) -> Asks.setting(this, name, from, to, max);
            new SystemEndpoint(this, gate).start();
            new ActionsEndpoint(this).start();
        }
    }
}
