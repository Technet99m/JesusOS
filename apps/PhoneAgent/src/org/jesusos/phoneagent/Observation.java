package org.jesusos.phoneagent;

import android.accessibilityservice.AccessibilityService;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Region;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityNodeInfo.RangeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One bounded snapshot of the only app window in front.
 *
 * <p>The service needs canRetrieveWindowContent, canTakeScreenshot, flagRetrieveInteractiveWindows,
 * flagReportViewIds and flagIncludeNotImportantViews. {@link #read} and {@link #prepare} block on
 * other processes, so call them off the main thread.
 *
 * <p>{@link #screen} for the model. Empty fields are omitted, and all text is untrusted app data:
 *
 * <pre>
 * {"package", "title", "rotation": 0-3, "size": [width, height], "keyboard": bool,
 *  "truncated": bool,
 *  "nodes": [{"id", "in": ID of the nearest listed container, "role", "text", "label", "hint",
 *    "error", "value", "input", "length", "selection": [start, end], "multiline": bool,
 *    "textTruncated": bool, "state": [checked|unchecked|selected|focused|disabled|editable],
 *    "actions": [tap|longPress|type|scrollDown|scrollUp],
 *    "box": [left, top, right, bottom], 0..1000 across {@link #bounds}, like the screenshot}]}
 * </pre>
 */
final class Observation {
    private static final int MAX_VISITED = 2_000;
    private static final int MAX_DEPTH = 100;
    private static final int MAX_NODES = 200;
    private static final int MAX_TEXT = 20_000;
    private static final int MAX_INPUT = 2_000;
    private static final int MAX_IMAGE_SIDE = 1024;
    private static final long READ_MS = 3_000;
    private static final long CAPTURE_MS = 10_000;
    private static final long RETRY_MS = 400; // Android allows one per window every 333 ms.
    private static final int PREFETCH =
            AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST
                    | AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE;
    private static final String[] ACTIONS = {
        "tap", "longPress", "type", "scrollDown", "scrollUp", "imeEnter", "select", "insert"
    };

    final int windowId;

    /** The Android task of the window, or {@link AppTasks#NONE}. */
    final int taskId;

    private GestureFrame frame;

    boolean matchesGesture(Observation other, JSONObject action) {
        int x = action.optInt("x", -1), y = action.optInt("y", -1);
        return frame != null
                && frame.matches(other.frame, x, y, action.optInt("x2", x), action.optInt("y2", y));
    }

    /** SHA-256 of the window, its rotation and every visible node, including text cut below. */
    final String revision;

    final JSONObject screen;

    /** The whole app window in screen pixels, also where system bars or the keyboard cover it. */
    final Rect bounds;

    final int rotation;

    private final AccessibilityService service;
    final String packageName;
    // Non-null for an enabled interactive session on an unlocked development phone.
    private final Set<String> chatApps;
    private final boolean themeOnly;

    /** System bars and the keyboard. Nodes below them are left out. */
    private final Region bars = new Region();

    private final Region shortcut = new Region();

    static final class Blocked extends IllegalStateException {
        final String state;

        Blocked(String state, String reason) {
            super(reason);
            this.state = state;
        }
    }

    /** This service's own overlay. It moves independently, so it is not part of the revision. */
    private final Region overlay = new Region();

    // Listed nodes by ID, and what each looked like.
    private final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    private final List<String> prints = new ArrayList<>();

    private final Surroundings around;

    /** Identifies the window and all it has, except this field. See {@link Surroundings}. */
    String around(int field) {
        return around.without(field);
    }

    private final MessageDigest digest;
    private final JSONArray list = new JSONArray();
    private final long deadline = SystemClock.elapsedRealtime() + READ_MS;
    private int visited, editableCount;
    private final ScreenText said = new ScreenText();
    final AskFirst.Calculator calculator;

    /** What the text that is missing in {@link #screen} is about. The model never gets this. */
    Set<String> missed() {
        return said.topics;
    }

    // Chat apps only. Separate from labels, so any text that can be entered can be read back.
    private int editableLeft = MAX_TEXT;
    private boolean missingNodes;

    /**
     * Reads the window in front.
     *
     * @param launched after a launch in chat, the known tasks. Allows a picker in place of the
     *     expected app if it was seen in that app's task before. Otherwise null.
     * @param launchedFrom the task in front before that launch, or {@link AppTasks#NONE}
     * @throws IllegalStateException if it isn't safe to use. The message has no text from the app.
     */
    static Observation read(
            AccessibilityService service,
            String expectedPackage,
            Set<String> chatApps,
            boolean transition,
            AppTasks launched,
            int launchedFrom) {
        try {
            return new Observation(
                    service, expectedPackage, chatApps, transition, launched, launchedFrom);
        } catch (JSONException | NoSuchAlgorithmException | RuntimeException e) {
            if (e instanceof Blocked || e.getClass() == IllegalStateException.class)
                throw (IllegalStateException) e;
            throw new IllegalStateException("Could not read the screen");
        }
    }

    private Observation(
            AccessibilityService service,
            String expectedPackage,
            Set<String> chatApps,
            boolean transition,
            AppTasks launched,
            int launchedFrom)
            throws JSONException, NoSuchAlgorithmException {
        require(
                expectedPackage != null
                        && !expectedPackage.isEmpty()
                        && !expectedPackage.equals(service.getPackageName()),
                "Not an allowed app");
        this.service = service;
        this.chatApps = chatApps;
        digest = MessageDigest.getInstance("SHA-256");
        service.clearCache(); // Otherwise a missed event could return an old screen.

        List<AccessibilityWindowInfo> windows = service.getWindows();
        AccessibilityWindowInfo target = null;
        for (AccessibilityWindowInfo window : windows) {
            if (!window.isFocused()) continue;
            require(target == null, "More than one window has focus");
            target = window;
        }
        require(
                target != null
                        && target.isActive()
                        && target.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        && target.getDisplayId() == Display.DEFAULT_DISPLAY
                        && !target.isInPictureInPictureMode(),
                "No single app window is in front");
        AccessibilityNodeInfo root = target.getRoot(PREFETCH);
        require(root != null, "The app window has no readable content");
        String focused = text(root.getPackageName());
        if ("com.android.permissioncontroller".equals(focused)
                || "com.google.android.permissioncontroller".equals(focused)) {
            throw new Blocked("permission", "Answer the Android permission prompt, then retry.");
        }
        if (chatApps == null
                && "com.android.contacts".equals(expectedPackage)
                && "com.android.settings".equals(focused)) {
            throw new Blocked("storage", "Check the default account in Contacts, then retry.");
        }
        taskId = AppTasks.id(target.toString(), target.getId());
        if ((!transition || chatApps == null) && !expectedPackage.equals(focused)) {
            // Only allowed apps are named as a handoff. The checks below still apply to a picker.
            require(
                    chatApps != null && launched != null && chatApps.contains(focused),
                    "Another app is open");
            AppTasks.Front front =
                    launched.front(
                            expectedPackage,
                            focused,
                            AppCatalog.picker(service, focused),
                            taskId,
                            launchedFrom);
            require(front != AppTasks.Front.WINDOW, "The app did not open");
            if (front == AppTasks.Front.HANDOFF)
                throw new Blocked(
                        "handoff", "Another app's screen is in front. Close it, then retry.");
        }
        if (chatApps != null
                && (!chatApps.contains(focused) || AppCatalog.chatLaunch(service, focused) == null))
            throw new Blocked(
                    "protected", "This window is outside Phone Use. Take over on the phone.");
        packageName = focused;
        calculator = Access.CALCULATOR.equals(packageName) ? new AskFirst.Calculator() : null;
        themeOnly = chatApps == null && ThemeScope.PACKAGE.equals(focused);
        if (!themeOnly && ThemeScope.PACKAGE.equals(focused) && !SettingsScope.allowed(root))
            throw new Blocked("protected", "This Settings page needs you. Take over on the phone.");

        windowId = target.getId();
        // The window's own region is where it takes touches: for a dialog, the whole screen.
        bounds = position(root);
        Display display =
                service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        rotation = display.getRotation();
        Rect full =
                service.getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        // Leaves room for a letterboxed cutout. Dialogs, popups and split screen are smaller.
        boolean fullSize =
                bounds.width() >= full.width() * 0.9 && bounds.height() >= full.height() * 0.9;
        require(
                !bounds.isEmpty()
                        && full.contains(bounds)
                        && ((chatApps != null && !ThemeScope.PACKAGE.equals(packageName))
                                || fullSize),
                "A dialog or partial window is open");

        boolean keyboard = false;
        for (AccessibilityWindowInfo window : windows) {
            // A focused app dialog has its own tree and window screenshot. Never read or
            // dispatch to the application window behind it.
            if (chatApps != null
                    && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                    && window.getLayer() < target.getLayer()
                    && !window.isInPictureInPictureMode()) continue;
            if (window.getId() != windowId) keyboard |= classify(window, full);
        }

        around = new Surroundings(packageName, windowId, taskId, text(target.getTitle()));
        add(packageName, text(target.getTitle()), bounds.flattenToString());
        add(windowId + " " + rotation + " " + full.flattenToString() + " " + keyboard);
        visit(root, -1, 0, new Rect(bounds));
        // Files dialogs can filter obscured touches. Android then hides their whole tree from
        // services that aren't accessibility tools. Renaming, deleting and granting access to a
        // folder look the same here. Never infer which one it is from a screenshot alone. A full
        // window without controls may have another cause, such as still loading.
        if (chatApps != null && "com.android.documentsui".equals(packageName) && nodes.isEmpty()) {
            require(!fullSize, "Files shows no readable controls. Check it on the phone.");
            throw new Blocked(
                    "dialog", "Check Files on the phone. Finish or cancel any dialog, then retry.");
        }
        require(chatApps != null || !nodes.isEmpty(), "The app window has no readable content");

        screen =
                new JSONObject()
                        .put("package", packageName)
                        .put("rotation", rotation)
                        .put("size", new JSONArray().put(bounds.width()).put(bounds.height()))
                        .put("keyboard", keyboard);
        if (!themeOnly) said.put(screen, "title", text(target.getTitle()));
        screen.put("truncated", said.truncated).put("nodes", list);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
        revision = hex.toString();
    }

    /** Accepts another window or throws. Returns whether it is the keyboard. */
    private boolean classify(AccessibilityWindowInfo window, Rect full) {
        Region region = new Region();
        window.getRegionInScreen(region);
        Rect area = region.getBounds();
        if (!Rect.intersects(area, bounds)) return false;
        AccessibilityNodeInfo root = window.getRoot();
        String owner = root == null ? "" : text(root.getPackageName());
        switch (window.getType()) {
            case AccessibilityWindowInfo.TYPE_APPLICATION:
                // Selection handles, floating toolbars and suggestions are child windows.
                // Never read their contents or dispatch a gesture through them. Some handles
                // have no accessibility tree, so require Android's parent link in every case.
                AccessibilityWindowInfo parent = window.getParent();
                require(
                        chatApps != null
                                && parent != null
                                && parent.getId() == windowId
                                && !window.isActive()
                                && !window.isFocused()
                                && !window.isInPictureInPictureMode()
                                && window.getDisplayId() == Display.DEFAULT_DISPLAY
                                && (root == null || owner.equals(packageName)),
                        "Another window covers the app");
                bars.op(region, Region.Op.UNION);
                add("child", area.flattenToString());
                return false;
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY:
                if (!owner.equals(service.getPackageName()))
                    throw new Blocked("overlay", "Dismiss the other overlay and retry.");
                overlay.op(region, Region.Op.UNION);
                return false;
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD:
                String selected =
                        Settings.Secure.getString(
                                service.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
                require(
                        !owner.isEmpty() && text(selected).startsWith(owner + "/"),
                        "An unexpected keyboard is open");
                bars.op(region, Region.Op.UNION);
                return true;
            case AccessibilityWindowInfo.TYPE_SYSTEM:
                if (owner.equals("com.android.systemui")
                        && !window.isFocused()
                        && !window.isActive()
                        && window.getDisplayId() == Display.DEFAULT_DISPLAY
                        && isShortcut(root)) {
                    shortcut.op(region, Region.Op.UNION);
                    bars.op(region, Region.Op.UNION);
                    add("shortcut", area.flattenToString());
                    return false;
                }
                // Status and navigation bars only. A heads-up notification also starts at the top
                // edge but is narrower. With gestures, the navigation bar is just its buttons.
                boolean wide = area.left <= full.left && area.right >= full.right;
                boolean tall = area.top <= full.top && area.bottom >= full.bottom;
                boolean top = wide && area.bottom <= full.top + full.height() * 0.15;
                boolean bottom = area.top >= full.bottom - full.height() * 0.15;
                boolean side =
                        tall
                                && area.width() <= full.width() * 0.15
                                && (area.left <= full.left || area.right >= full.right);
                if (!owner.equals("com.android.systemui") || !(top || bottom || side))
                    throw new Blocked("overlay", "Dismiss the system overlay and retry.");
                bars.op(region, Region.Op.UNION);
                return false;
            default:
                throw new IllegalStateException("Another window covers the app");
        }
    }

    // SystemUI's floating accessibility menu can be dragged anywhere. Identify its own
    // localized description, never the label of an installed service or the window size.
    private boolean isShortcut(AccessibilityNodeInfo root) {
        Resources res = service.getResources();
        int id = res.getIdentifier("accessibility_select_shortcut_menu_title", "string", "android");
        if (id == 0) return false;
        String title = res.getString(id);
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(title)) {
            if (title.contentEquals(text(node.getContentDescription()))
                    && "com.android.systemui".contentEquals(text(node.getPackageName())))
                return true;
        }
        return false;
    }

    private boolean hiddenCenter(AccessibilityNodeInfo node) {
        Rect box = position(node);
        return shortcut.contains(box.centerX(), box.centerY());
    }

    boolean underShortcut(int index) {
        return index >= 0 && index < nodes.size() && hiddenCenter(nodes.get(index));
    }

    // The only other positive Calculator dialog offers more time for a calculation.
    private boolean longerTimeout(CharSequence label) {
        if (label == null || label.length() == 0) return false;
        try {
            Resources res = service.getPackageManager().getResourcesForApplication(packageName);
            int id = res.getIdentifier("ok_remove_timeout", "string", packageName);
            return id != 0 && res.getString(id).equalsIgnoreCase(label.toString());
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
            return false;
        }
    }

    // DocumentsUI reuses the same positive button for grants, Save, Rename and New folder.
    // Match its own localized resources, and leave ambiguous buttons to the user.
    private boolean directoryGrant(CharSequence label) {
        if (label == null || label.length() == 0) return true;
        try {
            Resources res = service.getPackageManager().getResourcesForApplication(packageName);
            for (String name : new String[] {"open_tree_button", "allow"}) {
                int id = res.getIdentifier(name, "string", packageName);
                if (id == 0 || res.getString(id).equalsIgnoreCase(label.toString())) return true;
            }
            return false;
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
            return true;
        }
    }

    private void visit(AccessibilityNodeInfo node, int container, int depth, Rect clip)
            throws JSONException {
        require(++visited <= MAX_VISITED && depth <= MAX_DEPTH, "The screen is too complex");
        require(SystemClock.elapsedRealtime() < deadline, "Reading the screen took too long");
        CharSequence owner = node.getPackageName();
        require(
                owner == null || packageName.contentEquals(owner),
                "The window has content from another app");
        // Also applies to fields scrolled out of view.
        // Android's directory grant button can confer persistent access to an entire tree.
        if ("com.android.documentsui".equals(packageName)
                && "android:id/button1".equals(node.getViewIdResourceName())
                && node.isVisibleToUser()
                && directoryGrant(node.getText()))
            throw new Blocked("permission", "Review file access on the phone.");
        require(!isSensitive(node), "The screen has a password or other private field");

        if (node.isEditable()) editableCount++;
        int place = around.enter(describe(node));
        int listed = nodes.size();
        Rect box = position(node);
        boolean shows = node.isVisibleToUser() && box.intersect(clip);
        if (shows) {
            Region left = new Region(box);
            left.op(bars, Region.Op.DIFFERENCE);
            shows = !left.isEmpty();
            box = left.getBounds();
        }
        if (shows) {
            String print = print(node);
            add(print, box.flattenToString());
            container = emit(node, print, container, box);
            if (calculator != null) {
                String id = text(node.getViewIdResourceName());
                calculator.observe(nodes.size() > listed ? listed : -1, id,
                        "android:id/button1".equals(id) && longerTimeout(node.getText()));
            }
            if (nodes.size() > listed) around.list(place, listed);
            if (node.isScrollable()) clip = new Rect(box);
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i, PREFETCH);
            // A missing child could be a private field, so don't guess.
            require(child != null, "The screen is changing");
            visit(child, container, depth + 1, clip);
        }
        around.leave();
        add("end"); // Two different trees can't produce the same sequence.
    }

    /** Lists a node if it is useful to the model. Returns the container for its children. */
    private int emit(AccessibilityNodeInfo node, String print, int container, Rect box)
            throws JSONException {
        String text = node.isShowingHintText() ? "" : text(node.getText());
        String label = text(node.getContentDescription());
        String hint = hint(node);
        String error = text(node.getError());
        String value = value(node);
        JSONArray actions = new JSONArray();
        if (!hiddenCenter(node)) {
            for (String action : ACTIONS) {
                if ((chatApps != null
                                || !(action.equals("imeEnter")
                                        || action.equals("select")
                                        || action.equals("insert")))
                        && actionId(node, action) != 0) actions.put(action);
            }
        }
        if (themeOnly) {
            JSONObject view = ThemeScope.describe(node, actions);
            if (view == null) return container;
            require(nodes.size() < MAX_NODES, "Settings list too long");
            int index = nodes.size();
            list.put(view.put("id", index));
            nodes.add(node);
            prints.add(print);
            return index;
        }
        JSONArray state = new JSONArray();
        if (node.isCheckable()) state.put(node.isChecked() ? "checked" : "unchecked");
        if (node.isSelected()) state.put("selected");
        if (node.isFocused()) state.put("focused");
        if (!node.isEnabled()) state.put("disabled");
        if (node.isEditable()) state.put("editable");
        if ((text + label + hint + error + value).isEmpty()
                && actions.length() == 0
                && !node.isCheckable()
                && !node.isEditable()) {
            return container;
        }
        if (nodes.size() >= MAX_NODES) {
            missingNodes = true;
            // What is written in a field is the user's own.
            said.miss(node.isEditable() ? "" : text, label, hint, error);
            return container;
        }
        int id = nodes.size();
        JSONObject json = new JSONObject().put("id", id);
        if (container >= 0) json.put("in", container);
        json.put("role", role(node));
        if (chatApps != null && node.isEditable()) putEditable(json, text);
        else if (node.isEditable()) said.written(json, text);
        else said.put(json, "text", text);
        if (!label.equals(text)) said.put(json, "label", label);
        said.put(json, "hint", hint);
        said.put(json, "error", error);
        said.put(json, "value", value);
        if (node.isEditable()) {
            json.put("input", Fields.kind(node.getInputType()));
            if (chatApps != null) {
                json.put("length", text.length());
                // Dragging a selection backwards can report its end first.
                int from = Math.min(node.getTextSelectionStart(), node.getTextSelectionEnd());
                int to = Math.max(node.getTextSelectionStart(), node.getTextSelectionEnd());
                if (from >= 0) json.put("selection", new JSONArray().put(from).put(to));
                if (node.isMultiLine()) json.put("multiline", true);
            }
        }
        if (state.length() > 0) json.put("state", state);
        if (actions.length() > 0) json.put("actions", actions);
        json.put(
                "box",
                new JSONArray()
                        .put((box.left - bounds.left) * 1000 / bounds.width())
                        .put((box.top - bounds.top) * 1000 / bounds.height())
                        .put(ceil((box.right - bounds.left) * 1000, bounds.width()))
                        .put(ceil((box.bottom - bounds.top) * 1000, bounds.height())));
        list.put(json);
        nodes.add(node);
        prints.add(print);
        return id;
    }

    // The final synchronous call is posted to the main queue only after
    // expensive traversal and refresh. A queued Stop wins over a pending input.
    BooleanSupplier prepare(String action, int node, String text, int start, int end) {
        try {
            Observation now =
                    new Observation(service, packageName, chatApps, false, null, AppTasks.NONE);
            if (!now.revision.equals(revision)
                    || node < 0
                    || node >= now.nodes.size()
                    || now.underShortcut(node)) {
                return null;
            }
            if (themeOnly && !control(node).toString().equals(now.control(node).toString()))
                return null;
            AccessibilityNodeInfo target = now.nodes.get(node);
            // The rest of the window was read after this node.
            if (!target.refresh()
                    || !target.isVisibleToUser()
                    || isSensitive(target)
                    || !print(target).equals(now.prints.get(node))) {
                return null;
            }
            int id = actionId(target, action);
            if (id == 0) return null;
            Bundle arguments = new Bundle();
            if (action.equals("select")) {
                if (!Fields.range(content(target), start, end)) return null;
                // Android reports failure when asked for the selection it already has.
                if (target.getTextSelectionStart() == start && target.getTextSelectionEnd() == end)
                    return () -> true;
                arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
                arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end);
                return () -> target.performAction(id, arguments);
            }
            if (!action.equals("type") && !action.equals("insert"))
                return () -> target.performAction(id);
            if (text == null || text.length() > MAX_INPUT || !Fields.input(text)) return null;
            String current = content(target);
            int cursor = -1;
            if (action.equals("insert")) {
                int from = target.getTextSelectionStart(), to = target.getTextSelectionEnd();
                int left = Math.min(from, to), right = Math.max(from, to);
                if (!Fields.range(current, left, right)) return null;
                cursor = left + text.length();
                text = current.substring(0, left) + text + current.substring(right);
            }
            int max = target.getMaxTextLength();
            if ((max > 0 && text.length() > max)
                    || text.length() > MAX_TEXT
                    || (text.indexOf('\n') >= 0 && !target.isMultiLine())) return null;
            arguments.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (cursor < 0) return () -> target.performAction(id, arguments);
            String result = text;
            int after = cursor;
            return () -> {
                if (!target.performAction(id, arguments)) return false;
                // The edit is done. A failure here must not look like a failed edit, or it could
                // be repeated. The next observation shows where the cursor really is.
                try {
                    moveCursor(target, current, result, after);
                } catch (RuntimeException ignored) {
                    // The text was still entered.
                }
                return true;
            };
        } catch (JSONException | NoSuchAlgorithmException | RuntimeException e) {
            return null;
        }
    }

    /** Setting text moves the cursor to the end, so put it back after the inserted part. */
    private static void moveCursor(
            AccessibilityNodeInfo node, String before, String result, int cursor) {
        if (!node.refresh() || isSensitive(node)) return;
        String now = content(node);
        // Web views apply actions in order but later. Any other text was reformatted by the app.
        if (!now.equals(result) && !now.equals(before)) return;
        if (now.equals(result)
                && node.getTextSelectionStart() == cursor
                && node.getTextSelectionEnd() == cursor) return;
        Bundle arguments = new Bundle();
        arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
        arguments.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments);
    }

    private static String content(AccessibilityNodeInfo node) {
        return node.isShowingHintText() ? "" : text(node.getText());
    }

    /** Keeps every offset valid for select. Only the end of a very long text is left out. */
    private void putEditable(JSONObject json, String value) throws JSONException {
        String shown = Fields.editable(value, editableLeft);
        editableLeft -= shown.length();
        if (!shown.isEmpty()) json.put("text", shown);
        if (shown.length() < value.length()) {
            said.truncated = true;
            json.put("textTruncated", true);
        }
    }

    JSONObject control(int id) {
        return list.optJSONObject(id);
    }

    boolean themeVisible(boolean desired) {
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = control(i);
            if ("switch".equals(item.optString("role"))
                    && (desired ? "checked" : "unchecked")
                            .equals(item.optJSONArray("state").optString(0))) return true;
        }
        return false;
    }

    boolean focused() {
        for (AccessibilityWindowInfo window : service.getWindows()) {
            if (window.isFocused()) return window.getId() == windowId && window.isActive();
        }
        return false;
    }

    boolean shows(String field, String value) {
        if (value.isEmpty()) return false;
        for (AccessibilityNodeInfo node : nodes) {
            if ((packageName + ":id/" + field).equals(node.getViewIdResourceName())
                    && !node.isShowingHintText()
                    && value.contentEquals(text(node.getText()))) return true;
        }
        return false;
    }

    private static boolean plainDraft(AccessibilityNodeInfo node) {
        // A styled hint is not part of the editable content.
        return node.isShowingHintText() || DraftFormatting.plain(node.getText());
    }

    /** A single visible, writable plain text field. Ambiguous forms need the user. */
    int draftField() {
        if (missingNodes || editableCount != 1) return -1;
        int found = -1;
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo node = nodes.get(i);
            if (!node.isEditable()) continue;
            if (found != -1
                    || hiddenCenter(node)
                    || !node.isFocused()
                    || !plainDraft(node)
                    || !Fields.draft(
                            node.getInputType(),
                            node.isMultiLine(),
                            hint(node),
                            text(node.getViewIdResourceName()),
                            text(node.getContentDescription()),
                            labelledBy(node))
                    || actionId(node, "type") == 0) return -1;
            found = i;
        }
        return found;
    }

    /**
     * Bind the original conversation without retaining a screenshot, text or node between turns.
     * Keyboard insets, focus transitions and caret positions may change under the reply card.
     */
    byte[] draftIdentity() {
        return draftIdentity(null);
    }

    byte[] draftIdentity(String replacement) {
        int index = draftField();
        if (index < 0) return null;
        try {
            MessageDigest identity = MessageDigest.getInstance("SHA-256");
            update(
                    identity,
                    packageName,
                    Integer.toString(windowId),
                    Integer.toString(taskId),
                    screen.optString("title"),
                    Integer.toString(nodes.get(index).hashCode()));
            AccessibilityNodeInfo editor = nodes.get(index);
            update(
                    identity,
                    text(editor.getViewIdResourceName()),
                    text(editor.getClassName()),
                    replacement == null ? content(editor) : replacement);
            // A counter, accessory button or the number of rows above the keyboard can change.
            // Bind to a stable conversation header, never merely to a toolbar or the input itself.
            int recipient = draftRecipient();
            if (recipient < 0) return null;
            AccessibilityNodeInfo header = nodes.get(recipient);
            update(identity, text(header.getViewIdResourceName()), content(header));
            return identity.digest();
        } catch (NoSuchAlgorithmException unavailable) {
            return null;
        }
    }

    private int draftRecipient() {
        int found = -1;
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo node = nodes.get(i);
            // A chat title may open a profile when tapped.
            if (node.isEditable()
                    || node.isCheckable()
                    || !Fields.conversation(text(node.getViewIdResourceName()), content(node)))
                continue;
            if (found >= 0) return -1;
            found = i;
        }
        return found;
    }

    /** Last local check before dispatch. Never redirect a pending edit to a replacement node. */
    boolean draftStillFocused() {
        int index = draftField();
        int recipient = draftRecipient();
        if (index < 0 || recipient < 0 || !focused()) return false;
        AccessibilityNodeInfo header = nodes.get(recipient);
        if (!header.refresh()
                || !header.isVisibleToUser()
                || isSensitive(header)
                || !print(header).equals(prints.get(recipient))) return false;
        AccessibilityNodeInfo field = nodes.get(index);
        return field.refresh()
                && field.isVisibleToUser()
                && field.isFocused()
                && !isSensitive(field)
                // The text fingerprint does not include styles added since inspection.
                && plainDraft(field)
                && print(field).equals(prints.get(index));
    }

    boolean sameDraftField(Observation before) {
        int index = draftField(), original = before.draftField();
        return index >= 0
                && original >= 0
                && windowId == before.windowId
                && taskId == before.taskId
                && packageName.equals(before.packageName)
                && nodes.get(index).equals(before.nodes.get(original));
    }

    DraftEdit draftEdit() {
        int index = draftField();
        if (index < 0) return null;
        AccessibilityNodeInfo field = nodes.get(index);
        return DraftEdit.capture(
                content(field), field.getTextSelectionStart(), field.getTextSelectionEnd());
    }

    String draftText() {
        return content(nodes.get(draftField()));
    }

    boolean draftMatches(String value) {
        int index = draftField();
        return index >= 0 && content(nodes.get(index)).equals(value);
    }

    /** Whether an editable field holds this text, apart from phone or number formatting. */
    boolean entered(String value) {
        for (AccessibilityNodeInfo node : nodes) {
            if (node.isEditable()
                    && !node.isShowingHintText()
                    && Fields.entered(value, text(node.getText()), node.getInputType()))
                return true;
        }
        return false;
    }

    /**
     * Whether a touch at this screen position would miss the app: outside its window, or on a
     * system bar, the keyboard or this service's overlay.
     */
    boolean covered(int x, int y, int x2, int y2) {
        int steps = Math.max(1, Math.max(Math.abs(x2 - x), Math.abs(y2 - y)));
        for (int i = 0; i <= steps; i++) {
            int px = x + (x2 - x) * i / steps, py = y + (y2 - y) * i / steps;
            if (!bounds.contains(px, py) || bars.contains(px, py) || overlay.contains(px, py))
                return true;
        }
        return false;
    }

    /**
     * Takes a screenshot of this window only. System bars and the keyboard are painted gray because
     * the window's own pixels below them can't be touched.
     *
     * @param callback called once on the main thread with a base64 PNG, or null if the window is
     *     protected, no longer has this {@link #revision} or can't be captured
     */
    void capture(AccessibilityService service, Consumer<String> callback) {
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean done = new AtomicBoolean();
        Consumer<String> once =
                png -> {
                    if (done.compareAndSet(false, true)) callback.accept(png);
                };
        // Android sends no result if the app never answers.
        main.postDelayed(() -> once.accept(null), CAPTURE_MS);
        main.post(() -> capture(service, main, png -> main.post(() -> once.accept(png)), true));
    }

    private void capture(
            AccessibilityService service, Handler main, Consumer<String> result, boolean retry) {
        try {
            service.takeScreenshotOfWindow(
                    windowId,
                    command -> new Thread(command, "observation-capture").start(),
                    new AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                            String png = null;
                            try {
                                png = encode(screenshot);
                                // The image must match the nodes the model gets.
                                if (png != null
                                        && !read(
                                                        service,
                                                        packageName,
                                                        chatApps,
                                                        false,
                                                        null,
                                                        AppTasks.NONE)
                                                .revision
                                                .equals(revision)) {
                                    png = null;
                                }
                            } catch (RuntimeException | OutOfMemoryError e) {
                                png = null;
                            }
                            result.accept(png);
                        }

                        @Override
                        public void onFailure(int error) {
                            if (retry
                                    && error
                                            == AccessibilityService
                                                    .ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                                main.postDelayed(
                                        () -> capture(service, main, result, false), RETRY_MS);
                            } else {
                                result.accept(null);
                            }
                        }
                    });
        } catch (RuntimeException e) {
            result.accept(null);
        }
    }

    private String encode(AccessibilityService.ScreenshotResult screenshot) {
        Bitmap image;
        try (HardwareBuffer buffer = screenshot.getHardwareBuffer()) {
            if ((buffer.getUsage() & HardwareBuffer.USAGE_PROTECTED_CONTENT) != 0) return null;
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.getColorSpace());
            if (hardware == null) return null;
            image = hardware.copy(Bitmap.Config.ARGB_8888, false);
            hardware.recycle();
        }
        if (image == null) return null;
        int width = image.getWidth();
        int height = image.getHeight();
        // Android adds equal surface insets on all four sides of elevated dialogs.
        // Window screenshots include this shadow. Accessibility coordinates exclude it.
        int margin = width - bounds.width();
        if (chatApps != null
                && margin > 0
                && margin == height - bounds.height()
                && margin % 2 == 0) {
            width = bounds.width();
            height = bounds.height();
            image = Bitmap.createBitmap(image, margin / 2, margin / 2, width, height);
        }
        // A different shape means the pixels don't line up with the node positions.
        if (Math.abs((double) width * bounds.height() / bounds.width() - height) > 2) return null;
        double scale = Math.min(1, (double) MAX_IMAGE_SIDE / Math.max(width, height));
        width = Math.max(1, (int) Math.round(width * scale));
        height = Math.max(1, (int) Math.round(height * scale));
        // Halving first keeps small text readable. A single large step skips pixels.
        while (image.getWidth() >= width * 2 && image.getHeight() >= height * 2) {
            image =
                    Bitmap.createScaledBitmap(
                            image, image.getWidth() / 2, image.getHeight() / 2, true);
        }
        // This bitmap is sRGB, so the PNG needs no color profile.
        Bitmap flat = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(flat);
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(
                image, null, new Rect(0, 0, width, height), new Paint(Paint.FILTER_BITMAP_FLAG));
        // Android blacks out protected layers inside an unprotected window.
        int[] pixels = new int[width * height];
        flat.getPixels(pixels, 0, width, 0, 0, width, height);
        int first = pixels[0];
        if (Arrays.stream(pixels).allMatch(pixel -> pixel == first)) return null;

        canvas.scale((float) width / bounds.width(), (float) height / bounds.height());
        canvas.translate(-bounds.left, -bounds.top);
        Paint gray = new Paint();
        gray.setColor(Color.GRAY);
        canvas.drawPath(bars.getBoundaryPath(), gray);
        if (chatApps != null) {
            canvas.drawPath(overlay.getBoundaryPath(), gray);
            flat.getPixels(pixels, 0, width, 0, 0, width, height);
            frame = new GestureFrame(width, height, pixels);
        }
        flat.setHasAlpha(false);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!flat.compress(Bitmap.CompressFormat.PNG, 100, out)) return null;
        return Base64.encodeToString(withoutMetadata(out.toByteArray()), Base64.NO_WRAP);
    }

    /** Keeps the signature and the chunks needed to decode the pixels. */
    private static byte[] withoutMetadata(byte[] png) {
        ByteBuffer in = ByteBuffer.wrap(png);
        ByteArrayOutputStream out = new ByteArrayOutputStream(png.length);
        out.write(png, 0, 8);
        for (int at = 8; at < png.length; ) {
            // Length, type, data, and checksum. A lowercase first letter means optional.
            int size = Math.addExact(in.getInt(at), 12);
            if (size < 12 || size > png.length - at) {
                throw new IllegalArgumentException("Malformed PNG");
            }
            if ((in.getInt(at + 4) & 0x20000000) == 0) out.write(png, at, size);
            at += size;
        }
        return out.toByteArray();
    }

    /** Returns the accessibility action for one of {@link #ACTIONS}, or 0 if not available. */
    private static int actionId(AccessibilityNodeInfo node, String action) {
        if (!node.isEnabled()) return 0;
        switch (action) {
            case "tap":
                return available(node, AccessibilityAction.ACTION_CLICK);
            case "longPress":
                return available(node, AccessibilityAction.ACTION_LONG_CLICK);
            case "select":
                return node.isEditable()
                        ? available(node, AccessibilityAction.ACTION_SET_SELECTION)
                        : 0;
            case "insert":
                return node.isEditable() && node.getTextSelectionStart() >= 0
                        ? available(node, AccessibilityAction.ACTION_SET_TEXT)
                        : 0;
            case "imeEnter":
                return node.isEditable() && node.isFocused()
                        ? available(node, AccessibilityAction.ACTION_IME_ENTER)
                        : 0;
            case "type":
                return node.isEditable() ? available(node, AccessibilityAction.ACTION_SET_TEXT) : 0;
            case "scrollDown":
                return scroll(
                        node,
                        AccessibilityAction.ACTION_SCROLL_DOWN,
                        AccessibilityAction.ACTION_SCROLL_FORWARD);
            case "scrollUp":
                return scroll(
                        node,
                        AccessibilityAction.ACTION_SCROLL_UP,
                        AccessibilityAction.ACTION_SCROLL_BACKWARD);
            default:
                return 0;
        }
    }

    private static int scroll(
            AccessibilityNodeInfo node, AccessibilityAction exact, AccessibilityAction generic) {
        int id = available(node, exact);
        if (id != 0) return id;
        // The generic actions also move sliders and turn pages sideways.
        String role = role(node);
        if (node.getRangeInfo() != null
                || role.contains("pager")
                || role.contains("horizontal")
                || available(node, AccessibilityAction.ACTION_SCROLL_LEFT) != 0
                || available(node, AccessibilityAction.ACTION_SCROLL_RIGHT) != 0) {
            return 0;
        }
        return available(node, generic);
    }

    private static int available(AccessibilityNodeInfo node, AccessibilityAction action) {
        return node.getActionList().contains(action) ? action.getId() : 0;
    }

    private static boolean isSensitive(AccessibilityNodeInfo node) {
        if (node.isPassword() || node.isAccessibilityDataSensitive()) return true;
        if (!node.isEditable()) return false;
        if (Fields.password(node.getInputType())) return true;
        String id = text(node.getViewIdResourceName());
        return Fields.credential(
                id.substring(id.indexOf('/') + 1),
                text(node.getHintText()),
                text(node.getContentDescription()),
                labelledBy(node));
    }

    private static String labelledBy(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo label = node.getLabeledBy();
        return label == null ? "" : text(label.getText());
    }

    /** What an input field is for. Apps often name it only through a label or view ID. */
    private static String hint(AccessibilityNodeInfo node) {
        if (!node.isEditable()) return text(node.getHintText());
        return Fields.hint(
                text(node.getHintText()),
                text(node.getContentDescription()),
                labelledBy(node),
                text(node.getViewIdResourceName()),
                node.getInputType());
    }

    /** Everything about one node that must not change before acting on it. */
    private static String print(AccessibilityNodeInfo node) {
        StringBuilder actions = new StringBuilder();
        for (String action : ACTIONS) actions.append(actionId(node, action)).append(' ');
        return new JSONArray(
                        Arrays.asList(
                                text(node.getClassName()),
                                text(node.getViewIdResourceName()),
                                text(node.getText()),
                                text(node.getContentDescription()),
                                hint(node),
                                node.getInputType(),
                                text(node.getError()),
                                value(node),
                                position(node).flattenToString(),
                                actions.toString(),
                                node.isShowingHintText(),
                                node.isCheckable(),
                                node.isChecked(),
                                node.isSelected(),
                                node.getTextSelectionStart(),
                                node.getTextSelectionEnd(),
                                node.isFocused(),
                                node.isEnabled(),
                                node.isEditable()))
                .toString();
    }

    /** What a node says and is, without what typing elsewhere can change, such as its place. */
    private static String describe(AccessibilityNodeInfo node) {
        return new JSONArray(
                        Arrays.asList(
                                text(node.getClassName()),
                                text(node.getViewIdResourceName()),
                                text(node.getText()),
                                text(node.getContentDescription()),
                                hint(node),
                                node.getInputType(),
                                text(node.getError()),
                                value(node),
                                node.isShowingHintText(),
                                node.isCheckable(),
                                node.isChecked(),
                                node.isSelected(),
                                node.isEditable()))
                .toString();
    }

    private static Rect position(AccessibilityNodeInfo node) {
        Rect result = new Rect();
        node.getBoundsInScreen(result);
        return result;
    }

    private static String value(AccessibilityNodeInfo node) {
        String state = text(node.getStateDescription());
        RangeInfo range = node.getRangeInfo();
        if (!state.isEmpty() || range == null) return state;
        return range.getCurrent() + " of " + range.getMin() + " to " + range.getMax();
    }

    private static String role(AccessibilityNodeInfo node) {
        String name = text(node.getClassName());
        name = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return name.matches("[a-z0-9_$]{1,40}") ? name : "view";
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString();
    }

    private static int ceil(int value, int divisor) {
        return (value + divisor - 1) / divisor;
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private void add(String... values) {
        update(digest, values);
    }

    private static void update(MessageDigest digest, String... values) {
        for (String value : values) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            digest.update(bytes);
        }
    }
}
