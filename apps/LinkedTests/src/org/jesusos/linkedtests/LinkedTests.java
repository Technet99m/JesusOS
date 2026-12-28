package org.jesusos.linkedtests;

import android.Manifest;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import java.net.CookieHandler;
import java.net.URL;
import org.jesusos.assistant.fixture.linked.TestAccess;

/** Runs {@link Scenario} on an emulator. Reports only fixed names and numbers. */
public final class LinkedTests extends Instrumentation {
    private Bundle arguments;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? new Bundle() : arguments;
        start();
    }

    /** Instrumentation calls this on its own thread, so blocking on the network is allowed. */
    @Override
    public void onStart() {
        Bundle result = new Bundle();
        Scenario scenario = null;
        try {
            checkDevice(result);
            URL endpoint =
                    HttpT3.endpoint(arguments.getString("port"), arguments.getString("nonce"));
            String phase = arguments.getString("phase");
            int pid = Process.myPid();
            SharedPreferences preferences =
                    getTargetContext().getSharedPreferences("linked-tests", Context.MODE_PRIVATE);
            if ("launch".equals(phase)) {
                require(!arguments.containsKey("previous"));
                require(preferences.edit().clear().commit());
                scenario = new Scenario(endpoint, TestAccess.store(preferences));
                scenario.launch();
                result.putString("passed", Scenario.LAUNCHED);
            } else {
                require("recover".equals(phase) || "retry".equals(phase));
                int previous = Integer.parseInt(arguments.getString("previous"));
                require(previous > 0 && previous != pid);
                scenario = new Scenario(endpoint, TestAccess.store(preferences));
                if ("recover".equals(phase)) {
                    scenario.recover();
                    // The uncertain follow-up stays on disk for the retry phase.
                    result.putString("passed", Scenario.RECOVERED);
                } else {
                    scenario.retry();
                    require(preferences.edit().clear().commit());
                    result.putString("passed", Scenario.RETRIED);
                }
            }
            result.putString("phase", phase);
            result.putInt("pid", pid);
            result.putString("result", "PASS");
        } catch (Throwable failure) {
            result.putString("result", "FAIL");
            result.putString("failed", scenario == null ? "setup" : scenario.stage());
            result.putInt("line", line(failure, scenario == null));
        }
        finish(
                result.containsKey("passed") ? Activity.RESULT_OK : Activity.RESULT_CANCELED,
                result);
    }

    private void checkDevice(Bundle result) throws PackageManager.NameNotFoundException {
        Context self = getTargetContext();
        require("org.jesusos.linkedtests".equals(self.getPackageName()));
        require("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        UserManager users = self.getSystemService(UserManager.class);
        require(users.isSystemUser() && users.isUserUnlocked());
        PackageInfo info =
                self.getPackageManager()
                        .getPackageInfo(self.getPackageName(), PackageManager.GET_PERMISSIONS);
        require((info.applicationInfo.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(info.requestedPermissions != null);
        boolean internet = false;
        boolean split = false;
        for (int i = 0; i < info.requestedPermissions.length; i++) {
            String permission = info.requestedPermissions[i];
            if (Manifest.permission.INTERNET.equals(permission)) {
                require(!internet);
                internet = true;
            } else {
                // Android 17 splits INTERNET for earlier targets. Never accept an
                // explicitly requested local network permission or any other addition.
                require(
                        !split
                                && Build.VERSION.SDK_INT >= 37
                                && info.applicationInfo.targetSdkVersion < 37);
                require("android.permission.ACCESS_LOCAL_NETWORK".equals(permission));
                require(
                        (info.requestedPermissionsFlags[i]
                                        & PackageInfo.REQUESTED_PERMISSION_IMPLICIT)
                                != 0);
                split = true;
            }
        }
        require(internet);
        result.putString("local_network", split ? "implicit" : "absent");
        require(CookieHandler.getDefault() == null);
    }

    /** A line in this file for setup, or otherwise in Scenario. Zero if unknown. */
    private static int line(Throwable failure, boolean setup) {
        String name = (setup ? LinkedTests.class : Scenario.class).getName();
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().equals(name) && !frame.getMethodName().equals("require")) {
                return Math.max(0, frame.getLineNumber());
            }
        }
        return 0;
    }

    private static void require(boolean ok) {
        if (!ok) {
            throw new AssertionError();
        }
    }
}
