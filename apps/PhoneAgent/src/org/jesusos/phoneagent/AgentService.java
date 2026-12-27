package org.jesusos.phoneagent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Android owns execution. Every callback, including Stop, commits on the main thread. */
public final class AgentService extends AccessibilityService {
    private static AgentService service;
    private static String result = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private Run active;
    private GuestEndpoint endpoint;
    private View bar;

    static boolean connected() {
        return service != null;
    }

    static boolean running() {
        return connected() && service.active != null;
    }

    static String outcome() {
        return result;
    }

    static void start(MainActivity owner, String task) {
        if (running() || !connected() || !owner.hasWindowFocus() || !Access.enabled(owner)) return;
        service.dismiss();
        Run run = service.new Run(owner, task);
        service.active = run;
        Decisions.begin();
        owner.refresh();
        run.begin();
    }

    static void leftStart(MainActivity activity) {
        if (running() && service.active.owner == activity) stop();
    }

    static void stop() {
        if (running()) service.active.end("stopped", "Stopped. You have control.");
    }

    @Override
    protected void onServiceConnected() {
        service = this;
        if (endpoint == null) endpoint = new GuestEndpoint(this);
    }

    @Override
    public void onInterrupt() {
        if (active != null) active.end("interrupted", "Android interrupted Phone Use.");
    }

    @Override
    public void onDestroy() {
        if (service == this) {
            stop();
            service = null;
        }
        dismiss();
        reader.shutdownNow();
        if (endpoint != null) endpoint.close();
        super.onDestroy();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) stop();
        return false;
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (active != null) active.end("configuration", "Display changed. Stopped.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        Run run = active;
        if (run == null
                || run.bound == null
                || event.getEventType() != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.isFocused() && window.getId() != run.bound.windowId) {
                run.end("stale", "Window changed. No further actions.");
                return;
            }
        }
    }

    private void dismiss() {
        if (bar != null) {
            getSystemService(WindowManager.class).removeViewImmediate(bar);
            bar = null;
        }
    }

    private final class Run {
        private static final int LIMIT = 16;
        private final long deadline = SystemClock.elapsedRealtime() + 300000;
        private final String task;
        private final Map<String, String> apps = Access.apps(AgentService.this);
        private MainActivity owner;
        private String target, previousRevision, previousImage;
        private String last = "", typed = "";
        private boolean gesture;
        private long clickAt;
        private boolean inputConfirmed;
        private int steps, failures;
        private Observation bound;
        private TextView progress;
        private Button stop;

        Run(MainActivity owner, String task) {
            this.owner = owner;
            this.task = task;
        }

        void begin() {
            bar = LayoutInflater.from(AgentService.this).inflate(R.layout.progress, null);
            progress = bar.findViewById(R.id.progress);
            stop = bar.findViewById(R.id.stop);
            stop.setOnClickListener(v -> stop());
            stop.setOnTouchListener(
                    (v, event) -> {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) stop();
                        return true;
                    });
            bar.setOnTouchListener(
                    (v, e) -> {
                        if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                                || e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            // MotionEventInjector uses a virtual touchscreen (-1) for our own
                            // gesture.
                            // AccessibilityInteractionController also notifies overlays of a
                            // semantic click with a device-zero, unknown-tool OUTSIDE event.
                            boolean ownClick =
                                    e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                                            && e.getDeviceId() == 0
                                            && e.getToolType(0) == MotionEvent.TOOL_TYPE_UNKNOWN
                                            && clickAt != 0
                                            && e.getEventTime() >= clickAt
                                            && e.getEventTime() - clickAt < 500;
                            if (ownClick) clickAt = 0;
                            if (active == this && !ownClick && !(gesture && e.getDeviceId() == -1))
                                end("touch", "You have control.");
                            else if (active == null) dismiss();
                        }
                        return false;
                    });
            LayoutParams p =
                    new LayoutParams(
                            LayoutParams.MATCH_PARENT,
                            LayoutParams.WRAP_CONTENT,
                            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                            LayoutParams.FLAG_NOT_FOCUSABLE
                                    | LayoutParams.FLAG_NOT_TOUCH_MODAL
                                    | LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                                    | LayoutParams.FLAG_KEEP_SCREEN_ON
                                    | LayoutParams.FLAG_SECURE,
                            PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.BOTTOM;
            p.setTitle("Phone Use");
            getSystemService(WindowManager.class).addView(bar, p);
            main.postDelayed(() -> end("timeout", "Time limit reached."), 300000);
            progress.setText("Phone Use · Choosing an app");
            bar.post(
                    () -> {
                        if (live()) ask(null, "");
                    });
        }

        private boolean live() {
            if (active != this) return false;
            if (SystemClock.elapsedRealtime() >= deadline
                    || !Access.enabled(AgentService.this)
                    || bar == null
                    || !bar.isAttachedToWindow()
                    || !bar.isShown()
                    || (owner != null && !owner.hasWindowFocus())
                    || (target != null && !Access.apps(AgentService.this).containsKey(target))) {
                end("unavailable", "Phone Use paused. Check the screen and start again.");
                return false;
            }
            return true;
        }

        void end(String state, String message) {
            if (active != this) return;
            active = null;
            bound = null;
            previousImage = null;
            Decisions.clear(state);
            result = message;
            if (owner != null) owner.refresh();
            owner = null;
            progress.setText(message);
            stop.setOnTouchListener(null);
            stop.setText("Close");
            stop.setOnClickListener(v -> dismiss());
            View finished = bar;
            main.postDelayed(
                    () -> {
                        if (bar == finished) dismiss();
                    },
                    9000);
        }

        private void read(BiConsumer<Observation, String> callback) {
            if (!live()) return;
            reader.execute(
                    () -> {
                        try {
                            Observation screen = Observation.read(AgentService.this, target);
                            main.post(
                                    () -> {
                                        if (!live()) return;
                                        screen.capture(
                                                AgentService.this,
                                                png -> {
                                                    if (!live()) return;
                                                    if (png == null)
                                                        end(
                                                                "protected",
                                                                "Window protected or changed."
                                                                        + " Stopped.");
                                                    else callback.accept(screen, png);
                                                });
                                    });
                        } catch (IllegalStateException unsafe) {
                            main.post(() -> end("window", unsafe.getMessage()));
                        }
                    });
        }

        private void ask(Observation screen, String png) {
            if (screen != null && previousRevision != null) {
                boolean changed =
                        !screen.revision.equals(previousRevision) || !png.equals(previousImage);
                if ("type".equals(last) && !visible(screen, typed, true)) {
                    end("unverified", "Could not verify the text.");
                    return;
                }
                failures = changed ? 0 : failures + 1;
                if (failures >= 2) {
                    end("stuck", "No progress after two attempts.");
                    return;
                }
            }
            if (steps >= LIMIT) {
                end("limit", "Step limit reached.");
                return;
            }
            bound = screen;
            previousRevision = screen == null ? null : screen.revision;
            previousImage = png;
            if (screen != null)
                progress.setText(
                        "Step "
                                + steps
                                + " · "
                                + describe(last)
                                + (failures == 0 ? " · Checking" : " · No change"));
            try {
                JSONObject payload =
                        new JSONObject()
                                .put("task", task)
                                .put("apps", new JSONObject(apps))
                                .put("step", ++steps)
                                .put("last", last)
                                .put("unchanged", failures > 0)
                                .put("screen", screen == null ? JSONObject.NULL : screen.screen)
                                .put("png", png);
                Decisions.offer(payload, this::reply);
            } catch (JSONException e) {
                end("invalid", "Could not prepare the observation.");
            }
        }

        private void reply(JSONObject decision) {
            if (!live()) return;
            if (decision == null) {
                end("offline", "Model unavailable. Stopped.");
                return;
            }
            String action = decision.optString("action");
            if ("stop".equals(action)) {
                end("declined", "Could not safely complete this task.");
                return;
            }
            if (owner != null) {
                String app = decision.optString("app");
                if (!"launch".equals(action)
                        || decision.length() != 2
                        || !apps.containsKey(app)
                        || !Access.apps(owner).containsKey(app)) {
                    invalid();
                    return;
                }
                Intent launch = getPackageManager().getLaunchIntentForPackage(app);
                if (launch == null || !app.equals(launch.getComponent().getPackageName())) {
                    invalid();
                    return;
                }
                progress.setText("Opening " + apps.get(app));
                target = app;
                MainActivity start = owner;
                owner = null;
                last = "launch";
                try {
                    start.startActivity(launch);
                    main.postDelayed(() -> read(this::ask), 1400);
                } catch (RuntimeException failed) {
                    end("window", "Could not open the app.");
                }
                return;
            }
            read(
                    (now, png) -> {
                        if (bound == null
                                || !now.revision.equals(bound.revision)
                                || (isGesture(action) && !png.equals(previousImage))) {
                            end("stale", "Screen changed. No further actions.");
                            return;
                        }
                        if (!now.focused()) {
                            end("stale", "Window changed.");
                            return;
                        }
                        try {
                            apply(now, decision, action);
                        } catch (JSONException | RuntimeException rejected) {
                            invalid();
                        }
                    });
        }

        // Phone Practice is the only writable app. If the request names a
        // destination code, never type on a near-match or a different detail page.
        private boolean destinationMatches(Observation now) {
            Matcher number = Pattern.compile("(?i)\\bcode\\s*[:#]?\\s*([0-9]{5})\\b").matcher(task);
            while (number.find()) if (!now.shows("code", number.group(1))) return false;
            return true;
        }

        private boolean visible(Observation now, String value, boolean editable) {
            if (value.isBlank()) return false;
            JSONArray nodes = now.screen.optJSONArray("nodes");
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject node = nodes.optJSONObject(i);
                if (editable && !node.optString("state").contains("\"editable\"")) continue;
                if (value.equals(node.optString("text"))
                        || (!editable && value.equals(node.optString("label")))) return true;
            }
            return false;
        }

        private void apply(Observation now, JSONObject d, String action) throws JSONException {
            if (!live()) return;
            last = action;
            progress.setText("Step " + steps + " · " + describe(action));
            switch (action) {
                case "done":
                    String evidence = d.getString("evidence");
                    if (d.length() != 2
                            || evidence.length() > 160
                            || !visible(now, evidence, false)
                            || (Access.CALCULATOR.equals(target)
                                    && (!inputConfirmed
                                            || !(now.shows("result", evidence)
                                                    || now.shows("formula", evidence))))
                            || (!typed.isEmpty()
                                    && (!typed.equals(evidence)
                                            || !destinationMatches(now)
                                            || !now.shows("note", typed)))) {
                        end("unverified", "Could not verify the result.");
                    } else end("done", "On screen · " + evidence);
                    return;
                case "home":
                    bound = null;
                    if (d.length() != 1 || !performGlobalAction(GLOBAL_ACTION_HOME)) {
                        invalid();
                        return;
                    }
                    main.postDelayed(() -> verifyHome(), 1100);
                    return;
                case "back":
                    bound = null;
                    if (d.length() != 1 || !performGlobalAction(GLOBAL_ACTION_BACK)) {
                        invalid();
                        return;
                    }
                    break;
                case "tapAt":
                case "swipe":
                    gesture(now, d);
                    return;
                case "type":
                case "scrollDown":
                case "scrollUp":
                case "tap":
                case "longPress":
                    if ("type".equals(action)) {
                        typed = d.getString("text");
                        if (typed.isBlank()
                                || typed.length() > 160
                                || !task.contains(typed)
                                || !destinationMatches(now)
                                || !Access.PRACTICE.equals(target)) {
                            invalid();
                            return;
                        }
                    }
                    if (d.length() != ("type".equals(action) ? 3 : 2)
                            || !(d.opt("node") instanceof Integer)) {
                        invalid();
                        return;
                    }
                    prepare(now, action, d.getInt("node"));
                    return;
                default:
                    invalid();
                    return;
            }
            settle();
        }

        private void prepare(Observation now, String action, int node) {
            reader.execute(
                    () -> {
                        BooleanSupplier commit = now.prepare(action, node, typed);
                        main.post(() -> commit(now, action, commit));
                    });
        }

        private void commit(Observation now, String action, BooleanSupplier commit) {
            if (!live()) return;
            if (commit == null || !now.focused()) {
                end("stale", "Screen changed. No further actions.");
                return;
            }
            bound = null;
            if (action.equals("tap") || action.equals("longPress"))
                clickAt = SystemClock.uptimeMillis();
            try {
                if (!commit.getAsBoolean()) {
                    end("unverified", "The control did not confirm the" + " action.");
                    return;
                }
                inputConfirmed = true;
                settle();
            } catch (RuntimeException denied) {
                invalid();
            }
        }

        private void verifyHome() {
            if (!live()) return;
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.ComponentName launcher = home.resolveActivity(getPackageManager());
            android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
            if (launcher != null
                    && root != null
                    && launcher.getPackageName().equals(root.getPackageName()))
                end("home", "Returned Home. Task ended.");
            else end("unverified", "Could not verify Home.");
        }

        private void settle() {
            // Let the scroll animation and its fading thumb finish before binding pixels.
            main.postDelayed(
                    () -> read(this::ask),
                    last.startsWith("scroll") || last.equals("swipe") ? 1750 : 950);
        }

        private void invalid() {
            end("invalid", "Action unavailable. Stopped.");
        }

        private boolean isGesture(String action) {
            return action.equals("tapAt") || action.equals("swipe");
        }

        private void gesture(Observation now, JSONObject d) throws JSONException {
            boolean swipe = "swipe".equals(last);
            if (!Access.PRACTICE.equals(target) || d.length() != (swipe ? 5 : 3)) {
                invalid();
                return;
            }
            Rect b = now.bounds;
            int x = point(d, "x", b.left, b.width()), y = point(d, "y", b.top, b.height());
            int x2 = swipe ? point(d, "x2", b.left, b.width()) : x;
            int y2 = swipe ? point(d, "y2", b.top, b.height()) : y;
            if (now.covered(x, y) || now.covered(x2, y2) || !now.focused()) {
                invalid();
                return;
            }
            Path path = new Path();
            path.moveTo(x, y);
            if (swipe) path.lineTo(x2, y2);
            GestureDescription stroke =
                    new GestureDescription.Builder()
                            .addStroke(
                                    new GestureDescription.StrokeDescription(
                                            path, 0, swipe ? 350 : 80))
                            .build();
            // Like a semantic click, a gesture can open a different activity before
            // Android acknowledges completion. The next read must still be in this app.
            bound = null;
            gesture = true;
            if (!dispatchGesture(
                    stroke,
                    new GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription g) {
                            gesture = false;
                            if (live()) settle();
                        }

                        @Override
                        public void onCancelled(GestureDescription g) {
                            end("stopped", "Gesture interrupted.");
                        }
                    },
                    main)) invalid();
        }

        private int point(JSONObject d, String key, int start, int size) throws JSONException {
            int value = d.getInt(key);
            if (!(d.get(key) instanceof Integer) || value < 50 || value > 950)
                throw new IllegalArgumentException();
            return start + value * size / 1000;
        }

        private String describe(String action) {
            switch (action) {
                case "launch":
                    return apps.get(target);
                case "tap":
                case "tapAt":
                    return "Tap";
                case "type":
                    return "Enter text";
                case "longPress":
                    return "Long press";
                case "scrollDown":
                    return "Scroll down";
                case "scrollUp":
                    return "Scroll up";
                case "swipe":
                    return "Swipe";
                case "back":
                    return "Go back";
                default:
                    return "Checking";
            }
        }
    }
}
