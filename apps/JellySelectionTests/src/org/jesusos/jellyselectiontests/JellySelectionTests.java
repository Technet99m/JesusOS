package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jesusos.assistant.fixture.linked.JellyHandoff;

/**
 * Selects two comments on a page the host opened in Jelly and offers each to the assistant from the
 * selection menu, discarding both previews. It then selects the first comment again, creates one
 * draft and saves an instruction offline. After a reboot, a second phase checks that saved draft.
 *
 * <p>The live phases replace those two. They approve one synthetic request and one follow-up. The
 * host delivers each request and its reply between phases.
 */
public final class JellySelectionTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String JELLY = "org.lineageos.jelly";
    private static final String APP = "org.jesusos.assistant";
    private static final String LABEL = "Use in T3 Code";
    private static final String FIRST = "Riverstone";
    private static final String SECOND = "Amberleaf";
    private static final String QUOTED = "Shared text:\n> ";
    // A fresh profile starts with one blank thread. Shared text always opens another.
    private static final String BLANK_THREAD = "Thread 1";
    private static final String DRAFT_THREAD = "Thread 2";
    private static final List<String> THREAD_MENU =
            List.of(BLANK_THREAD, DRAFT_THREAD, "Delete this thread");
    private static final String DRAFTING =
            "Drafts stay in this profile. No model is connected. Use /time to check the device"
                    + " clock.";
    private static final String OFFLINE =
            "Saved on this phone. No model is connected. This request hasn\u2019t run.";
    private static final String WEB_VIEW = "android.webkit.WebView";
    // SystemUI renders the menu inside Jelly's popup window when the system toolbar is enabled.
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String OPEN_OVERFLOW = "More options";
    private static final String CLOSE_OVERFLOW = "Close overflow";
    private static final Set<String> LIVE = Set.of("live_start", "live_next", "live_done");
    private static final String LIVE_INSTRUCTION = "follow up on this comment";
    private static final String LIVE_QUESTION = "What was the selected word?";
    private static final String LIVE_DESTINATION = "To: T3 Code / render-farm / JesusOS Lab\n";
    private static final Pattern LIVE_THREAD =
            Pattern.compile("Thread: ([\\x21-\\x7e]{1,256})\nt3-thread://v2/[0-9a-f-]{36}/\\1");
    private static final int TAP_MS = 50;
    private static final int LONG_PRESS_MS = 900;

    private final List<String> passed = new ArrayList<>();
    private String stage = "setup";
    private String marker;
    private String phase;
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private long deadline;
    private int pageWindow;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        marker = arguments == null ? null : arguments.getString("marker");
        phase = arguments == null ? null : arguments.getString("phase");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 70_000;
            setUp();
            if ("select".equals(phase)) select();
            else if ("reopen".equals(phase)) reopen();
            else live();
            result.putString("passed", String.join(",", passed));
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
            // The live phases report only their own name. The line locates the failed step.
            boolean live = phase != null && LIVE.contains(phase) && !"setup".equals(stage);
            result.putString("failed", live ? phase : stage);
            result.putInt("line", line);
        }
        finish(code, result);
    }

    private void select() {
        stage = "page";
        awaitPage();
        require(popups().isEmpty());
        passed.add(stage);
        offer("first", FIRST);
        discard("first");
        offer("second", SECOND);
        discard("second");
        stage = "returned";
        settle();
        awaitPage();
        require(windows(APP).isEmpty());
        passed.add(stage);
        offer("draft", FIRST);
        createDraft();
        saveInstruction();
    }

    /** Opens the panel after a reboot. It reads the saved draft and never submits anything. */
    private void reopen() {
        stage = "restored";
        require(windows(APP).isEmpty());
        launchPanel();
        awaitSaved();
        passed.add(stage);

        stage = "isolated";
        selectThread(DRAFT_THREAD, BLANK_THREAD);
        awaitPanel(BLANK_THREAD, null, "", DRAFTING, "Save offline");
        selectThread(BLANK_THREAD, DRAFT_THREAD);
        awaitSaved();
        passed.add(stage);

        // Only the known synthetic pair from this run can enter the in-memory fixture.
        stage = "simulated_link";
        guard();
        require(APP.equals(activePackage()));
        AccessibilityNodeInfo context = appNode("quoted_context");
        AccessibilityNodeInfo draft = appNode("draft");
        require(shows(context, QUOTED + FIRST) && readOnly(context));
        require(shows(draft, instruction()) && draft.isEditable());
        require(context.getWindowId() == draft.getWindowId());
        JellyHandoff.verify(text(context).toString(), text(draft).toString(), marker);
        awaitSaved();
        passed.add(stage);
    }

    private void launchPanel() {
        getTargetContext()
                .startActivity(
                        new Intent(Intent.ACTION_ASSIST)
                                .setClassName(APP, APP + ".AssistActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void live() {
        stage = phase;
        if ("live_start".equals(phase)) liveStart();
        else if ("live_next".equals(phase)) liveNext();
        else liveDone();
        passed.clear();
        passed.add(phase);
    }

    /** Selects the comment in Jelly, cancels one review, then approves the same request. */
    private void liveStart() {
        // An old reference must never satisfy a later phase.
        require(livePreferences().edit().clear().commit());
        awaitPage();
        offer("draft", FIRST);
        press("share_create", "Create draft");
        awaitLiveDraft("");
        enter("draft", LIVE_INSTRUCTION);
        awaitLiveDraft(LIVE_INSTRUCTION);

        String request =
                LIVE_DESTINATION
                        + "New thread\n\nQuote:\n"
                        + FIRST
                        + "\n\nInstruction:\n"
                        + LIVE_INSTRUCTION;
        review("linked_review", request);
        tap("linked_cancel");
        await(6_000, () -> anyAppNode("linked_confirm") == null);
        awaitLiveDraft(LIVE_INSTRUCTION);
        // Cancelling must not queue anything.
        require(anyAppNode("linked_status") == null && anyAppNode("linked_thread") == null);

        review("linked_review", request);
        confirm(request, LIVE_INSTRUCTION);
    }

    /** Checks the first reply, remembers its thread and approves one follow-up there. */
    private void liveNext() {
        openLivePanel();
        String thread = awaitReply(LIVE_INSTRUCTION);
        require(livePreferences().edit().putString("thread", thread).commit());
        enter("linked_followup", LIVE_QUESTION);
        String request =
                LIVE_DESTINATION + "Same thread: " + thread + "\n\nInstruction:\n" + LIVE_QUESTION;
        review("linked_followup_review", request);
        confirm(request, LIVE_QUESTION);
    }

    private void liveDone() {
        String thread = livePreferences().getString("thread", "");
        require(!thread.isEmpty());
        openLivePanel();
        require(awaitReply(LIVE_QUESTION).equals(thread));
        reveal("linked_earlier");
        require(text(anyAppNode("linked_earlier")).toString().contains(FIRST));
    }

    /** Private to this test app. Holds only the thread reference, never a reply. */
    private SharedPreferences livePreferences() {
        return getTargetContext().getSharedPreferences("live", Context.MODE_PRIVATE);
    }

    /** Reopens the panel, so that it shows what the host reported since the last phase. */
    private void openLivePanel() {
        if (!windows(APP).isEmpty()) {
            tap("close");
            await(6_000, () -> windows(APP).isEmpty());
        }
        launchPanel();
        await(15_000, () -> APP.equals(activePackage()));
    }

    /** Requires a draft that holds only the synthetic comment and this instruction. */
    private void awaitLiveDraft(String instruction) {
        await(15_000, () -> has("quoted_context", QUOTED + FIRST) && has("draft", instruction));
        settle();
        reveal("quoted_context");
        reveal("draft");
        AccessibilityNodeInfo context = anyAppNode("quoted_context");
        AccessibilityNodeInfo draft = anyAppNode("draft");
        require(has("quoted_context", QUOTED + FIRST) && context != null && readOnly(context));
        require(has("draft", instruction) && draft != null && draft.isEditable());
        require(anyAppNode("quote_shortened") == null && anyAppNode("quote_links") == null);
    }

    /**
     * Waits for the visible reply to this instruction and returns its thread. The status names the
     * instruction, so an earlier reply can't pass as this one.
     */
    private String awaitReply(String instruction) {
        String status = liveStatus("Completed", instruction);
        await(15_000, () -> has("linked_status", status) && replyNamesComment());
        settle();
        reveal("linked_status");
        reveal("linked_reply");
        reveal("linked_thread");
        require(has("linked_status", status) && replyNamesComment());
        Matcher thread = LIVE_THREAD.matcher(text(anyAppNode("linked_thread")));
        require(thread.matches());
        return thread.group(1);
    }

    private boolean replyNamesComment() {
        String reply = text(anyAppNode("linked_reply")).toString();
        return reply.startsWith("Reply:\n") && reply.contains(FIRST);
    }

    private static String liveStatus(String state, String instruction) {
        return "render-farm: " + state + "\nInstruction: " + instruction;
    }

    private void enter(String id, String value) {
        reveal(id);
        AccessibilityNodeInfo field = anyAppNode(id);
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        guard();
        require(field != null && field.isEditable() && field.isEnabled());
        require(APP.equals(activePackage()));
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
        await(6_000, () -> has(id, value));
    }

    /** Opens the consent screen and requires it to show exactly this request. */
    private void review(String button, String request) {
        tap(button);
        await(6_000, () -> has("linked_request", request));
        settle();
        reveal("linked_request");
        reveal("linked_disclosure");
        require(text(anyAppNode("linked_disclosure")).toString().contains("full access"));
        require(has("linked_request", request));
    }

    /** Approves the exact request just reviewed. It stays queued until the host collects it. */
    private void confirm(String request, String instruction) {
        await(10_000, () -> tappable("linked_confirm") != null);
        settle();
        AccessibilityNodeInfo confirm = tappable("linked_confirm");
        guard();
        require(confirm != null && APP.equals(activePackage()) && has("linked_request", request));
        require(confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        String queued = liveStatus("Queued", instruction);
        await(10_000, () -> anyAppNode("linked_confirm") == null && has("linked_status", queued));
        reveal("linked_status");
    }

    private void reveal(String id) {
        await(6_000, () -> onScreen(anyAppNode(id)));
    }

    /** Matches the whole text, even if the node is scrolled out of view. */
    private boolean has(String id, String expected) {
        AccessibilityNodeInfo node = anyAppNode(id);
        // An empty field reports its hint as text.
        return node != null && expected.contentEquals(node.isShowingHintText() ? "" : text(node));
    }

    /** Taps one of the assistant's controls, scrolling to it if needed. */
    private void tap(String id) {
        // The assistant can ignore or disable a button until its window settles.
        await(10_000, () -> tappable(id) != null);
        settle();
        AccessibilityNodeInfo node = tappable(id);
        guard();
        require(node != null && APP.equals(activePackage()));
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private AccessibilityNodeInfo tappable(String id) {
        AccessibilityNodeInfo node = anyAppNode(id);
        if (!onScreen(node) || !node.isEnabled() || !node.isClickable()) return null;
        require(APP.contentEquals(string(node.getPackageName())));
        AccessibilityWindowInfo window = node.getWindow();
        return window != null && window.isFocused() ? node : null;
    }

    /** Asks for a hidden node to be scrolled into view. The caller looks again. */
    private static boolean onScreen(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isVisibleToUser()) return true;
        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        return false;
    }

    /** Returns this node even if it is scrolled out of view, or null. */
    private AccessibilityNodeInfo anyAppNode(String id) {
        List<AccessibilityNodeInfo> nodes =
                walk(
                        windows(APP),
                        node -> (APP + ":id/" + id).equals(node.getViewIdResourceName()));
        require(nodes.size() <= 1);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    private void setUp() throws Exception {
        require(phase != null);
        require("select".equals(phase) || "reopen".equals(phase) || LIVE.contains(phase));
        require(marker != null && marker.matches("ThreadCheck[0-9a-f]{12}"));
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

    /** Selects one comment and checks the assistant's preview of it. */
    private void offer(String step, String word) {
        stage = step + "_menu";
        // WebView keeps the previous selection and its menu after the assistant closes.
        if (!"first".equals(step)) clearSelection(word);
        AccessibilityNodeInfo comment = locate(word);
        Rect bounds = bounds(comment);
        // The center of a full-width block would miss a short word.
        require(bounds.width() <= 8 * bounds.height());
        touch(comment, LONG_PRESS_MS);
        await(6_000, () -> menuButton(LABEL) != null || menuButton(OPEN_OVERFLOW) != null);
        AccessibilityNodeInfo item = findMenuItem();
        passed.add(stage);

        stage = step + "_preview";
        click(item, LABEL);
        awaitPreview(QUOTED + word);
        passed.add(stage);
    }

    private void discard(String step) {
        stage = step + "_discard";
        press("share_discard", "Discard");
        await(6_000, () -> JELLY.equals(activePackage()) && windows(APP).isEmpty());
        awaitPage();
        passed.add(stage);
    }

    private void createDraft() {
        stage = "draft_confirm";
        press("share_create", "Create draft");
        awaitPanel(DRAFT_THREAD, QUOTED + FIRST, "", DRAFTING, "Save offline");
        passed.add(stage);
    }

    // Bind the saved instruction to this fresh guest without copying either comment.
    private String instruction() {
        return "Follow up on " + marker.substring("ThreadCheck".length());
    }

    private void saveInstruction() {
        stage = "instruction";
        AccessibilityNodeInfo draft = appNode("draft");
        require(draft != null && draft.isEditable() && draft.isEnabled());
        Bundle text = new Bundle();
        text.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, instruction());
        guard();
        require(APP.equals(activePackage()));
        require(draft.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
        awaitPanel(DRAFT_THREAD, QUOTED + FIRST, instruction(), DRAFTING, "Save offline");
        press("send", "Save offline");
        awaitSaved();
        passed.add(stage);
    }

    private void awaitSaved() {
        awaitPanel(DRAFT_THREAD, QUOTED + FIRST, instruction(), OFFLINE, "Retry");
    }

    /** Waits for exactly this panel, then checks that it stays that way. */
    private void awaitPanel(
            String thread, String quote, String instruction, String status, String button) {
        await(15_000, () -> panelShows(thread, quote, instruction, status, button));
        settle();
        require(panelShows(thread, quote, instruction, status, button));
    }

    /** A null quote means the thread must have none. No state here has history or an approval. */
    private boolean panelShows(
            String thread, String quote, String instruction, String status, String button) {
        if (!APP.equals(activePackage())) return false;
        List<AccessibilityNodeInfo> roots = windows(APP);
        if (roots.size() != 1) return false;
        String prefix = APP + ":id/";
        Map<String, AccessibilityNodeInfo> nodes = new HashMap<>();
        // Include nodes that are scrolled out of view, so that they cannot pass as absent.
        for (AccessibilityNodeInfo node :
                walk(roots, n -> string(n.getViewIdResourceName()).toString().startsWith(prefix))) {
            require(APP.contentEquals(string(node.getPackageName())));
            String id = node.getViewIdResourceName().substring(prefix.length());
            if (nodes.put(id, node) != null) return false;
        }
        for (String id : List.of("history", "approve", "quote_shortened", "quote_links"))
            if (nodes.containsKey(id)) return false;
        AccessibilityNodeInfo context = nodes.get("quoted_context");
        if (quote == null ? context != null : !shows(context, quote) || !readOnly(context))
            return false;
        AccessibilityNodeInfo draft = nodes.get("draft");
        AccessibilityNodeInfo send = nodes.get("send");
        return shows(nodes.get("threads"), thread)
                && shows(nodes.get("status"), status)
                && shows(draft, instruction)
                && draft.isEditable()
                && shows(send, button)
                && send.isEnabled() == !instruction.isEmpty()
                && nodes.containsKey("stop") == OFFLINE.equals(status)
                && nodes.containsKey("time") == (quote == null && instruction.isEmpty());
    }

    private static boolean shows(AccessibilityNodeInfo node, String expected) {
        if (node == null || !node.isVisibleToUser()) return false;
        // An empty field reports its hint as text.
        return expected.contentEquals(node.isShowingHintText() ? "" : text(node));
    }

    private static boolean readOnly(AccessibilityNodeInfo node) {
        return !node.isEditable()
                && !node.isClickable()
                && !node.isLongClickable()
                && !node.getActionList()
                        .contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
    }

    /** Switches threads, requiring the menu to list exactly the two expected ones. */
    private void selectThread(String from, String to) {
        press("threads", from);
        await(6_000, () -> threadRow(to) != null);
        settle();
        AccessibilityNodeInfo row = threadRow(to);
        guard();
        require(row != null && APP.equals(activePackage()));
        require(row.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    /** Returns the clickable row once the whole menu is ready, or null. */
    private AccessibilityNodeInfo threadRow(String label) {
        List<AccessibilityNodeInfo> menu = windows(APP);
        // The button that opens the menu shows a thread name too.
        menu.removeIf(
                root -> !root.findAccessibilityNodeInfosByViewId(APP + ":id/threads").isEmpty());
        List<AccessibilityNodeInfo> labels = find(menu, node -> text(node).length() > 0);
        List<String> names = new ArrayList<>();
        for (AccessibilityNodeInfo node : labels) names.add(text(node).toString());
        if (names.size() != THREAD_MENU.size() || !names.containsAll(THREAD_MENU)) return null;
        AccessibilityNodeInfo row = labels.get(names.indexOf(label));
        int depth = 0;
        while (row != null && !row.isClickable()) {
            require(++depth <= 64);
            row = row.getParent();
        }
        if (row == null || !row.isVisibleToUser() || !row.isEnabled()) return null;
        require(APP.contentEquals(string(row.getPackageName())));
        return row;
    }

    /** Waits for the marker and both comments, each exactly once, in Jelly's WebView. */
    private void awaitPage() {
        await(
                15_000,
                () -> {
                    if (!JELLY.equals(activePackage())) return false;
                    AccessibilityNodeInfo web = webView();
                    if (web == null) return false;
                    pageWindow = web.getWindowId();
                    return word(marker) != null && word(FIRST) != null && word(SECOND) != null;
                });
    }

    /** Taps known page text that no menu or selection handle covers. */
    private void clearSelection(String next) {
        settle();
        AccessibilityNodeInfo target = locate(marker);
        if (!uncovered(target)) target = locate(next);
        touch(target, TAP_MS);
        settle();
        await(6_000, () -> popups().isEmpty());
    }

    private AccessibilityNodeInfo webView() {
        List<AccessibilityNodeInfo> all =
                find(windows(JELLY), node -> WEB_VIEW.contentEquals(string(node.getClassName())));
        // The view and the root of its page both report this class. Keep the view.
        List<AccessibilityNodeInfo> views = new ArrayList<>(all);
        views.removeIf(node -> inside(node, all));
        require(views.size() <= 1);
        return views.isEmpty() ? null : views.get(0);
    }

    /** Returns the one innermost page node with this exact text, or null. */
    private AccessibilityNodeInfo word(String word) {
        AccessibilityNodeInfo web = webView();
        if (web == null) return null;
        List<AccessibilityNodeInfo> all = find(List.of(web), n -> word.contentEquals(text(n)));
        List<AccessibilityNodeInfo> nodes = new ArrayList<>(all);
        nodes.removeIf(node -> all.stream().anyMatch(other -> inside(other, List.of(node))));
        require(nodes.size() <= 1);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    private static boolean inside(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> outer) {
        int depth = 0;
        for (AccessibilityNodeInfo up = node.getParent(); up != null; up = up.getParent()) {
            require(++depth <= 64);
            if (outer.contains(up)) return true;
        }
        return false;
    }

    /** Returns the page text once its bounds stop moving. */
    private AccessibilityNodeInfo locate(String word) {
        AccessibilityNodeInfo[] found = new AccessibilityNodeInfo[1];
        await(
                6_000,
                () -> {
                    AccessibilityNodeInfo before = word(word);
                    settle();
                    found[0] = word(word);
                    return before != null
                            && found[0] != null
                            && bounds(before).equals(bounds(found[0]));
                });
        AccessibilityNodeInfo web = webView();
        require(web != null && web.getWindowId() == found[0].getWindowId());
        require(!bounds(found[0]).isEmpty() && bounds(web).contains(bounds(found[0])));
        return found[0];
    }

    /** Checks that the topmost window at the center of this node is the page's own window. */
    private boolean uncovered(AccessibilityNodeInfo node) {
        Rect bounds = bounds(node);
        ui.clearCache();
        // Android lists the windows from top to bottom.
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            Region region = new Region();
            window.getRegionInScreen(region);
            if (region.contains(bounds.centerX(), bounds.centerY()))
                return window.getId() == node.getWindowId();
        }
        return false;
    }

    /** Touches the center of a node that the caller has just located and found uncovered. */
    private void touch(AccessibilityNodeInfo node, int holdMs) {
        guard();
        require(JELLY.equals(activePackage()));
        Rect bounds = bounds(node);
        String expected = text(node).toString();
        require(node.getWindowId() == pageWindow && node.refresh() && node.isVisibleToUser());
        require(expected.contentEquals(text(node)) && bounds.equals(bounds(node)));
        require(uncovered(node));
        long down = SystemClock.uptimeMillis();
        inject(down, MotionEvent.ACTION_DOWN, bounds);
        boolean release = false;
        try {
            SystemClock.sleep(holdMs);
            guard();
            require(JELLY.equals(activePackage()));
            release = true;
        } finally {
            inject(down, release ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL, bounds);
        }
    }

    private void inject(long down, int action, Rect bounds) {
        MotionEvent.PointerProperties finger = new MotionEvent.PointerProperties();
        finger.id = 0;
        finger.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords point = new MotionEvent.PointerCoords();
        point.x = bounds.centerX();
        point.y = bounds.centerY();
        point.pressure = 1;
        point.size = 1;
        MotionEvent event =
                MotionEvent.obtain(
                        down,
                        SystemClock.uptimeMillis(),
                        action,
                        1,
                        new MotionEvent.PointerProperties[] {finger},
                        new MotionEvent.PointerCoords[] {point},
                        0,
                        0,
                        1,
                        1,
                        0,
                        0,
                        InputDevice.SOURCE_TOUCHSCREEN,
                        0);
        try {
            require(ui.injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    /** Finds the assistant's item, opening and scrolling the menu's overflow list if needed. */
    private AccessibilityNodeInfo findMenuItem() {
        long until = SystemClock.elapsedRealtime() + 12_000;
        int opened = 0;
        while (SystemClock.elapsedRealtime() < until) {
            settle();
            guard();
            AccessibilityNodeInfo item = menuButton(LABEL);
            if (item != null) return item;
            if (menuButton(CLOSE_OVERFLOW) != null) {
                List<AccessibilityNodeInfo> lists =
                        find(
                                popups(),
                                node ->
                                        node.getActionList()
                                                .contains(
                                                        AccessibilityNodeInfo.AccessibilityAction
                                                                .ACTION_SCROLL_FORWARD));
                require(lists.size() <= 1);
                if (!lists.isEmpty()) {
                    require(menuNode(lists.get(0)) && JELLY.equals(activePackage()));
                    lists.get(0).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                }
            } else {
                // A late update can close the overflow list again.
                AccessibilityNodeInfo more = menuButton(OPEN_OVERFLOW);
                if (more != null) {
                    require(++opened <= 3);
                    click(more, OPEN_OVERFLOW);
                }
            }
            SystemClock.sleep(300);
        }
        throw new AssertionError();
    }

    /** Returns the one clickable menu entry with this exact label, or null. */
    private AccessibilityNodeInfo menuButton(String label) {
        AccessibilityNodeInfo result = null;
        for (AccessibilityNodeInfo node :
                find(
                        popups(),
                        n ->
                                label.contentEquals(text(n))
                                        || label.contentEquals(
                                                string(n.getContentDescription())))) {
            int depth = 0;
            while (node != null && !node.isClickable()) {
                require(++depth <= 64);
                node = node.getParent();
            }
            // The tree can change while it is read. The caller looks again.
            if (node == null) return null;
            require(menuNode(node) && (result == null || result.equals(node)));
            result = node;
        }
        return result;
    }

    private static boolean menuNode(AccessibilityNodeInfo node) {
        CharSequence owner = string(node.getPackageName());
        return (JELLY.contentEquals(owner) || SYSTEM_UI.contentEquals(owner))
                && !node.isEditable()
                && !node.isPassword();
    }

    private void awaitPreview(String expected) {
        await(
                6_000,
                () -> {
                    if (!APP.equals(activePackage())) return false;
                    AccessibilityNodeInfo preview = appNode("share_text");
                    return preview != null && expected.contentEquals(text(preview));
                });
        settle();
        require(expected.contentEquals(text(appNode("share_text"))));
        require(appNode("share_shortened") == null && appNode("share_links") == null);
    }

    private AccessibilityNodeInfo appNode(String id) {
        List<AccessibilityNodeInfo> nodes =
                find(
                        windows(APP),
                        node -> (APP + ":id/" + id).equals(node.getViewIdResourceName()));
        require(nodes.size() <= 1);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    /** Clicks one of the assistant's buttons, identified by both its ID and label. */
    private void press(String id, String label) {
        // The assistant ignores some buttons until its window has input focus.
        await(6_000, () -> pressable(id, label) != null);
        settle();
        AccessibilityNodeInfo node = pressable(id, label);
        guard();
        require(node != null && APP.equals(activePackage()));
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private AccessibilityNodeInfo pressable(String id, String label) {
        AccessibilityNodeInfo node = appNode(id);
        if (!shows(node, label) || !node.isEnabled() || !node.isClickable()) return null;
        require(APP.contentEquals(string(node.getPackageName())));
        AccessibilityWindowInfo window = node.getWindow();
        return window != null && window.isFocused() ? node : null;
    }

    /** Clicks a selection menu entry only while Jelly is in front. */
    private void click(AccessibilityNodeInfo node, String label) {
        guard();
        require(JELLY.equals(activePackage()));
        require(node.refresh() && node.isVisibleToUser() && node.isEnabled() && node.isClickable());
        // A delayed menu update can rebind a row to another action.
        require(node.equals(menuButton(label)));
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private String activePackage() {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        return root == null ? null : string(root.getPackageName()).toString();
    }

    /** Returns the roots of the app's own windows. No other window's nodes are searched. */
    private List<AccessibilityNodeInfo> windows(String owner) {
        ui.clearCache();
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && owner.contentEquals(string(root.getPackageName()))) roots.add(root);
        }
        return roots;
    }

    /** Returns Jelly's windows other than the page, so page text never counts as a menu. */
    private List<AccessibilityNodeInfo> popups() {
        List<AccessibilityNodeInfo> roots = windows(JELLY);
        roots.removeIf(root -> root.getWindowId() == pageWindow);
        return roots;
    }

    private static List<AccessibilityNodeInfo> find(
            List<AccessibilityNodeInfo> roots, Predicate<AccessibilityNodeInfo> matches) {
        return walk(roots, node -> node.isVisibleToUser() && matches.test(node));
    }

    /** Walks the tree, because Android's own searches skip a menu embedded by SystemUI. */
    private static List<AccessibilityNodeInfo> walk(
            List<AccessibilityNodeInfo> roots, Predicate<AccessibilityNodeInfo> matches) {
        List<AccessibilityNodeInfo> queue = new ArrayList<>(roots);
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            require(i < 500);
            AccessibilityNodeInfo node = queue.get(i);
            if (matches.test(node)) found.add(node);
            for (int child = 0; child < node.getChildCount(); child++) {
                AccessibilityNodeInfo next = node.getChild(child);
                if (next != null) queue.add(next);
            }
        }
        return found;
    }

    private static Rect bounds(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds;
    }

    private static CharSequence text(AccessibilityNodeInfo node) {
        return node == null ? "" : string(node.getText());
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
