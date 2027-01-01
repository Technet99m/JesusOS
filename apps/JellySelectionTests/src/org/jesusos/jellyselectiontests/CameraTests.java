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
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Drives the preinstalled camera's Ask button and the assistant's question about one photo. The
 * host opens the camera on the emulator's virtual scene, and answers between phases. It must
 * connect to the assistant's provider before {@code camera_open}. Otherwise the destination is the
 * phone's own account and nothing is sent.
 *
 * <ul>
 *   <li>{@code camera_open} asks from the viewfinder and requires a photo and an empty question.
 *   <li>{@code camera_send} types the question and sends it once.
 *   <li>{@code camera_cancel} cancels that request, which must keep the photo and question.
 *   <li>{@code camera_answer} requires the host's exact answer.
 *   <li>{@code camera_refresh} asks for a new photo and requires a new screen with the last answer.
 *   <li>{@code camera_close} closes the question and requires a working viewfinder.
 * </ul>
 *
 * <p>This reads the accessibility tree and never pixels, so only the model's answer can show what
 * was in the photo. A failure reports only the line and a fixed code, never text from the screen.
 */
public final class CameraTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final String CAMERA = "org.lineageos.aperture";
    private static final Set<String> PHASES =
            Set.of(
                    "camera_open",
                    "camera_send",
                    "camera_cancel",
                    "camera_answer",
                    "camera_refresh",
                    "camera_close");
    private static final Set<String> ANSWER_PHASES = Set.of("camera_answer", "camera_refresh");

    /** The camera's only control this may press. */
    private static final String ASK = "askButton";

    // Keep this the same as JesusAssistant's string. Never send a photo to anywhere else.
    private static final String DESTINATION =
            "Test host \u00b7 Sends this photo and your question to render-farm and its model"
                    + " provider.";

    /** Failures in these helpers report their caller's line. */
    private static final Set<String> HELPERS = Set.of("require", "await", "tap", "reveal");

    private String phase;
    private String question;
    private String number;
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
            number = arguments.getString("number");
            digest = arguments.getString("digest");
        }
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 80_000;
            setUp();
            if ("camera_open".equals(phase)) open();
            else if ("camera_send".equals(phase)) send();
            else if ("camera_cancel".equals(phase)) cancel();
            else if ("camera_answer".equals(phase)) answer();
            else if ("camera_refresh".equals(phase)) refresh();
            else close();
            result.putString("passed", phase);
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents or exception messages.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (getClass().getName().equals(frame.getClassName())
                        && !HELPERS.contains(frame.getMethodName())) {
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

    private void open() {
        stage = "viewfinder";
        awaitViewfinder();
        stage = "ask_button";
        tap(CAMERA, ASK);
        stage = "photo_missing";
        await(20_000, () -> composing(false) && has("question", ""));
        checkPhoto();
        require(composing(false));
    }

    private void send() {
        stage = "question";
        // After a cancel the first question is still here. After a refresh there is an answer.
        await(6_000, () -> editable(node(APP, id("question"))));
        settle();
        boolean answered = node(APP, id("turn")) != null;
        AccessibilityNodeInfo field = node(APP, id("question"));
        guard();
        require(editable(field) && APP.equals(activePackage()));
        Bundle value = new Bundle();
        value.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, question);
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
        await(6_000, () -> has("question", question));
        require(answered == (node(APP, id("turn")) != null));
        checkPhoto();
        stage = "destination";
        require(has("destination", DESTINATION));
        stage = "send";
        tap(APP, id("send"));
        stage = "not_waiting";
        await(6_000, this::waiting);
        // A rejected request shows a notice at once.
        settle();
        require(waiting());
    }

    private void cancel() {
        stage = "cancel";
        await(6_000, this::waiting);
        tap(APP, id("cancel"));
        stage = "cancel_state";
        await(
                6_000,
                () ->
                        APP.equals(activePackage())
                                && node(APP, id("cancel")) == null
                                && node(APP, id("send")) != null
                                && !text(node(APP, id("notice"))).isEmpty());
        require(has("question", question) && node(APP, id("turn")) == null);
        checkPhoto();
    }

    private void answer() {
        stage = "answer";
        await(15_000, () -> composing(true) && answerShows());
        settle();
        reveal(id("answer"));
        require(has("question", ""));
        require(node(APP, id("refresh")) != null);
        checkPhoto();
        require(composing(true) && answerShows());
    }

    /** The camera takes one new photo and opens a new screen, which must keep the last answer. */
    private void refresh() {
        stage = "refresh";
        await(6_000, () -> composing(true) && answerShows());
        int before = node(APP, id("root")).getWindowId();
        tap(APP, id("refresh"));
        stage = "refresh_photo";
        await(
                25_000,
                () -> {
                    AccessibilityNodeInfo root = node(APP, id("root"));
                    return root != null && root.getWindowId() != before && composing(true);
                });
        checkPhoto();
        stage = "refresh_answer";
        AccessibilityNodeInfo include = node(APP, id("include"));
        require(include != null && include.isChecked());
        require(composing(true) && answerShows() && has("question", ""));
    }

    private void close() {
        stage = "close";
        tap(APP, id("close"));
        stage = "camera_return";
        await(10_000, () -> node(APP, id("root")) == null);
        awaitViewfinder();
    }

    /** The camera enables Ask only while it can take a photo. */
    private void awaitViewfinder() {
        await(25_000, () -> CAMERA.equals(activePackage()) && tappable(node(CAMERA, ASK)));
    }

    /** Matches a photo that isn't being sent and has no notice. */
    private boolean composing(boolean answered) {
        return APP.equals(activePackage())
                && node(APP, id("image")) != null
                && node(APP, id("question")) != null
                && node(APP, id("send")) != null
                && node(APP, id("cancel")) == null
                && node(APP, id("notice")) == null
                && answered == (node(APP, id("turn")) != null);
    }

    private boolean waiting() {
        return APP.equals(activePackage())
                && node(APP, id("cancel")) != null
                && node(APP, id("send")) == null
                && node(APP, id("notice")) == null
                && has("question", question);
    }

    private boolean answerShows() {
        String answer = text(node(APP, id("answer")));
        return has("asked", question) && answer.contains(number) && digest.equals(sha256(answer));
    }

    /** This only shows that an image is laid out. The pixels can't be read here. */
    private void checkPhoto() {
        require(has("captured", "Photo captured"));
        reveal(id("image"));
        AccessibilityNodeInfo image = node(APP, id("image"));
        require(image != null);
        require("android.widget.ImageView".contentEquals(string(image.getClassName())));
        Rect bounds = new Rect();
        image.getBoundsInScreen(bounds);
        require(bounds.width() >= 100 && bounds.height() >= 100);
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

    private void setUp() throws Exception {
        require(phase != null && PHASES.contains(phase));
        // The question must never give away the number.
        require(
                question != null
                        && question.matches("[ -~]{1,300}")
                        && question.equals(question.trim())
                        && !question.matches(".*[0-9].*"));
        require(
                ANSWER_PHASES.contains(phase)
                        ? number != null
                                && number.matches("[0-9]{3}")
                                && digest != null
                                && digest.matches("[0-9a-f]{64}")
                        : number == null && digest == null);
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

    /** Clicks one allowed button by ID, scrolling to it if needed. */
    private void tap(String owner, String id) {
        String allowed =
                "camera_open".equals(phase) ? ASK : id(phase.substring("camera_".length()));
        require(id.equals(allowed) && owner.equals(ASK.equals(id) ? CAMERA : APP));
        // Both apps ignore their buttons until the window has input focus.
        await(6_000, () -> onScreen(node(owner, id)) && tappable(node(owner, id)));
        settle();
        AccessibilityNodeInfo button = node(owner, id);
        guard();
        require(tappable(button) && owner.equals(activePackage()));
        require(button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private static boolean tappable(AccessibilityNodeInfo node) {
        return node != null
                && node.isVisibleToUser()
                && node.isEnabled()
                && node.isClickable()
                && focused(node);
    }

    private static boolean editable(AccessibilityNodeInfo node) {
        return onScreen(node) && node.isEnabled() && node.isEditable() && focused(node);
    }

    private static boolean focused(AccessibilityNodeInfo node) {
        AccessibilityWindowInfo window = node.getWindow();
        return window != null && window.isFocused();
    }

    private void reveal(String id) {
        await(6_000, () -> onScreen(node(APP, id)));
    }

    /** Asks for a hidden node to be scrolled into view. The caller looks again. */
    private static boolean onScreen(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isVisibleToUser()) return true;
        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        return false;
    }

    private static String id(String name) {
        return "camera_ask_" + name;
    }

    /** Matches the whole text, even if the node is scrolled out of view. */
    private boolean has(String name, String expected) {
        AccessibilityNodeInfo node = node(APP, id(name));
        return node != null && expected.equals(node.isShowingHintText() ? "" : text(node));
    }

    /** Returns this app's one node with this ID, or null. Views that are gone have no node. */
    private AccessibilityNodeInfo node(String owner, String id) {
        ui.clearCache();
        AccessibilityNodeInfo found = null;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !owner.contentEquals(string(root.getPackageName()))) continue;
            for (AccessibilityNodeInfo node : tree(root)) {
                if (!(owner + ":id/" + id).equals(node.getViewIdResourceName())) continue;
                require(found == null && owner.contentEquals(string(node.getPackageName())));
                found = node;
            }
        }
        return found;
    }

    /** The node and everything under it. */
    private static List<AccessibilityNodeInfo> tree(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        if (root != null) nodes.add(root);
        for (int i = 0; i < nodes.size(); i++) {
            require(i < 500);
            AccessibilityNodeInfo node = nodes.get(i);
            for (int child = 0; child < node.getChildCount(); child++) {
                AccessibilityNodeInfo next = node.getChild(child);
                if (next != null) nodes.add(next);
            }
        }
        return nodes;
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
