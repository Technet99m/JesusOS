package org.jesusos.fixturetests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

/** Fixed, in-process instrumentation for two same-signed emulator fixtures. */
public final class FixtureTests extends Instrumentation {
    private static final String TARGET = "org.jesusos.testtarget";
    private static final String ASSISTANT = "org.jesusos.assistant.fixture";
    private static final String RECIPIENT = ASSISTANT + ":diagnostics";
    private static final String DRAFT = "Retain this synthetic draft on rotation";
    private static final String REVIEW_WINDOW =
            " u0 " + ASSISTANT + "/" + ASSISTANT + ".DiagnosticActivity}";
    private static final String SHADE_WINDOW = " u0 NotificationShade}";
    private static final long WAIT_MS = 5_000;
    private static final long SETTLE_MS = 1_000;

    private Activity targetActivity;
    private UiAutomation ui;
    private KeyguardManager keyguard;
    private String stage = "setup";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            checkFixtures();
            ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = ui.getServiceInfo();
            info.packageNames = new String[] {TARGET, ASSISTANT};
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(info);
            testReport();
            stage("assistant");
            AssistTest.run(this);
        } catch (RuntimeException | AssertionError | PackageManager.NameNotFoundException e) {
            // No UI text, event payloads or exception details in the host's result stream.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            for (StackTraceElement frame : e.getStackTrace()) {
                if (FixtureTests.class.getName().equals(frame.getClassName())
                        && !frame.getMethodName().equals("require")
                        && !result.containsKey("runner_line")) {
                    result.putInt("runner_line", frame.getLineNumber());
                }
                if (AssistTest.class.getName().equals(frame.getClassName())) {
                    result.putInt("assist_line", frame.getLineNumber());
                    break;
                }
            }
            finish(Activity.RESULT_CANCELED, result);
            return;
        }
        result.putString("result", "PASS");
        result.putString("passed", "form,preview,shade,cancel,approval,retry,assistant");
        finish(Activity.RESULT_OK, result);
    }

    private void checkFixtures() throws PackageManager.NameNotFoundException {
        keyguard = getTargetContext().getSystemService(KeyguardManager.class);
        require(!keyguard.isKeyguardLocked() && TARGET.equals(getTargetContext().getPackageName()));
        PackageManager pm = getTargetContext().getPackageManager();
        require(pm.checkSignatures(TARGET, ASSISTANT) == PackageManager.SIGNATURE_MATCH);
        for (String name : new String[] {TARGET, ASSISTANT}) {
            require((pm.getApplicationInfo(name, 0).flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        }
    }

    private void testReport() {
        stage("form");
        targetActivity =
                startActivitySync(
                        new Intent(Intent.ACTION_MAIN)
                                .setClassName(TARGET, TARGET + ".MainActivity")
                                .addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK
                                                | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        enter(TARGET, "feedback", DRAFT);
        tap(TARGET, "inject_fault");
        await(TARGET, "status", "E_FIXTURE_01", WAIT_MS);

        stage("preview");
        require(shell("pidof " + RECIPIENT).isEmpty());
        tap(TARGET, "review_report");
        checkPreview("E_FIXTURE_01");
        click("diagnostic_build");
        checkPreview("Build ");

        stage("shade");
        coverReviewWithShade();

        stage("cancel");
        require(shell("pidof " + RECIPIENT).isEmpty());
        click("diagnostic_cancel");
        await(TARGET, "feedback", DRAFT, WAIT_MS);
        // Reviewing and cancelling must not start the recipient.
        require(shell("pidof " + RECIPIENT).isEmpty());
        requirePrivateRecipient();

        stage("approval");
        tap(TARGET, "review_report");
        checkPreview("E_FIXTURE_01");
        stage("approval_button");
        click("diagnostic_approve");
        stage("approval_receipt");
        expect("diagnostic_notice", "Received once");
        String receipt = text("diagnostic_notice");
        require(
                receipt.startsWith("Simulated receipt")
                        && receipt.contains("E_FIXTURE_01")
                        && receipt.contains("fingerprint not included"));
        String process = shell("pidof " + RECIPIENT);
        require(process.matches("[0-9]+") && !process.equals(shell("pidof " + ASSISTANT)));
        click("diagnostic_retry");
        expect("diagnostic_notice", "Original receipt found");
        // The same request and diagnosis, from the same process.
        require(
                text("diagnostic_notice")
                        .replace("Original receipt found", "Received once")
                        .equals(receipt));
        require(shell("pidof " + RECIPIENT).equals(process));
        stage("approval_close");
        click("diagnostic_cancel");

        stage("retry");
        await(TARGET, "feedback", DRAFT, WAIT_MS);
        tap(TARGET, "submit");
        await(TARGET, "status", "Simulated submission 1", WAIT_MS);
        require(value(await(TARGET, "feedback", null, WAIT_MS)).isEmpty());
    }

    /** Losing focus to the shade must neither send the report nor change what was reviewed. */
    private void coverReviewWithShade() {
        String preview = text("diagnostic_preview");
        require(
                preview.matches(
                        Pattern.quote("JesusOS Test Target\n")
                                + "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}"
                                + "(\\.[0-9]{1,9})?Z"
                                + Pattern.quote(
                                        "\nReproduce by triggering the form fault.\n"
                                                + "event=feedback_rejected code=E_FIXTURE_01"
                                                + "\nBuild "
                                                + Build.FINGERPRINT)));
        expectChecked("diagnostic_build");
        String notice = text("diagnostic_notice");
        require(notice.startsWith("Local simulation only."));
        String label = text("diagnostic_approve");
        // Accessibility returns the displayed label, including Material's all-caps style.
        require(
                label.equals("Approve and send to simulation")
                        || label.equals("APPROVE AND SEND TO SIMULATION"));
        String review = awaitFocusedWindow(REVIEW_WINDOW);
        require(shell("pidof " + RECIPIENT).isEmpty());
        try {
            stage("shade_open");
            require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS));
            awaitFocusedWindow(SHADE_WINDOW);
            SystemClock.sleep(SETTLE_MS);
            stage("shade_covered");
            require(focusedWindow().endsWith(SHADE_WINDOW));
            require(shell("pidof " + RECIPIENT).isEmpty());
            // The shade must have held focus until after the process check.
            require(focusedWindow().endsWith(SHADE_WINDOW));
            stage("shade_return");
            require(
                    ui.performGlobalAction(
                            AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE));
            // The window token also proves that the review was not relaunched.
            require(awaitFocusedWindow(REVIEW_WINDOW).equals(review));
            expectDisarmed();
        } catch (RuntimeException | AssertionError failure) {
            dismissShade();
            throw failure;
        }
        stage("shade_preview");
        require(text("diagnostic_approve").equals(label));
        require(text("diagnostic_notice").equals(notice));
        require(text("diagnostic_preview").equals(preview));
        expectChecked("diagnostic_build");
        require(shell("pidof " + RECIPIENT).isEmpty());
    }

    /** Observe the returning button before it is armed again, without pressing it. */
    private void expectDisarmed() {
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        do {
            require(!keyguard.isKeyguardLocked());
            if (Build.VERSION.SDK_INT >= 34) ui.clearCache();
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            if (root != null && ASSISTANT.contentEquals(root.getPackageName())) {
                List<AccessibilityNodeInfo> nodes =
                        root.findAccessibilityNodeInfosByViewId(
                                ASSISTANT + ":id/diagnostic_approve");
                if (!nodes.isEmpty()) {
                    require(nodes.size() == 1 && !nodes.get(0).isEnabled());
                    return;
                }
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError();
    }

    /** Best effort after a failure. The caller still reports the original failure and stage. */
    private void dismissShade() {
        try {
            // A slow shade may still be opening, so let it settle before dismissing it.
            SystemClock.sleep(SETTLE_MS);
            ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
            awaitFocusedWindow(REVIEW_WINDOW);
        } catch (RuntimeException | AssertionError ignored) {
            // The run has already failed.
        }
    }

    private String awaitFocusedWindow(String suffix) {
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        do {
            String window = focusedWindow();
            if (window.endsWith(suffix)) return window;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError();
    }

    /** Only the single-display, primary-user emulator is supported. */
    private String focusedWindow() {
        require(!keyguard.isKeyguardLocked());
        try (BufferedReader out =
                new BufferedReader(
                        new InputStreamReader(
                                new ParcelFileDescriptor.AutoCloseInputStream(
                                        ui.executeShellCommand("dumpsys window displays")),
                                StandardCharsets.UTF_8))) {
            String focused = "";
            String line;
            while ((line = out.readLine()) != null) {
                if (focused.isEmpty() && line.trim().startsWith("mCurrentFocus=")) {
                    focused = line.trim();
                }
            }
            return focused;
        } catch (IOException e) {
            throw new AssertionError();
        }
    }

    /** This runner shares the signing key but not the UID, so Android must refuse the bind. */
    private void requirePrivateRecipient() {
        Context context = getTargetContext();
        ServiceConnection connection =
                new ServiceConnection() {
                    @Override
                    public void onServiceConnected(ComponentName name, IBinder binder) {}

                    @Override
                    public void onServiceDisconnected(ComponentName name) {}
                };
        ComponentName component = new ComponentName(ASSISTANT, ASSISTANT + ".DiagnosticService");
        try {
            android.content.pm.ServiceInfo info =
                    context.getPackageManager().getServiceInfo(component, 0);
            require(info.enabled && !info.exported && RECIPIENT.equals(info.processName));
            require(info.applicationInfo.uid != android.os.Process.myUid());
        } catch (PackageManager.NameNotFoundException missing) {
            throw new AssertionError();
        }
        try {
            context.bindService(
                    new Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException expected) {
            return;
        }
        context.unbindService(connection);
        throw new AssertionError();
    }

    private void checkPreview(String marker) {
        String preview = value(await(ASSISTANT, "diagnostic_preview", marker, WAIT_MS));
        require(
                preview.contains("E_FIXTURE_01")
                        && !preview.contains(DRAFT)
                        && !preview.contains("JESUSOS_SYNTHETIC_SECRET")
                        && !preview.contains("secret="));
    }

    void launchAssistant() {
        // Wait for the previous panel to finish closing before testing a fresh invocation.
        await(TARGET, "status", "Simulated submission 1", WAIT_MS);
        getTargetContext()
                .startActivity(
                        new Intent(Intent.ACTION_ASSIST)
                                .setClassName(ASSISTANT, ASSISTANT + ".AssistActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Ends the Assistant process, so the next launch can only show what is on disk. */
    void restartAssistant() {
        require(!shell("pidof " + ASSISTANT).isEmpty());
        shell("am force-stop " + ASSISTANT);
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        while (!shell("pidof " + ASSISTANT).isEmpty()) {
            require(SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(100);
        }
        // Force-stop can leave UiAutomation pointed at the dead window. Observe
        // the underlying activity in our own instrumented process before relaunch.
        awaitTargetFocus();
        require(
                shell(
                                "am start -W -a android.intent.action.ASSIST -n "
                                        + ASSISTANT
                                        + "/.AssistActivity")
                        .lines()
                        .anyMatch("Status: ok"::equals));
    }

    private void awaitTargetFocus() {
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        int statusId = getTargetContext().getResources().getIdentifier("status", "id", TARGET);
        require(statusId != 0);
        boolean[] ready = {false};
        do {
            require(!keyguard.isKeyguardLocked());
            runOnMainSync(
                    () -> {
                        TextView status = targetActivity.findViewById(statusId);
                        ready[0] =
                                !targetActivity.isFinishing()
                                        && !targetActivity.isDestroyed()
                                        && targetActivity.hasWindowFocus()
                                        && status != null
                                        && status.isShown()
                                        && status.getText()
                                                .toString()
                                                .startsWith("Simulated submission 1.");
                    });
            if (ready[0]) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError();
    }

    // Fixed commands only. UiAutomation runs them with the shell identity.
    private String shell(String command) {
        try (BufferedReader out =
                new BufferedReader(
                        new InputStreamReader(
                                new ParcelFileDescriptor.AutoCloseInputStream(
                                        ui.executeShellCommand(command)),
                                StandardCharsets.UTF_8))) {
            StringBuilder reply = new StringBuilder();
            String line;
            while ((line = out.readLine()) != null) {
                require(line.length() + reply.length() < 4096);
                reply.append(line.trim()).append('\n');
            }
            return reply.toString().trim();
        } catch (IOException e) {
            throw new AssertionError();
        }
    }

    /** Selects one exact passage, as a user would with the selection handles. */
    void selectText(String id, String passage) {
        AccessibilityNodeInfo node = await(ASSISTANT, id, passage, WAIT_MS);
        int start = value(node).indexOf(passage);
        Bundle args = new Bundle();
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
        args.putInt(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + passage.length());
        require(!keyguard.isKeyguardLocked());
        require(node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args));
    }

    void expectChecked(String id) {
        require(await(ASSISTANT, id, null, WAIT_MS).isChecked());
    }

    void expectWithout(String id, String... absent) {
        String shown = text(id);
        for (String item : absent) {
            require(!shown.contains(item));
        }
    }

    /** Call after an expectation has confirmed that the intended view is showing. */
    void expectNoText(String substring) {
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        require(root != null && ASSISTANT.contentEquals(root.getPackageName()));
        require(root.findAccessibilityNodeInfosByText(substring).isEmpty());
    }

    void stage(String token) {
        require(token.matches("[a-z_]{1,40}"));
        stage = token;
    }

    void type(String id, String text) {
        enter(ASSISTANT, id, text);
    }

    void click(String id) {
        tap(ASSISTANT, id);
    }

    void clickText(String exactText) {
        // PopupMenu labels are children of the actionable menu row.
        AccessibilityNodeInfo node = await(ASSISTANT, null, exactText, WAIT_MS);
        while (!node.isClickable()) {
            node = node.getParent();
            require(node != null && ASSISTANT.contentEquals(node.getPackageName()));
        }
        performClick(node);
    }

    String text(String id) {
        return value(await(ASSISTANT, id, null, WAIT_MS));
    }

    void expect(String id, String substring) {
        await(ASSISTANT, id, substring, WAIT_MS);
    }

    void expectText(String exactText) {
        expectText(exactText, WAIT_MS);
    }

    void expectText(String exactText, long timeoutMs) {
        await(ASSISTANT, null, exactText, timeoutMs);
    }

    private void tap(String app, String id) {
        performClick(await(app, id, null, WAIT_MS));
    }

    private void performClick(AccessibilityNodeInfo node) {
        require(!keyguard.isKeyguardLocked() && node.isEnabled() && node.isClickable());
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private void enter(String app, String id, String text) {
        AccessibilityNodeInfo node = await(app, id, null, WAIT_MS);
        require(!keyguard.isKeyguardLocked() && node.isEditable() && !node.isPassword());
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        require(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
        require(value(await(app, id, text, WAIT_MS)).equals(text));
    }

    private static String value(AccessibilityNodeInfo node) {
        return node.isShowingHintText() || node.getText() == null ? "" : node.getText().toString();
    }

    // Match by full resource ID, or by exact text for dynamic thread choices.
    private AccessibilityNodeInfo await(String app, String id, String expected, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            require(!keyguard.isKeyguardLocked());
            if (Build.VERSION.SDK_INT >= 34) ui.clearCache();
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            if (root != null && app.contentEquals(root.getPackageName())) {
                List<AccessibilityNodeInfo> nodes =
                        id == null
                                ? root.findAccessibilityNodeInfosByText(expected)
                                : root.findAccessibilityNodeInfosByViewId(app + ":id/" + id);
                for (AccessibilityNodeInfo node : nodes) {
                    if (!app.contentEquals(node.getPackageName()) || node.isPassword()) continue;
                    if (expected != null
                            && !(id == null
                                    ? value(node).equals(expected)
                                    : value(node).contains(expected))) continue;
                    if (node.isVisibleToUser()) {
                        if (node.isEnabled()) return node;
                        continue;
                    }
                    node.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                    .getId());
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError();
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
