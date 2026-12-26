package org.jesusos.wireguard;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.util.UUID;
import javax.crypto.KeyAgreement;

/** Runs {@link ProfileChecks} and {@link StoreChecks} on the device, then audits its own log. */
public final class ProfileTests extends Instrumentation {
    private static final String TAG = "ProfileTests";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        ProfileChecks checks = new ProfileChecks();
        String stage = "setup";
        boolean passed = false;
        try {
            result.putInt("sdk", Build.VERSION.SDK_INT);
            result.putString("provider", provider());
            requireNoPermissions();
            String begin = "begin " + UUID.randomUUID();
            String end = "end " + UUID.randomUUID();
            Log.i(TAG, begin);
            for (ProfileChecks.Case test : ProfileChecks.Case.values()) {
                stage = test.name();
                checks.run(test);
            }
            StoreChecks storage = new StoreChecks(getContext(), checks);
            for (StoreChecks.Case test : StoreChecks.Case.values()) {
                stage = test.name();
                storage.run(test);
            }
            result.putString("hardlink", storage.hardLinkResult);
            stage = "logs";
            Log.i(TAG, end);
            // Both markers must be present, or an unreadable or pruned log would look clean.
            String log = readOwnLog(begin, end);
            ProfileChecks.check(!checks.discloses(log));
            passed = true;
        } catch (Throwable failure) {
            // Report only fixed tokens and a line number, never the failure itself.
            result.putString("failed", stage);
            result.putInt("line", Math.max(ProfileChecks.line(failure), StoreChecks.line(failure)));
        }
        if (passed) {
            result.putString("passed", ProfileChecks.names() + "," + StoreChecks.names() + ",logs");
        }
        result.putString("result", passed ? "PASS" : "FAIL");
        finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    /** The provider that import will get. Both lookups must agree. */
    private static String provider() throws Exception {
        String name = KeyFactory.getInstance("XDH").getProvider().getName();
        ProfileChecks.check(name.equals(KeyAgreement.getInstance("XDH").getProvider().getName()));
        return name;
    }

    private void requireNoPermissions() throws PackageManager.NameNotFoundException {
        PackageInfo info =
                getContext()
                        .getPackageManager()
                        .getPackageInfo(
                                getContext().getPackageName(), PackageManager.GET_PERMISSIONS);
        ProfileChecks.check(info.requestedPermissions == null);
        ProfileChecks.check(
                getContext().checkSelfPermission(android.Manifest.permission.INTERNET)
                        == PackageManager.PERMISSION_DENIED);
    }

    /** An app can read its own UID's log entries without any permission. */
    private static String readOwnLog(String begin, String end) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        do {
            java.lang.Process logcat =
                    new ProcessBuilder(
                                    "/system/bin/logcat",
                                    "-d",
                                    "-v",
                                    "threadtime",
                                    "--pid=" + Process.myPid())
                            .redirectErrorStream(true)
                            .start();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = logcat.getInputStream()) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
            } finally {
                logcat.destroy();
            }
            String log = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            if (log.contains(begin) && log.contains(end)) return log;
            SystemClock.sleep(200);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError();
    }
}
