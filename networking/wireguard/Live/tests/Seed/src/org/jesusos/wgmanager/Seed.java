package org.jesusos.wgmanager;

import android.app.Instrumentation;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;

import org.jesusos.wireguard.ManagerSession;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Same-signed test instrumentation only. No interface in the VPN app accepts external input. */
public final class Seed extends Instrumentation {
    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            if (!Build.HARDWARE.equals("ranchu")
                    || !getTargetContext().getSystemService(UserManager.class).isSystemUser())
                throw new IllegalStateException();
            AndroidVault vault = new AndroidVault(getTargetContext());
            ManagerSession manager = new ManagerSession(vault);
            if (!manager.rows().isEmpty()) throw new IllegalStateException();
            for (String name : new String[] {"a", "b", "c", "d", "conflict"}) {
                try (InputStream input = getContext().getAssets().open(name + ".conf")) {
                    String config = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    if (!manager.save(manager.validate(config))) throw new IllegalStateException();
                }
            }
            if (new ManagerSession(vault).rows().size() != 5) throw new IllegalStateException();
            result.putString("import", "PASS");
        } catch (Exception failure) {
            result.putString("import", "FAIL");
        }
        finish(-1, result);
    }
}
