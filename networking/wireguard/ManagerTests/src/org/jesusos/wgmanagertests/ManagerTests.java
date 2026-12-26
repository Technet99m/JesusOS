package org.jesusos.wgmanagertests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** Self-instrumentation for one fresh, same-signed, test-only Tunnel lab on the owner emulator. */
public final class ManagerTests extends Instrumentation {
    private static final String SELF = "org.jesusos.wgmanagertests";
    private static final String APP = "org.jesusos.wgmanager";
    private static final String PASSED = "invalid,review,save,independent,conflict,restore,remove";
    private static final String EMPTY = "No saved profiles yet.";
    private static final String STOPPED = "Simulated · Stopped";
    private static final long STEP_MS = 8_000;

    private UiAutomation ui;
    private String launcher;
    private KeyguardManager guard;
    private PowerManager power;
    private long deadline;
    private String stage = "setup";

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            deadline = SystemClock.elapsedRealtime() + 90_000;
            setup();
            exercise();
        } catch (Exception | AssertionError failure) {
            // No exception text, UI dumps, credentials, events or raw stack traces.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().equals(ManagerTests.class.getName())
                        && frame.getMethodName().equals("exercise")) {
                    line = frame.getLineNumber();
                    break;
                }
            }
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line);
            finish(Activity.RESULT_CANCELED, result);
            return;
        }
        result.putString("result", "PASS");
        result.putString("passed", PASSED);
        finish(Activity.RESULT_OK, result);
    }

    private void setup() throws PackageManager.NameNotFoundException {
        Context self = getTargetContext();
        require(SELF.equals(self.getPackageName()));
        require("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        UserManager users = self.getSystemService(UserManager.class);
        require(users.isSystemUser() && users.isUserUnlocked());
        guard = self.getSystemService(KeyguardManager.class);
        power = self.getSystemService(PowerManager.class);
        checkActive();
        PackageManager pm = self.getPackageManager();
        require(pm.checkSignatures(SELF, APP) == PackageManager.SIGNATURE_MATCH);
        for (String name : new String[] {SELF, APP}) {
            PackageInfo info = pm.getPackageInfo(name, PackageManager.GET_PERMISSIONS);
            require((info.applicationInfo.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
            require(info.requestedPermissions == null || info.requestedPermissions.length == 0);
        }
        stage = "resolve_launcher";
        ResolveInfo home =
                pm.resolveActivity(
                        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                        PackageManager.MATCH_DEFAULT_ONLY);
        require(home != null && home.activityInfo != null);
        launcher = home.activityInfo.packageName;
        require(!APP.equals(launcher) && !"android".equals(launcher));
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.packageNames = new String[] {APP, launcher};
        info.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(info);
    }

    private void exercise() throws GeneralSecurityException {
        stage = "fresh";
        launch();
        ready("fresh");
        empty();

        stage = "invalid";
        enter("[Interface]\nPostUp = invalid-test-directive\n");
        expect("status", "Shell hooks are not supported at line 2");
        empty();

        stage = "review";
        String first = fixture(1);
        review(first, 1);
        tap(0, "discard");
        expect("status", "Input cleared.");
        empty();

        stage = "save";
        save(first, 1);
        enter(first);
        expect("status", "A saved profile already uses this interface identity");
        absent("save");
        save(fixture(2), 2);

        stage = "independent";
        simulate(1, "start", 1);
        simulate(2, "start", 1);
        state(1, 1);
        simulate(1, "restart", 2);
        state(2, 1);
        simulate(1, "stop", 0);
        state(2, 1);
        simulate(1, "start", 3);
        state(2, 1);

        stage = "conflict";
        // Same route as profile 1, with a freshly generated interface identity.
        save(fixture(1), 3);
        tap(3, "start");
        expect("status", "Another simulation already reserves these routes, DNS or port");
        state(3, 0);
        state(1, 3);
        state(2, 1);

        stage = "restore";
        review(fixture(4), 4);
        reopen("restore");
        absent("save");
        absent("review");
        for (int i = 1; i <= 3; i++) state(i, 0);
        // Reusing slot 4 proves the unapproved import never reached the restored store.
        review(fixture(4), 4);
        tap(0, "discard");
        expect("status", "Input cleared.");
        simulate(2, "start", 1);
        simulate(2, "stop", 0);

        stage = "remove";
        delete(3, false);
        state(3, 0);
        delete(3, true);
        delete(2, true);
        delete(1, true);
        empty();
        reopen("removed");
        empty();
    }

    private void launch() {
        checkActive();
        getTargetContext()
                .startActivity(
                        new Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)
                                .setClassName(APP, APP + ".ManagerActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void ready(String phase) {
        stage = phase + "_manager_focus";
        awaitFocus(APP, "status", 250);
        stage = phase + "_ready";
        expect("status", "Ready. All simulations start stopped.");
        stage = phase;
    }

    private static boolean focused(AccessibilityNodeInfo root, String pkg) {
        if (root == null || !matches(pkg, root.getPackageName())) return false;
        AccessibilityWindowInfo window = root.getWindow();
        return window != null && window.isFocused() && window.isActive();
    }

    // During Home and dialog animations the active root can briefly point at a different
    // window. Require stable focus and, for this app, an element unique to the expected screen.
    private void awaitFocus(String pkg, String id, long settleMs) {
        long until = SystemClock.elapsedRealtime() + STEP_MS;
        long since = 0;
        int window = -1;
        do {
            AccessibilityNodeInfo current = root();
            if (focused(current, pkg) && (id == null || !find(current, id).isEmpty())) {
                if (window != current.getWindowId()) {
                    window = current.getWindowId();
                    since = SystemClock.elapsedRealtime();
                } else if (SystemClock.elapsedRealtime() - since >= settleMs) {
                    return;
                }
            } else {
                window = -1;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError();
    }

    private void reopen(String phase) {
        stage = phase + "_home";
        require(ours(root()));
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME));
        stage = phase + "_launcher_focus";
        // Only observe package and window identity outside the test app.
        awaitFocus(launcher, null, 900);
        stage = phase + "_launch";
        launch();
        // Android may defer or suppress an immediate activity switch following Home.
        // Retry the explicit launch once, only if the same launcher still holds focus.
        long retryAt = SystemClock.elapsedRealtime() + 5_000;
        while (SystemClock.elapsedRealtime() < retryAt) {
            if (ours(root())) break;
            SystemClock.sleep(100);
        }
        if (SystemClock.elapsedRealtime() >= retryAt && focused(root(), launcher)) {
            stage = phase + "_relaunch";
            launch();
        }
        ready(phase);
    }

    /** Fresh XDH keys for each synthetic profile. No fixtures on disk or clipboard. */
    private static String fixture(int route) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("XDH");
        String secret = key(generator.generateKeyPair().getPrivate().getEncoded(), 48);
        String peer = key(generator.generateKeyPair().getPublic().getEncoded(), 44);
        return "[Interface]\nPrivateKey = "
                + secret
                + "\nAddress = 10.73.0.2/32\n"
                + "[Peer]\nPublicKey = "
                + peer
                + "\nAllowedIPs = 10.73."
                + route
                + ".0/24\nEndpoint = 192.0.2.1:51820\n";
    }

    // The Android provider's RFC 8410 key encodings have the 32 raw bytes at the end.
    private static String key(byte[] encoded, int size) {
        require(encoded.length == size);
        byte[] raw = Arrays.copyOfRange(encoded, size - 32, size);
        try {
            return Base64.getEncoder().encodeToString(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
            Arrays.fill(encoded, (byte) 0);
        }
    }

    private void enter(String input) {
        AccessibilityNodeInfo field = await(0, "config", null);
        require(field.isEditable() && field.isPassword());
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, input);
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
        tap(0, "validate");
    }

    private void review(String input, int slot) {
        enter(input);
        expect("status", "Valid test profile. Nothing saved yet.");
        expect(
                "review",
                "Test profile "
                        + slot
                        + "\nPeers 1 · Routes 1\n"
                        + "Save the full configuration, including its keys, on this device?");
        expect("save", "Save encrypted");
    }

    private void save(String input, int slot) {
        review(input, slot);
        tap(0, "save");
        expect("status", "Saved on this device. Simulation stopped.");
        state(slot, 0);
    }

    private void simulate(int slot, String action, int run) {
        tap(slot, action);
        state(slot, run);
    }

    private void state(int slot, int run) {
        await(slot, "state", run == 0 ? STOPPED : "Simulated · Running · Run " + run);
    }

    private void delete(int slot, boolean confirm) {
        stage = confirm ? "delete_dialog" : "cancel_dialog";
        tap(slot, "delete");
        awaitFocus(APP, "android:id/message", 200);
        expect(
                "android:id/message",
                "Delete test profile " + slot + " and its storage key from this device?");
        tap(0, confirm ? "android:id/button1" : "android:id/button2");
        stage = confirm ? "delete_focus" : "cancel_focus";
        awaitFocus(APP, "status", 300);
        stage = "remove";
        if (confirm) {
            expect("status", "Test profile deleted.");
            long until = SystemClock.elapsedRealtime() + STEP_MS;
            do {
                AccessibilityNodeInfo current = root();
                if (ours(current)
                        && !find(current, "status").isEmpty()
                        && card(current, slot) == null) return;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            throw new AssertionError();
        }
    }

    private void empty() {
        expect("empty", EMPTY);
        absent("name");
        absent("save");
    }

    private void checkActive() {
        require(
                SystemClock.elapsedRealtime() < deadline
                        && power.isInteractive()
                        && !guard.isKeyguardLocked()
                        && !guard.isDeviceLocked());
    }

    private AccessibilityNodeInfo root() {
        checkActive();
        if (Build.VERSION.SDK_INT >= 34) ui.clearCache();
        return ui.getRootInActiveWindow();
    }

    private static boolean matches(String expected, CharSequence actual) {
        return actual != null && expected.contentEquals(actual);
    }

    private static boolean ours(AccessibilityNodeInfo node) {
        return node != null && matches(APP, node.getPackageName());
    }

    private static List<AccessibilityNodeInfo> find(AccessibilityNodeInfo parent, String id) {
        return parent.findAccessibilityNodeInfosByViewId(
                id.startsWith("android:id/") ? id : APP + ":id/" + id);
    }

    private static AccessibilityNodeInfo card(AccessibilityNodeInfo root, int slot) {
        String label = "Test profile " + slot;
        for (AccessibilityNodeInfo row : find(root, "profile")) {
            if (!ours(row)) continue;
            for (AccessibilityNodeInfo title : find(row, "name")) {
                if (ours(title) && !title.isPassword() && matches(label, title.getText()))
                    return row;
            }
        }
        return null;
    }

    private void absent(String id) {
        AccessibilityNodeInfo current = root();
        require(ours(current) && !find(current, "status").isEmpty() && find(current, id).isEmpty());
    }

    private void expect(String id, String text) {
        await(0, id, text);
    }

    private void tap(int slot, String id) {
        AccessibilityNodeInfo button = await(slot, id, null);
        checkActive();
        require(button.isClickable() && button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private AccessibilityNodeInfo await(int slot, String id, String text) {
        long until = SystemClock.elapsedRealtime() + STEP_MS;
        do {
            AccessibilityNodeInfo current = root();
            if (ours(current)) {
                AccessibilityNodeInfo parent = slot == 0 ? current : card(current, slot);
                if (parent != null) {
                    for (AccessibilityNodeInfo node : find(parent, id)) {
                        if (!ours(node) || !node.isEnabled()) continue;
                        // The masked editor is a write-only target. Never query its value.
                        if (node.isPassword() != id.equals("config")) continue;
                        if (text != null && !matches(text, node.getText())) continue;
                        if (node.isVisibleToUser()) return node;
                        node.performAction(
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                        .getId());
                    }
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError();
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
