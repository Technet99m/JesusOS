package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Drives the assistant's image screen, which the host has already opened over Jelly with the assist
 * key. One phase cancels a review, the next approves the same image, and the last checks the reply
 * against the host's digest. The host collects the request and delivers the reply between the last
 * two phases. The approved request expires 30 seconds after the second phase confirms it.
 *
 * <p>The screen is secure, so this reads only its accessibility tree and never its pixels.
 */
public final class VisualTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final Set<String> PHASES =
            Set.of("visual_setup", "visual_access", "visual_cancel", "visual_send", "visual_done");

    // Keep these the same as JesusAssistant's res/values/visual.xml.
    private static final String PREVIEW_TITLE = "Ask about an image";
    private static final String REVIEW_TITLE = "Send this to render-farm?";
    private static final String RESULT_TITLE = "Image request";
    // The assistant uses this description only for an image it recognized as the lab's.
    private static final String LAB_IMAGE = "Color test image to send, enlarged";
    private static final String SOURCE = "Include source: Browser (Jelly)";
    private static final String INSTRUCTION = "Name the colors from left to right.";
    private static final String DESTINATION = "T3 Code / render-farm / JesusOS Lab";

    private String phase;
    private String digest;
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phase = arguments == null ? null : arguments.getString("phase");
        digest = arguments == null ? null : arguments.getString("digest");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 70_000;
            setUp();
            stage = phase;
            if ("visual_setup".equals(phase) || "visual_access".equals(phase)) {
                tap("visual_open", "Image lab");
                reveal("visual_opt_in");
                if ("visual_setup".equals(phase))
                    tap("visual_enable", "Enable gesture screenshots");
                await(6000, () -> has("visual_enable", "Disable gesture screenshots"));
                if ("visual_access".equals(phase)) allowContext();
                ui.performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                await(6000, () -> node("visual_enable") == null && node("visual_open") != null);
                settle();
                require(
                        ui.performGlobalAction(
                                android.accessibilityservice.AccessibilityService
                                        .GLOBAL_ACTION_BACK));
            } else if ("visual_cancel".equals(phase)) cancel();
            else if ("visual_send".equals(phase)) send();
            else done();
            result.putString("passed", phase);
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents or exception messages.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (getClass().getName().equals(frame.getClassName())
                        && !"require".equals(frame.getMethodName())
                        && !"await".equals(frame.getMethodName())
                        && !"reveal".equals(frame.getMethodName())
                        && !"tap".equals(frame.getMethodName())) {
                    line = Math.max(0, frame.getLineNumber());
                    break;
                }
            }
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line);
        }
        finish(code, result);
    }

    // Only the unconfigured owner of this test image can reach this phase. Never click a
    // generic "Allow" button. Match the Android controller, question, target and button ID.
    private void allowContext() {
        require(
                getTargetContext()
                        .getSystemService(android.app.role.RoleManager.class)
                        .isRoleAvailable(android.app.role.RoleManager.ROLE_ASSISTANT));
        tap("visual_access", "Review Android screen access");
        await(8000, () -> systemAllow() != null);
        settle();
        AccessibilityNodeInfo button = systemAllow();
        guard();
        require(button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        await(
                8000,
                () ->
                        has(
                                "visual_notice",
                                "Screen access allowed. Return to Browser and invoke the assistant."));
        settle();
    }

    private AccessibilityNodeInfo systemAllow() {
        final String owner = "com.android.permissioncontroller";
        if (!owner.equals(activePackage())) return null;
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        if (root == null || !owner.contentEquals(string(root.getPackageName()))) return null;
        List<AccessibilityNodeInfo> titles =
                root.findAccessibilityNodeInfosByViewId(owner + ":id/title");
        List<AccessibilityNodeInfo> buttons =
                root.findAccessibilityNodeInfosByViewId(owner + ":id/allow_button");
        if (titles.size() != 1
                || buttons.size() != 1
                || !"Allow JesusOS Assistant to use screen and app data?"
                        .equals(text(titles.get(0)))) return null;
        AccessibilityNodeInfo button = buttons.get(0);
        return owner.contentEquals(string(button.getPackageName()))
                        && button.isClickable()
                        && button.isEnabled()
                        && "Allow".equalsIgnoreCase(text(button))
                        && onScreen(button)
                ? button
                : null;
    }

    /** Reviews the capture and cancels, which must return to the same preview. */
    private void cancel() {
        awaitPreview();
        review();
        tap("visual_cancel", "Cancel");
        // An approval would show the result screen, and an interrupted review would show a notice.
        awaitPreview();
    }

    /** Approves the same preview. The request stays queued until the host collects it. */
    private void send() {
        awaitPreview();
        review();
        tap("visual_confirm", "Confirm");
        await(6_000, () -> resultShows("Queued"));
        reveal("visual_status");
        require(resultShows("Queued"));
        require(node("visual_reply") == null && node("visual_link") == null);
    }

    /** Checks the reply and thread link on screen against the host's digest of both. */
    private void done() throws Exception {
        await(15_000, () -> resultShows("Completed"));
        settle();
        reveal("visual_status");
        reveal("visual_reply");
        String reply = text(node("visual_reply"));
        reveal("visual_link");
        String link = text(node("visual_link"));
        require(!reply.isEmpty() && !link.isEmpty());
        byte[] hash =
                MessageDigest.getInstance("SHA-256")
                        .digest((reply + "\n" + link).getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte value : hash) hex.append(String.format("%02x", value & 0xff));
        require(digest.contentEquals(hex));
        require(resultShows("Completed"));
    }

    private void awaitPreview() {
        await(10_000, () -> APP.equals(activePackage()) && has("visual_title", PREVIEW_TITLE));
        await(8_000, () -> node("visual_review") != null || node("visual_notice") != null);
        require(node("visual_notice") == null);
        require(node("visual_image") != null);
        require(has("visual_source", SOURCE));
        require(has("visual_instruction", INSTRUCTION));
        require(node("visual_source").isChecked());
        await(5_000, this::previewShows);
        settle();
        reveal("visual_image");
        checkImage();
        reveal("visual_source");
        reveal("visual_instruction");
        require(previewShows());
    }

    /** Opens the review and requires it to show exactly this request, ready to approve. */
    private void review() {
        tap("visual_review", "Review");
        await(6_000, this::reviewShows);
        settle();
        reveal("visual_image");
        checkImage();
        reveal("visual_source");
        reveal("visual_instruction");
        reveal("visual_destination");
        reveal("visual_disclosure_access");
        require(text(node("visual_disclosure_access")).contains("full access"));
        reveal("visual_disclosure_file");
        require(text(node("visual_disclosure_file")).contains("private temporary file"));
        reveal("visual_disclosure_history");
        require(text(node("visual_disclosure_history")).contains("may keep the image"));
        await(6_000, () -> tappable("visual_confirm", "Confirm") != null);
        require(reviewShows());
    }

    private boolean previewShows() {
        return requestShows(PREVIEW_TITLE)
                && node("visual_review") != null
                && node("visual_confirm") == null
                && node("visual_cancel") == null
                && node("visual_destination") == null;
    }

    private boolean reviewShows() {
        return requestShows(REVIEW_TITLE)
                && node("visual_review") == null
                && node("visual_confirm") != null
                && node("visual_cancel") != null
                && has("visual_destination", DESTINATION);
    }

    /** Matches an unsent lab capture from Jelly, with its source included and no notice. */
    private boolean requestShows(String title) {
        if (!APP.equals(activePackage()) || !has("visual_title", title)) return false;
        AccessibilityNodeInfo source = node("visual_source");
        return has("visual_source", SOURCE)
                && source != null
                && source.isCheckable()
                && source.isChecked()
                && has("visual_instruction", INSTRUCTION)
                && node("visual_image") != null
                && node("visual_notice") == null
                && node("visual_status") == null;
    }

    private boolean resultShows(String status) {
        return APP.equals(activePackage())
                && has("visual_title", RESULT_TITLE)
                && has("visual_status", status)
                && node("visual_notice") == null
                && node("visual_confirm") == null
                && node("visual_review") == null;
    }

    private void checkImage() {
        AccessibilityNodeInfo image = node("visual_image");
        require(image != null && image.isVisibleToUser());
        require("android.widget.ImageView".contentEquals(string(image.getClassName())));
        require(LAB_IMAGE.contentEquals(string(image.getContentDescription())));
        Rect bounds = new Rect();
        image.getBoundsInScreen(bounds);
        require(!bounds.isEmpty());
    }

    private void setUp() throws Exception {
        require(phase != null && PHASES.contains(phase));
        require(
                "visual_done".equals(phase)
                        ? digest != null && digest.matches("[0-9a-f]{64}")
                        : digest == null);
        Context self = getTargetContext();
        require(SELF.equals(self.getPackageName()));
        require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(Build.VERSION.SDK_INT == 37 && "userdebug".equals(Build.TYPE));
        require("lineage_sdk_phone_x86_64".equals(Build.PRODUCT));
        require(
                "JesusOS Android SDK built for x86_64".equals(Build.MODEL)
                        || "LineageOS Android SDK built for x86_64".equals(Build.MODEL));
        require("emu64x".equals(Build.DEVICE) && "x86_64".equals(Build.SUPPORTED_ABIS[0]));
        PackageInfo info =
                self.getPackageManager().getPackageInfo(SELF, PackageManager.GET_PERMISSIONS);
        require(info.requestedPermissions == null || info.requestedPermissions.length == 0);
        users = self.getSystemService(UserManager.class);
        lock = self.getSystemService(KeyguardManager.class);
        guard();
        LocaleList locales = self.getResources().getConfiguration().getLocales();
        require("en".equals(locales.get(0).getLanguage()));
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo service = ui.getServiceInfo();
        service.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(service);
    }

    private void guard() {
        require(SystemClock.elapsedRealtime() < deadline);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        require(!lock.isKeyguardLocked() && !lock.isDeviceLocked());
        require(!lock.isKeyguardSecure() && !lock.isDeviceSecure());
    }

    /** Clicks one button, identified by both its ID and label, scrolling to it if needed. */
    private void tap(String id, String label) {
        // The assistant ignores its buttons until the window has input focus.
        await(6_000, () -> tappable(id, label) != null);
        settle();
        AccessibilityNodeInfo button = tappable(id, label);
        guard();
        require(button != null && APP.equals(activePackage()));
        require(button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private AccessibilityNodeInfo tappable(String id, String label) {
        AccessibilityNodeInfo button = node(id);
        if (!onScreen(button) || !button.isEnabled() || !button.isClickable()) return null;
        if (!label.equals(text(button))) return null;
        AccessibilityWindowInfo window = button.getWindow();
        return window != null && window.isFocused() ? button : null;
    }

    private void reveal(String id) {
        await(6_000, () -> onScreen(node(id)));
    }

    /** Asks for a hidden node to be scrolled into view. The caller looks again. */
    private static boolean onScreen(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isVisibleToUser()) return true;
        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        return false;
    }

    /** Matches the whole text, even if the node is scrolled out of view. */
    private boolean has(String id, String expected) {
        return expected.equals(text(node(id)));
    }

    /**
     * Returns the assistant's one node with this ID, even if it is scrolled out of view, or null.
     * Views that are gone have no node.
     */
    private AccessibilityNodeInfo node(String id) {
        ui.clearCache();
        List<AccessibilityNodeInfo> queue = new ArrayList<>();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && APP.contentEquals(string(root.getPackageName()))) queue.add(root);
        }
        AccessibilityNodeInfo found = null;
        for (int i = 0; i < queue.size(); i++) {
            require(i < 500);
            AccessibilityNodeInfo node = queue.get(i);
            if ((APP + ":id/" + id).equals(node.getViewIdResourceName())) {
                require(found == null && APP.contentEquals(string(node.getPackageName())));
                found = node;
            }
            for (int child = 0; child < node.getChildCount(); child++) {
                AccessibilityNodeInfo next = node.getChild(child);
                if (next != null) queue.add(next);
            }
        }
        return found;
    }

    private String activePackage() {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        return root == null ? null : string(root.getPackageName()).toString();
    }

    private static String text(AccessibilityNodeInfo node) {
        return node == null ? "" : string(node.getText()).toString();
    }

    private static CharSequence string(CharSequence value) {
        return value == null ? "" : value;
    }

    private void await(long timeoutMs, BooleanSupplier ready) {
        long until = SystemClock.elapsedRealtime() + timeoutMs;
        while (true) {
            guard();
            if (ready.getAsBoolean()) return;
            require(SystemClock.elapsedRealtime() < until);
            SystemClock.sleep(100);
        }
    }

    private void settle() {
        try {
            ui.waitForIdle(300, 3_000);
        } catch (TimeoutException busy) {
            // Unrelated windows may keep changing. Every caller checks the state it needs.
        }
    }

    private static void require(boolean pass) {
        if (!pass) throw new AssertionError();
    }
}
