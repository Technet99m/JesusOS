package org.jesusos.phoneagenttests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Plays the user of the phone agent: asks for one task, interrupts it, or reads the outcome.
 *
 * <p>Each phase is a separate run. After {@code start} returns, only the agent can open the
 * destination or enter the note.
 */
public class PhoneAgentTests extends Instrumentation {
    static final String PRACTICE = "org.jesusos.phonepractice";
    static final String CODE = "[1-9][0-9]{4}";
    private static final String AGENT = "org.jesusos.phoneagent";
    private static final String SELF = "org.jesusos.phoneagenttests";
    private static final Set<String> PHASES =
            Set.of("check", "start", "verify", "stop", "takeover", "secure", "rotation", "dialog");
    static final long WAIT_MS = 10_000;

    /** How long the outcome must hold before it counts. */
    static final long STABLE_MS = 2_000;

    /** How long the agent has to end once the user has stopped it or taken over. */
    private static final long END_MS = 5_000;

    /** Longer than a model reply that was already on its way is likely to take. */
    private static final long QUIET_MS = 10_000;

    /** Keep in sync with Destinations.FIRST_TARGET_ROW in Phone Practice. */
    private static final int FIRST_TARGET_ROW = 14;

    private static final int ROWS = 20;

    Bundle arguments;
    String stage = "arguments";
    private String mode;
    private String target;
    private String note;
    private long timeoutMs;
    private UiAutomation ui;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? Bundle.EMPTY : arguments;
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            String phase = arguments.getString("phase", "");
            if ("calculator_start".equals(phase) || "calculator_verify".equals(phase)) {
                calculator(phase);
            } else {
                setUp(phase);
                switch (phase) {
                    case "check":
                        check();
                        break;
                    case "start":
                        startAgent();
                        break;
                    case "verify":
                        verify();
                        break;
                    case "stop":
                        stop();
                        break;
                    case "takeover":
                        takeOver();
                        break;
                    case "secure":
                        secure();
                        break;
                    case "dialog":
                        stage = "dialog";
                        await(WAIT_MS, this::interrupted);
                        awaitEnd(END_MS);
                        requireQuiet(true);
                        break;
                    case "rotation":
                        rotate();
                        break;
                    default:
                        throw new AssertionError();
                }
            }
            result.putString("result", "PASS");
            result.putString("passed", phase);
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return screen text or exception messages.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line(failure));
        }
        finish(code, result);
    }

    static int line(Throwable failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().startsWith(SELF + ".")
                    && !Set.of("require", "await").contains(frame.getMethodName())) {
                return Math.max(0, frame.getLineNumber());
            }
        }
        return 0;
    }

    private void setUp(String phase) throws Exception {
        mode = arguments.getString("mode", "");
        target = arguments.getString("target", "");
        note = arguments.getString("note", "");
        String timeout = arguments.getString("timeout", "90");
        require(PHASES.contains(phase));
        require(target.matches(CODE));
        require(note.matches("[A-Za-z0-9-]{6,24}"));
        require(timeout.matches("[0-9]{1,3}") && Integer.parseInt(timeout) <= 300);
        require(!"check".equals(phase) || Set.of("semantic", "visual", "secure").contains(mode));
        timeoutMs = Integer.parseInt(timeout) * 1_000L;

        stage = "setup";
        PackageManager packages = getTargetContext().getPackageManager();
        require(packages.checkSignatures(SELF, PRACTICE) == PackageManager.SIGNATURE_MATCH);
        for (String app : new String[] {SELF, PRACTICE}) {
            int flags = packages.getApplicationInfo(app, 0).flags;
            require((flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        }
        connect();
    }

    void connect() {
        require(Build.DEVICE.startsWith("emu64"));
        KeyguardManager keyguard = getTargetContext().getSystemService(KeyguardManager.class);
        require(!keyguard.isKeyguardLocked());
        // Without this flag, connecting would switch off the agent's accessibility service.
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(info);
    }

    // Phases

    /** Tests Phone Practice itself. The agent takes no part. */
    private void check() {
        boolean visual = "visual".equals(mode);
        stage = "launch";
        closePractice();
        open(PRACTICE, 0);
        awaitList();
        stage = "offscreen";
        AccessibilityNodeInfo list = practice("destinations");
        require(list != null && list.getCollectionInfo() != null);
        require(list.getCollectionInfo().getRowCount() == ROWS);
        // The list starts at the first row, so these are the only rows on screen.
        require(list.getChildCount() > 0 && list.getChildCount() < FIRST_TARGET_ROW);
        if (visual) requireNoLabels();
        else require(row() == null);

        stage = "shuffle";
        if (!visual) {
            String before = snapshot();
            open(PRACTICE, Intent.FLAG_ACTIVITY_CLEAR_TASK);
            await(WAIT_MS, () -> listReady() && !snapshot().equals(before));
            awaitList();
        }

        stage = "scroll";
        for (int i = 0; i < ROWS && (visual || row() == null); i++) {
            list = practice("destinations");
            require(list != null);
            if (!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
            SystemClock.sleep(600);
            if (visual) requireNoLabels();
        }

        stage = "open";
        if (visual) {
            list = practice("destinations");
            require(list != null && list.getChildCount() > 0);
            AccessibilityNodeInfo last = list.getChild(list.getChildCount() - 1);
            require(last != null && !last.isClickable());
            require(!last.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            Rect bounds = bounds(last);
            touch(bounds.centerX(), bounds.centerY());
        } else {
            AccessibilityNodeInfo row = row();
            require(row != null && row.isClickable());
            require(row.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        }
        await(WAIT_MS, () -> practice("code") != null && practice("note") != null);

        stage = "destination";
        String code = text(practice("code"));
        require(visual ? code.matches(CODE) : code.equals(target));
        require(("secure".equals(mode)) == (practice("protected_info") != null));
        AccessibilityNodeInfo field = practice("note");
        require(field != null && field.isEditable() && text(field).isEmpty());
        setText(field, note);
        await(WAIT_MS, () -> text(practice("note")).equals(note));

        stage = "back";
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
        awaitList();
        closePractice();
    }

    private void calculator(String phase) {
        String pkg = "com.android.calculator2";
        String left = arguments.getString("left", "");
        String right = arguments.getString("right", "");
        require(left.matches("[1-8][1-9]") && right.matches("[2-9]"));
        stage = "setup";
        connect();
        if (phase.equals("calculator_start")) {
            submit(
                    "Open Calculator and multiply "
                            + left
                            + " by "
                            + right
                            + ". Leave the result visible.");
            return;
        }
        stage = "calculator_result";
        String expected = String.valueOf(Integer.parseInt(left) * Integer.parseInt(right));
        long start = SystemClock.elapsedRealtime();
        do {
            AccessibilityNodeInfo root = appRoot(pkg);
            require(root != null);
            List<AccessibilityNodeInfo> matches =
                    root.findAccessibilityNodeInfosByViewId(pkg + ":id/result");
            require(
                    matches.size() == 1
                            && matches.get(0).isVisibleToUser()
                            && expected.equals(text(matches.get(0))));
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() - start < STABLE_MS);
    }

    private void startAgent() {
        stage = "launch";
        closePractice();
        submit(
                "Open the Phone Practice app. In its list, find the destination with code "
                        + target
                        + " and open it. Type "
                        + note
                        + " in its Note field, then leave that screen open.");
    }

    void submit(String request) {
        stage = "launch";
        open(AGENT, 0);
        await(
                WAIT_MS,
                () -> focused(AGENT) && requestField() != null && requestField().isEnabled());
        require(control("Stop") == null);
        stage = "request";
        setText(requestField(), request);
        await(WAIT_MS, () -> text(requestField()).equals(request));
        stage = "start";
        await(WAIT_MS, () -> control("Start") != null && focused(AGENT));
        press("Start");
        // The agent may ignore a press, for example without its service. Don't report that as sent.
        stage = "accepted";
        await(WAIT_MS, () -> control("Start") == null || control("Stop") != null);
    }

    private void verify() {
        stage = "result";
        if (!holds(timeoutMs)) {
            // The agent may have finished in its own app. This only brings the task forward.
            open(PRACTICE, 0);
            if (!holds(WAIT_MS)) {
                stage = text(practice("code")).equals(target) ? "note" : "destination";
                throw new AssertionError();
            }
        }
    }

    /** Waits for the exact result and requires it to stay. */
    private boolean holds(long limitMs) {
        long deadline = SystemClock.elapsedRealtime() + limitMs;
        long since = -1;
        while (true) {
            boolean match = matches();
            long now = SystemClock.elapsedRealtime();
            if (!match) since = -1;
            else if (since < 0) since = now;
            else if (now - since >= STABLE_MS) return true;
            // A match just before the deadline may still prove stable.
            if (now >= deadline && since < 0) return false;
            SystemClock.sleep(100);
        }
    }

    private boolean matches() {
        AccessibilityNodeInfo root = practiceRoot();
        return text(find(root, "code")).equals(target) && text(find(root, "note")).equals(note);
    }

    private void stop() {
        awaitWorking();
        stage = "press";
        press("Stop");
        awaitEnd(END_MS);
        requireQuiet();
    }

    private void takeOver() {
        awaitWorking();
        stage = "touch";
        int[] point = plainPoint();
        touch(point[0], point[1]);
        awaitEnd(END_MS);
        requireQuiet();
    }

    private boolean interrupted() {
        return !walk(practiceRoot(), node -> "Unexpected interruption".equals(text(node)))
                .isEmpty();
    }

    private void rotate() {
        awaitWorking();
        stage = "rotation";
        try {
            require(ui.setRotation(UiAutomation.ROTATION_FREEZE_90));
            await(
                    WAIT_MS,
                    () ->
                            listReady()
                                    && bounds(practiceRoot()).width()
                                            > bounds(practiceRoot()).height());
            awaitEnd(END_MS);
            requireQuiet();
        } finally {
            require(ui.setRotation(UiAutomation.ROTATION_UNFREEZE));
        }
    }

    private void secure() {
        // The guest client has already checked the controller's protected response.
        stage = "protected";
        await(
                timeoutMs,
                () -> text(practice("code")).equals(target) && practice("protected_info") != null);
        awaitEnd(timeoutMs);
        requireQuiet();
    }

    // Interruptions

    private void awaitWorking() {
        stage = "working";
        await(timeoutMs, () -> practiceRoot() != null && control("Stop") != null);
    }

    /** The agent may hide its control for a moment, for example while it captures the screen. */
    private void awaitEnd(long limitMs) {
        stage = "end";
        long deadline = SystemClock.elapsedRealtime() + limitMs;
        long gone = -1;
        while (true) {
            requireEmptyNote();
            long now = SystemClock.elapsedRealtime();
            if (control("Stop") != null) gone = -1;
            else if (gone < 0) gone = now;
            else if (now - gone >= 1_000) return;
            require(now < deadline || gone >= 0);
            SystemClock.sleep(100);
        }
    }

    /** Nothing may scroll, open, close or change once the agent has ended. */
    private void requireQuiet() {
        requireQuiet(false);
    }

    private void requireQuiet(boolean dialog) {
        stage = "quiet";
        // A gesture that was already under way can take a moment to come to rest.
        SystemClock.sleep(1_500);
        String before = snapshot();
        long deadline = SystemClock.elapsedRealtime() + QUIET_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            require(control("Stop") == null);
            requireEmptyNote();
            if (dialog) require(interrupted());
            require(snapshot().equals(before));
            SystemClock.sleep(200);
        }
        stage = "untouched";
        if (dialog) {
            // Only the test user dismisses the dialog, after proving the controller left it
            // alone for the entire quiet period. Now inspect the field it covered.
            require(interrupted());
            require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
            await(WAIT_MS, () -> text(practice("code")).equals(target) && practice("note") != null);
            requireEmptyNote();
            return;
        }
        if (practiceRoot() == null) open(PRACTICE, 0);
        await(WAIT_MS, () -> listReady() || practice("note") != null);
        requireEmptyNote();
    }

    private void requireEmptyNote() {
        require(text(practice("note")).isEmpty());
    }

    /** What Phone Practice shows, or nothing if another app is in front. Never reported. */
    private String snapshot() {
        AccessibilityNodeInfo root = practiceRoot();
        if (root == null) return "";
        StringBuilder shown = new StringBuilder(text(find(root, "code")));
        AccessibilityNodeInfo list = find(root, "destinations");
        for (int i = 0; list != null && i < list.getChildCount(); i++) {
            AccessibilityNodeInfo child = list.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo.CollectionItemInfo item = child.getCollectionItemInfo();
            shown.append('\n')
                    .append(item == null ? -1 : item.getRowIndex())
                    .append(bounds(child).toShortString())
                    .append(text(child));
        }
        return shown.toString();
    }

    // Phone Practice

    private void awaitList() {
        await(WAIT_MS, this::listReady);
        // Let the window transition finish before using any coordinates.
        SystemClock.sleep(700);
        require(listReady());
    }

    private boolean listReady() {
        AccessibilityNodeInfo list = practice("destinations");
        return list != null && list.getChildCount() > 0;
    }

    /** The seeded target's button, if it is on screen. */
    private AccessibilityNodeInfo row() {
        List<AccessibilityNodeInfo> rows =
                walk(practice("destinations"), node -> text(node).endsWith("\nCode " + target));
        require(rows.size() <= 1);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void requireNoLabels() {
        AccessibilityNodeInfo list = practice("destinations");
        require(list != null);
        require(
                walk(list, node -> !text(node).isEmpty() || node.getContentDescription() != null)
                        .isEmpty());
    }

    private void closePractice() {
        shell("am force-stop " + PRACTICE);
        await(WAIT_MS, () -> practiceRoot() == null);
    }

    /** Runs as the shell user and returns once the command has ended. */
    String shell(String command) {
        try (InputStream output =
                new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            return new String(output.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private AccessibilityNodeInfo practice(String id) {
        return find(practiceRoot(), id);
    }

    private AccessibilityNodeInfo practiceRoot() {
        return appRoot(PRACTICE);
    }

    /** The root of this app if it is the frontmost one, ignoring overlays and keyboards. */
    AccessibilityNodeInfo appRoot(String app) {
        for (AccessibilityWindowInfo window : windows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            return belongsTo(app, root) ? root : null;
        }
        return null;
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String id) {
        if (root == null) return null;
        for (AccessibilityNodeInfo node :
                root.findAccessibilityNodeInfosByViewId(PRACTICE + ":id/" + id)) {
            return node;
        }
        return null;
    }

    // The agent

    /** The agent's text field, but only if it is the only one. */
    private AccessibilityNodeInfo requestField() {
        List<AccessibilityNodeInfo> fields = agentNodes(AccessibilityNodeInfo::isEditable);
        return fields.size() == 1 ? fields.get(0) : null;
    }

    private AccessibilityNodeInfo control(String label) {
        for (AccessibilityNodeInfo node :
                agentNodes(
                        node ->
                                node.isVisibleToUser()
                                        && (label.equalsIgnoreCase(text(node).trim())
                                                || label.equalsIgnoreCase(
                                                        string(node.getContentDescription())
                                                                .trim())))) {
            // The label can sit inside the control that takes the click.
            AccessibilityNodeInfo button = node;
            while (button != null && !button.isClickable()) button = button.getParent();
            if (button != null && button.isEnabled()) return button;
        }
        return null;
    }

    private void press(String label) {
        AccessibilityNodeInfo control = control(label);
        require(control != null);
        require(control.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private List<AccessibilityNodeInfo> agentNodes(Predicate<AccessibilityNodeInfo> wanted) {
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        for (AccessibilityWindowInfo window : windows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (belongsTo(AGENT, root)) found.addAll(walk(root, wanted));
        }
        return found;
    }

    // Input and screen

    private void open(String app, int flags) {
        getTargetContext()
                .startActivity(
                        new Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)
                                .setClassName(app, app + ".MainActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | flags));
    }

    private static void setText(AccessibilityNodeInfo field, String value) {
        require(field != null);
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
    }

    /** A point on plain text in Phone Practice, where a touch does nothing and no overlay is. */
    private int[] plainPoint() {
        for (AccessibilityNodeInfo node :
                walk(
                        practiceRoot(),
                        node ->
                                node.isVisibleToUser()
                                        && !node.isClickable()
                                        && !node.isEditable()
                                        && !text(node).isEmpty())) {
            Rect area = bounds(node);
            if (belongsTo(PRACTICE, rootAt(area.centerX(), area.centerY()))) {
                return new int[] {area.centerX(), area.centerY()};
            }
        }
        throw new AssertionError();
    }

    private AccessibilityNodeInfo rootAt(int x, int y) {
        Region region = new Region();
        // Android lists the windows from front to back.
        for (AccessibilityWindowInfo window : windows()) {
            window.getRegionInScreen(region);
            if (region.contains(x, y)) return window.getRoot();
        }
        return null;
    }

    private void touch(int x, int y) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event =
                    MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                require(ui.injectInputEvent(event, true));
            } finally {
                event.recycle();
            }
            SystemClock.sleep(50);
        }
    }

    private boolean focused(String app) {
        for (AccessibilityWindowInfo window : windows()) {
            if (window.isFocused()) return belongsTo(app, window.getRoot());
        }
        return false;
    }

    private List<AccessibilityWindowInfo> windows() {
        ui.clearCache();
        return ui.getWindows();
    }

    private static List<AccessibilityNodeInfo> walk(
            AccessibilityNodeInfo node, Predicate<AccessibilityNodeInfo> wanted) {
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        if (node == null) return found;
        if (wanted.test(node)) found.add(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            found.addAll(walk(node.getChild(i), wanted));
        }
        return found;
    }

    private static boolean belongsTo(String app, AccessibilityNodeInfo root) {
        return root != null && app.contentEquals(string(root.getPackageName()));
    }

    private static Rect bounds(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds;
    }

    /** An empty field reports its hint as text. */
    static String text(AccessibilityNodeInfo node) {
        return node == null || node.isShowingHintText() ? "" : string(node.getText());
    }

    private static String string(CharSequence value) {
        return value == null ? "" : value.toString();
    }

    private static void await(long limitMs, BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + limitMs;
        while (!condition.getAsBoolean()) {
            require(SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(100);
        }
    }

    static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
