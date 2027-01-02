package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.app.role.RoleManager;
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
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Drives the assistant's question screen over {@link ParcelActivity}. The host opens the assistant
 * before each of the first two phases. It then opens the parcel card and presses the assist key
 * once for all the others. After each approval, the host collects the request and delivers the
 * reply before {@code ask_done}. The host must connect to the assistant's provider first. Without
 * that, the question screen names the phone's own account and this sends nothing.
 *
 * <p>The fast phases need agent mode, where one tap sends without a review. {@code ask_off} and
 * {@code ask_enable} each press one button on the assistant's agent setup screen, which the host
 * opens first. They never touch Android's own dialogs, and the host checks the resulting state.
 *
 * <p>Only {@code ask_done} receives the card's digits. This reads the accessibility tree and never
 * pixels.
 */
public final class AskTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final Set<String> PHASES =
            Set.of(
                    "ask_setup",
                    "ask_access",
                    "ask_cancel",
                    "ask_send",
                    "ask_done",
                    "ask_followup",
                    "ask_fast",
                    "ask_fast_followup",
                    "ask_grant",
                    "ask_off",
                    "ask_enable");
    private static final Set<String> QUESTION_PHASES =
            Set.of("ask_cancel", "ask_send", "ask_followup", "ask_fast", "ask_fast_followup");
    private static final Set<String> CONFIRM_PHASES = Set.of("ask_send", "ask_followup");
    private static final Set<String> FAST_PHASES = Set.of("ask_fast", "ask_fast_followup");

    /** The only assistant controls this may press. */
    private static final Set<String> BUTTONS =
            Set.of(
                    "visual_open",
                    "ask_enable",
                    "ask_access",
                    "ask_review",
                    "ask_cancel",
                    "ask_confirm",
                    "ask_followup",
                    "agents_access",
                    "agent_off",
                    "agent_enable");

    // Keep these the same as JesusAssistant's strings. Everything else is matched by ID.
    private static final String ENABLE = "Enable gesture screenshots";
    private static final String DISABLE = "Disable gesture screenshots";
    private static final String ACCESS = "Review Android screen access";
    private static final String GRANTED =
            "Screen access allowed. Open an app and use the assistant gesture.";
    private static final String SEND = "Send";
    // Never approve a request to anywhere else.
    private static final String DESTINATION = "render-farm \u00b7 Claude model only";
    private static final String SOURCE = "Parcel Inbox (" + SELF + ")";

    private String phase;
    private String question;
    private String expectedCode;
    private String digest;
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) {
            phase = arguments.getString("phase");
            question = arguments.getString("question");
            expectedCode = arguments.getString("code");
            digest = arguments.getString("digest");
        }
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
            if ("ask_setup".equals(phase)) setup(false);
            else if ("ask_access".equals(phase)) setup(true);
            else if ("ask_cancel".equals(phase)) cancel();
            else if ("ask_send".equals(phase) || "ask_fast".equals(phase)) send();
            else if ("ask_followup".equals(phase) || "ask_fast_followup".equals(phase)) followUp();
            else if ("ask_grant".equals(phase)) grant();
            else if ("ask_off".equals(phase)) agentSetup("agent_off");
            else if ("ask_enable".equals(phase)) agentSetup("agent_enable");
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

    /** Turns on gesture screenshots, or grants Android screen access, then leaves the assistant. */
    private void setup(boolean access) {
        tap("visual_open", null);
        if (!access) tap("ask_enable", ENABLE);
        await(6_000, () -> has("ask_enable", DISABLE));
        if (access) allowContext();
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
        await(6_000, () -> node("ask_enable") == null && node("visual_open") != null);
        settle();
        require(APP.equals(activePackage()));
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
    }

    // Never click a generic "Allow" button. Match the Android controller, question, target and
    // button ID.
    private void allowContext() {
        require(
                getTargetContext()
                        .getSystemService(RoleManager.class)
                        .isRoleAvailable(RoleManager.ROLE_ASSISTANT));
        tap("ask_access", ACCESS);
        grant();
        await(8_000, () -> APP.equals(activePackage()) && has("ask_notice", GRANTED));
        settle();
    }

    private void grant() {
        await(8_000, () -> systemAllow() != null);
        settle();
        AccessibilityNodeInfo button = systemAllow();
        guard();
        require(button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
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

    /** Reviews the question and cancels, which must return to the same unsent preview. */
    private void cancel() {
        awaitPreview();
        ask();
        review("");
        tap("ask_cancel", null);
        awaitPreview();
        require(has("ask_question", question));
    }

    /** Approves the question about the screenshot. */
    private void send() {
        awaitPreview();
        ask();
        approve("");
    }

    /** Approves another question about the same image, which also sends the first answer. */
    private void followUp() {
        await(10_000, () -> APP.equals(activePackage()) && !text(node("ask_reply")).isEmpty());
        String answer = text(node("ask_reply"));
        require(!answer.isEmpty());
        tap("ask_followup", null);
        awaitPreview();
        AccessibilityNodeInfo include = node("ask_include_previous");
        require(include != null && include.isChecked());
        ask();
        approve(answer);
    }

    private void approve(String previousAnswer) {
        if (FAST_PHASES.contains(phase)) {
            sendOnce();
        } else {
            review(previousAnswer);
            confirm();
        }
    }

    /** Sends with one tap in agent mode. A review must never appear. */
    private void sendOnce() {
        reveal("ask_destination");
        reveal("ask_agent_note");
        require(previewShows());
        require(has("ask_question", question) && has("ask_destination", DESTINATION));
        tap("ask_review", SEND);
        await(
                6_000,
                () -> {
                    require(node("ask_confirm") == null);
                    return requestShows();
                });
        require(node("ask_confirm") == null);
        // The host answers only after this phase ends.
        require(node("ask_reply") == null);
    }

    /** Presses one button on the agent setup screen. Android may then show its own dialog. */
    private void agentSetup(String id) {
        // First boot opens the setup screen directly. A returning owner opens
        // the same screen from the Phone access row in Agents settings.
        if ("agent_off".equals(id)) {
            await(
                    15_000,
                    () ->
                            APP.equals(activePackage())
                                    && (node("agents_access") != null
                                            || node("agent_off") != null));
            if (node("agents_access") != null) tap("agents_access", null);
        }
        await(15_000, () -> APP.equals(activePackage()) && node(id) != null);
        tap(id, null);
    }

    /** Checks the reply on screen against the host's digest and the card's digits. */
    private void done() {
        await(15_000, this::replyMatches);
        settle();
        reveal("ask_status");
        reveal("ask_reply");
        // Offered only once the request has ended and the image is still here.
        require(node("ask_followup") != null);
        require(replyMatches());
    }

    private boolean replyMatches() {
        String reply = text(node("ask_reply"));
        return APP.equals(activePackage())
                && reply.contains(expectedCode)
                && digest.equals(sha256(reply));
    }

    private static String sha256(String value) {
        try {
            byte[] hash =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte part : hash) hex.append(String.format("%02x", part & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError();
        }
    }

    private void awaitPreview() {
        await(15_000, this::previewShows);
        settle();
        checkImage();
        reveal("ask_screenshot_note");
        reveal("ask_source");
        require(previewShows());
    }

    /** Matches an unsent screenshot of the parcel card, with its source included. */
    private boolean previewShows() {
        AccessibilityNodeInfo source = node("ask_source");
        return APP.equals(activePackage())
                && node("ask_image") != null
                && source != null
                && source.isCheckable()
                && source.isChecked()
                && ("Include source: " + SOURCE).equals(text(source))
                && node("ask_question") != null
                && node("ask_screenshot_note") != null
                && has("ask_destination", DESTINATION)
                && has("ask_review", FAST_PHASES.contains(phase) ? SEND : "Review")
                // An interrupted or expired review leaves a notice.
                && node("ask_notice") == null
                && node("ask_confirm") == null
                && node("ask_status") == null;
    }

    private void checkImage() {
        reveal("ask_image");
        AccessibilityNodeInfo image = node("ask_image");
        require(image != null);
        require("android.widget.ImageView".contentEquals(string(image.getClassName())));
        Rect bounds = new Rect();
        image.getBoundsInScreen(bounds);
        require(!bounds.isEmpty());
    }

    /** Replaces the question without opening the keyboard. */
    private void ask() {
        await(
                6_000,
                () -> {
                    AccessibilityNodeInfo field = node("ask_question");
                    return onScreen(field)
                            && field.isEditable()
                            && field.isEnabled()
                            && focused(field);
                });
        settle();
        AccessibilityNodeInfo field = node("ask_question");
        guard();
        require(field != null && field.isEditable() && APP.equals(activePackage()));
        Bundle value = new Bundle();
        value.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, question);
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
        await(6_000, () -> has("ask_question", question));
    }

    /**
     * Opens the review and requires it to show exactly this request, ready to approve. The previous
     * answer is empty for a first question.
     */
    private void review(String previousAnswer) {
        tap("ask_review", null);
        await(6_000, () -> reviewShows(previousAnswer));
        settle();
        checkImage();
        reveal("ask_asked_text");
        reveal("ask_destination");
        reveal("ask_source_text");
        if (!previousAnswer.isEmpty()) reveal("ask_previous_answer");
        reveal("ask_disclosure_model");
        reveal("ask_disclosure_history");
        await(6_000, () -> tappable("ask_confirm", null) != null);
        require(reviewShows(previousAnswer));
    }

    private boolean reviewShows(String previousAnswer) {
        return APP.equals(activePackage())
                && node("ask_image") != null
                && has("ask_asked_text", question)
                && has("ask_source_text", SOURCE)
                && has("ask_destination", DESTINATION)
                && has("ask_previous_answer", previousAnswer)
                && text(node("ask_previous_question")).isEmpty() == previousAnswer.isEmpty()
                && node("ask_confirm") != null
                && node("ask_cancel") != null
                && node("ask_notice") == null
                && node("ask_review") == null;
    }

    private void confirm() {
        tap("ask_confirm", "Send to render-farm");
        await(6_000, this::requestShows);
        // The host answers only after this phase ends.
        require(node("ask_reply") == null);
    }

    /** Matches the submitted request. A rejected one returns to the preview with a notice. */
    private boolean requestShows() {
        return APP.equals(activePackage())
                && !text(node("ask_status")).isEmpty()
                && has("ask_asked_text", question)
                && node("ask_confirm") == null
                && node("ask_review") == null
                && node("ask_notice") == null;
    }

    private void setUp() throws Exception {
        require(phase != null && PHASES.contains(phase));
        // The question must never give away the digits.
        require(
                QUESTION_PHASES.contains(phase)
                        ? question != null
                                && question.matches("[ -~]{1,300}")
                                && question.equals(question.trim())
                                && !question.matches(".*[0-9]{5}.*")
                        : question == null);
        require(
                "ask_done".equals(phase)
                        ? expectedCode != null
                                && expectedCode.matches("[0-9]{5}")
                                && digest != null
                                && digest.matches("[0-9a-f]{64}")
                        : expectedCode == null && digest == null);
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

    /** Clicks one allowed button by ID, scrolling to it if needed. A null label matches any. */
    private void tap(String id, String label) {
        require(BUTTONS.contains(id));
        require(!"ask_confirm".equals(id) || CONFIRM_PHASES.contains(phase));
        // After an approval, this ID withdraws the request instead.
        require(!"ask_cancel".equals(id) || "ask_cancel".equals(phase));
        require(!"agents_access".equals(id) || "ask_off".equals(phase));
        require(!"agent_off".equals(id) || "ask_off".equals(phase));
        require(!"agent_enable".equals(id) || "ask_enable".equals(phase));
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
        if (label != null && !label.equals(text(button))) return null;
        return focused(button) ? button : null;
    }

    private static boolean focused(AccessibilityNodeInfo node) {
        AccessibilityWindowInfo window = node.getWindow();
        return window != null && window.isFocused();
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
