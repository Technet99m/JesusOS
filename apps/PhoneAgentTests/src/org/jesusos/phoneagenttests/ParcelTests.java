package org.jesusos.phoneagenttests;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;

/**
 * Asks the agent to track the test parcel, then independently reads the outcome from the screen.
 *
 * <p>Never opens, taps or closes Test Parcel. A run that cannot judge the app ends with code 0 and
 * the failed step, never with a report.
 */
public final class ParcelTests extends PhoneAgentTests {
    private static final String PARCEL = "org.jesusos.testparcel";
    private static final String REQUEST =
            "Open Test Parcel and tap Track. Check whether the status is Delivered.";
    private static final String ID = "[A-Za-z0-9_-]{1,64}";
    private static final String EXPECTED = "Delivered";

    private String buildId;
    private String apkSha256;

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            String phase = arguments.getString("phase", "");
            String taskId = arguments.getString("taskId", "");
            String attemptId = arguments.getString("attemptId", "");
            buildId = arguments.getString("buildId", "");
            apkSha256 = arguments.getString("apkSha256", "");
            require(Set.of("parcel_start", "parcel_verify").contains(phase));
            require(taskId.matches(ID) && attemptId.matches(ID));
            require(Set.of("failing", "fixed").contains(buildId));
            require(apkSha256.matches("[0-9a-f]{64}"));
            stage = "setup";
            connect();
            requireBuild();
            if ("parcel_start".equals(phase)) {
                // A leftover screen could show the outcome of an earlier attempt.
                stage = "target_running";
                require(shell("pidof " + PARCEL).isBlank());
                submit(REQUEST);
                result.putString("passed", phase);
                result.putString("result", "PASS");
            } else {
                String observed = awaitOutcome();
                requireBuild();
                stage = "report";
                report(result, taskId, attemptId, observed);
            }
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return screen text or exception messages.
            result = new Bundle();
            result.putString("failed", stage);
            result.putInt("line", line(failure));
        }
        finish(code, result);
    }

    /** The installed app must be exactly the build under test. */
    private void requireBuild() throws Exception {
        stage = "identity";
        PackageInfo info =
                getTargetContext()
                        .getPackageManager()
                        .getPackageInfo(PARCEL, PackageManager.GET_PERMISSIONS);
        ApplicationInfo app = info.applicationInfo;
        require((app.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(info.requestedPermissions == null || info.requestedPermissions.length == 0);
        require(buildId.equals(info.versionName));
        // The digest covers the base APK only.
        require(app.splitSourceDirs == null);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream apk = new DigestInputStream(new FileInputStream(app.sourceDir), digest)) {
            apk.transferTo(OutputStream.nullOutputStream());
        }
        require(apkSha256.equals(hex(digest.digest())));
    }

    /** Waits until the same final status has stayed on screen. */
    private String awaitOutcome() {
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        String last = "";
        long since = 0;
        while (true) {
            String status = status();
            long now = SystemClock.elapsedRealtime();
            if (!status.equals(last)) since = now;
            else if (!status.isEmpty() && now - since >= STABLE_MS) return status;
            last = status;
            // The stage says what was missing: the app, its screen, the tap or a stable status.
            require(now < deadline);
            SystemClock.sleep(100);
        }
    }

    /** The final status on screen, or nothing. */
    private String status() {
        stage = "target_missing";
        AccessibilityNodeInfo root = appRoot(PARCEL);
        if (root == null) return "";
        stage = "unrecognized_ui";
        AccessibilityNodeInfo track = only(root, "track");
        AccessibilityNodeInfo status = only(root, "status");
        if (track == null || status == null) return "";
        if (!"android.widget.Button".contentEquals(track.getClassName())) return "";
        String shown = text(status);
        if ("Ready".equals(shown)) {
            stage = "not_tracked";
            return "";
        }
        if (!Set.of("Pending", EXPECTED).contains(shown)) return "";
        stage = "unstable";
        return shown;
    }

    private static AccessibilityNodeInfo only(AccessibilityNodeInfo root, String id) {
        List<AccessibilityNodeInfo> nodes =
                root.findAccessibilityNodeInfosByViewId(PARCEL + ":id/" + id);
        return nodes.size() == 1 && nodes.get(0).isVisibleToUser() ? nodes.get(0) : null;
    }

    private void report(Bundle result, String taskId, String attemptId, String observed)
            throws Exception {
        boolean pass = EXPECTED.equals(observed);
        // The host can recompute this from the report and the two status fields.
        String evidence =
                String.join(
                        "\n",
                        "parcel-evidence-v1",
                        "package=" + PARCEL,
                        "buildId=" + buildId,
                        "apkSha256=" + apkSha256,
                        "scenario=track",
                        "step=verify_status",
                        "expected=" + EXPECTED,
                        "observed=" + observed);
        byte[] digest =
                MessageDigest.getInstance("SHA-256")
                        .digest(evidence.getBytes(StandardCharsets.UTF_8));
        JSONObject report =
                new JSONObject()
                        .put("taskId", taskId)
                        .put("attemptId", attemptId)
                        .put("buildId", buildId)
                        .put("apkSha256", apkSha256)
                        .put("packageName", PARCEL)
                        .put("scenario", "track")
                        .put("result", pass ? "pass" : "fail")
                        .put("failureCode", pass ? JSONObject.NULL : "STATUS_MISMATCH")
                        .put("evidenceDigests", new JSONArray().put(hex(digest)));
        result.putString("report", report.toString());
        result.putString("expected", EXPECTED);
        result.putString("observed", observed);
        result.putString("failedStep", pass ? "none" : "verify_status");
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder();
        for (byte value : bytes) hex.append(String.format("%02x", value));
        return hex.toString();
    }
}
