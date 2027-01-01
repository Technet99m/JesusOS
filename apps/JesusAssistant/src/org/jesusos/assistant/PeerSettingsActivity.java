package org.jesusos.assistant;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.ContentInfo;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Links this phone's T3 agents to one project on another T3 machine. Opening the screen only reads
 * the saved state. Every change needs a tap here on the unlocked phone. Pairing codes are never
 * saved, logged or put in a message.
 */
public final class PeerSettingsActivity extends Activity {
    private static final int NETWORK = 1;
    private static final String LAN = "android.permission.ACCESS_LOCAL_NETWORK";
    private static final long SLOW_MS = 20_000;
    private static final int MAX_PROJECTS = 100;
    private static final int MAX_NAME = 80;

    // Shared, so a screen opened during a change reads the state only after that change has ended.
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    private final Runnable slowly =
            () -> {
                slow = true;
                render();
            };
    private View root;
    private AlertDialog question;
    private boolean resumed, slow, networkHint;
    // The text for the running request, or 0.
    private int busy;
    private int notice;
    // Read by the worker, so a request whose screen has closed never starts.
    private volatile int ticket;
    // Null until the saved state was read.
    private Status state;
    private List<Project> projects;
    // Tells whether an unconfirmed change did happen, once the state is read again.
    private Predicate<Status> unconfirmed;

    /** Keeps a pairing code away from the clipboard, drag and drop, and text actions. */
    public static final class CodeField extends EditText {
        public CodeField(Context context, AttributeSet attributes) {
            super(context, attributes);
            setLongClickable(false);
        }

        @Override
        public boolean onTextContextMenuItem(int id) {
            return id == android.R.id.selectAll && super.onTextContextMenuItem(id);
        }

        @Override
        public ContentInfo onReceiveContent(ContentInfo content) {
            return null;
        }
    }

    private static final class Project {
        final String id, title;

        Project(String id, String title) {
            this.id = id;
            this.title = title;
        }
    }

    /** One checked answer. Names come from the other machine, so they are untrusted. */
    private static final class Status {
        final String environmentId, label, projectId, project;
        final boolean attachments, removing;

        /** What new chats there may do, or null if the service doesn't say. */
        final Boolean fullAccess;
        // Null unless this was a request for projects.
        final List<Project> projects;

        Status(JSONObject from, boolean lists) throws JSONException {
            environmentId = id(from, "environmentId");
            projectId = id(from, "projectId");
            label = name(from, "label");
            project = name(from, "project");
            attachments = from.optBoolean("attachments");
            removing = from.optBoolean("removing");
            String access = from.optString("access");
            fullAccess = access.isEmpty() ? null : (Boolean) access.equals("full-access");
            if (environmentId.isEmpty() && (!projectId.isEmpty() || attachments))
                throw new JSONException("state");
            // Every other answer has an empty list, which doesn't mean there are no projects.
            JSONArray list = lists ? from.getJSONArray("projects") : new JSONArray();
            projects = lists ? new ArrayList<>() : null;
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.getJSONObject(i);
                String id = id(item, "id");
                if (id.isEmpty()) throw new JSONException("project");
                projects.add(new Project(id, name(item, "title")));
            }
        }

        boolean linked() {
            return !environmentId.isEmpty();
        }

        private static String id(JSONObject from, String key) throws JSONException {
            String value = from.isNull(key) ? "" : from.getString(key);
            if (value.length() > 512) throw new JSONException(key);
            return value;
        }

        /** One short line, without characters that hide or reorder text. */
        private static String name(JSONObject from, String key) throws JSONException {
            String value = from.isNull(key) ? "" : from.getString(key);
            if (value.length() > 4096) value = value.substring(0, 4096);
            value = value.replaceAll("[\\p{C}\\p{Z}\\s]+", " ").trim();
            if (value.codePointCount(0, value.length()) <= MAX_NAME) return value;
            return value.substring(0, value.offsetByCodePoints(0, MAX_NAME)).trim() + "…";
        }
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        if (!eligible(this)) {
            finish();
            return;
        }
        setContentView(R.layout.peer_settings);
        root = findViewById(R.id.peer_root);
        fitSystemBars();
        findViewById(R.id.peer_back).setOnClickListener(view -> finish());
        on(findViewById(R.id.peer_retry), this::refresh);
        on(findViewById(R.id.peer_link), this::link);
        on(findViewById(R.id.peer_choose), this::loadProjects);
        on(findViewById(R.id.peer_files_allow), this::allowFiles);
        on(findViewById(R.id.peer_disconnect), this::askDisconnect);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (root == null || !eligible(this)) {
            finish();
            return;
        }
        resumed = true;
        refresh();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (question != null) question.dismiss();
        if (root != null) {
            clearCodes();
            if (!eligible(this)) forget();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        ticket++;
        if (root != null) {
            root.removeCallbacks(slowly);
            clearCodes();
        }
        super.onDestroy();
    }

    private static boolean eligible(Context context) {
        return RuntimeProduct.owner(context) && ScreenCapture.unlocked(context);
    }

    private boolean usable() {
        return resumed && busy == 0 && !isFinishing() && eligible(this);
    }

    private void refresh() {
        if (busy != 0) return;
        run(
                R.string.peer_checking,
                R.string.peer_status_failed,
                input("status"),
                null,
                any -> true);
    }

    private void link() {
        String origin = origin(field(R.id.peer_url).getText().toString());
        if (origin == null) {
            tell(R.string.peer_bad_url);
            return;
        }
        String code = code(R.id.peer_code);
        if (code == null || state == null || state.linked()) return;
        JSONObject input = input("link", "url", origin, "pairingCode", code);
        try {
            // Only this tap, right below the disclosure, approves.
            input.put("approve", true);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        run(
                R.string.peer_linking,
                R.string.peer_link_failed,
                input,
                URI.create(origin).getHost(),
                Status::linked);
    }

    private void loadProjects() {
        if (state == null || !state.linked()) return;
        String environment = state.environmentId;
        projects = null;
        run(
                R.string.peer_loading,
                R.string.peer_projects_failed,
                input("projects"),
                null,
                now -> now.environmentId.equals(environment) && now.projects != null);
    }

    private void select(String environment, String project) {
        if (state == null || !state.environmentId.equals(environment)) return;
        run(
                R.string.peer_selecting,
                R.string.peer_select_failed,
                input("select", "environmentId", environment, "projectId", project),
                null,
                now -> now.environmentId.equals(environment) && now.projectId.equals(project));
    }

    private void allowFiles() {
        if (state == null || !state.linked() || state.projectId.isEmpty()) return;
        String code = code(R.id.peer_files_code);
        if (code == null) return;
        String environment = state.environmentId;
        run(
                R.string.peer_adding_files,
                R.string.peer_files_failed,
                input("attachments", "environmentId", environment, "pairingCode", code),
                null,
                now -> now.environmentId.equals(environment) && now.attachments);
    }

    private void askDisconnect() {
        if (state == null || !state.linked() || question != null) return;
        String environment = state.environmentId;
        AlertDialog dialog =
                new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.peer_disconnect_title, named(state.label)))
                        .setMessage(R.string.peer_disconnect_message)
                        .setNegativeButton(R.string.peer_cancel, null)
                        .setPositiveButton(
                                R.string.peer_disconnect,
                                (view, which) -> {
                                    if (usable()) disconnect(environment);
                                })
                        .create();
        // A dialog is a separate window and doesn't inherit this.
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(gone -> question = null);
        question = dialog;
        dialog.show();
        refuseCovered(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
    }

    private void disconnect(String environment) {
        if (state == null || !state.environmentId.equals(environment)) return;
        run(
                R.string.peer_disconnecting,
                R.string.peer_unlink_failed,
                input("unlink", "environmentId", environment),
                null,
                now -> !now.linked());
    }

    /**
     * Runs one request off the main thread. An answer counts only if {@code confirmed} accepts it.
     * Otherwise the saved state is read again. Nothing is ever repeated without a tap.
     *
     * @param host the address to check for local network access, or null if it isn't known
     */
    private void run(
            int progress, int failure, JSONObject input, String host, Predicate<Status> confirmed) {
        boolean reading = progress == R.string.peer_checking;
        boolean lists = progress == R.string.peer_linking || progress == R.string.peer_loading;
        int mine = ++ticket;
        busy = progress;
        slow = false;
        if (!reading) {
            notice = 0;
            networkHint = false;
            unconfirmed = null;
            // Progress and problems are shown at the top.
            root.post(() -> root.scrollTo(0, 0));
        }
        root.removeCallbacks(slowly);
        root.postDelayed(slowly, SLOW_MS);
        render();
        Context app = getApplicationContext();
        WORKER.execute(
                () -> {
                    Status answer = null;
                    boolean needsNetwork = false;
                    try {
                        if (ticket == mine && eligible(app)) {
                            needsNetwork = host != null && networkOff(app) && local(host);
                            // The name lookup can take a while, so check again.
                            if (!needsNetwork && ticket == mine && eligible(app))
                                answer = new Status(PeerSettings.call(app, input), lists);
                        }
                    } catch (Exception hidden) {
                        // May hold the address or code, so it is neither shown nor logged.
                        answer = null;
                    } finally {
                        input.remove("pairingCode");
                    }
                    Status result = answer;
                    boolean blocked = needsNetwork;
                    runOnUiThread(
                            () -> {
                                if (ticket != mine || isDestroyed()) return;
                                busy = 0;
                                root.removeCallbacks(slowly);
                                if (!eligible(this)) forget();
                                else if (blocked) askNetwork();
                                else if (reading) read(result);
                                else changed(result, failure, confirmed);
                                render();
                            });
                });
    }

    private void read(Status result) {
        if (result == null) {
            state = null;
            projects = null;
            if (notice == 0) notice = R.string.peer_status_failed;
            return;
        }
        if (unconfirmed != null && notice == R.string.peer_link_failed && result.linked()) {
            // The machines can be linked before this phone's own access is approved.
            notice = R.string.peer_link_partial;
        } else if (notice == R.string.peer_status_failed
                || (unconfirmed != null && unconfirmed.test(result))) {
            notice = 0;
            networkHint = false;
        }
        unconfirmed = null;
        accept(result);
    }

    private void changed(Status result, int failure, Predicate<Status> confirmed) {
        // A code works once, so it is spent whatever the answer was.
        clearCodes();
        if (result != null && confirmed.test(result)) {
            // Closes the list after a choice.
            projects = null;
            accept(result);
            return;
        }
        notice = failure;
        networkHint =
                failure != R.string.peer_unlink_failed
                        && failure != R.string.peer_link_failed
                        && networkOff(this);
        unconfirmed = confirmed;
        refresh();
    }

    private void accept(Status result) {
        if (state == null || !state.environmentId.equals(result.environmentId)) projects = null;
        if (result.projects != null) projects = result.projects;
        // The address isn't needed after linking.
        if (result.linked()) field(R.id.peer_url).setText("");
        state = result;
    }

    private void forget() {
        if (question != null) question.dismiss();
        clearCodes();
        state = null;
        projects = null;
        unconfirmed = null;
        notice = 0;
        networkHint = false;
        render();
    }

    private void tell(int message) {
        notice = message;
        networkHint = false;
        render();
        root.post(() -> root.scrollTo(0, 0));
    }

    private void askNetwork() {
        // Asked again on every tap. Android answers at once after repeated refusals.
        if (resumed) requestPermissions(new String[] {LAN}, NETWORK);
        else tell(R.string.peer_lan_off);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (root == null || request != NETWORK || results.length == 0) return;
        // Linking needs a new tap, because the approval was given before this question.
        tell(
                results[0] == PackageManager.PERMISSION_GRANTED
                        ? R.string.peer_lan_on
                        : R.string.peer_lan_off);
    }

    private static boolean networkOff(Context app) {
        if (Build.VERSION.SDK_INT < 37
                || app.checkSelfPermission(LAN) == PackageManager.PERMISSION_GRANTED) return false;
        try {
            app.getPackageManager().getPermissionInfo(LAN, 0);
            return true;
        } catch (PackageManager.NameNotFoundException unsupported) {
            // The local network permission is optional on some system builds.
            return false;
        }
    }

    /** Whether Android's local network permission covers this host. Looks up names. */
    private static boolean local(String host) {
        if (!host.contains(":")
                && (!host.contains(".") || host.matches(".*\\.(local|lan|internal|home\\.arpa)")))
            return true;
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                byte[] raw = address.getAddress();
                if (address.isSiteLocalAddress()
                        || address.isLinkLocalAddress()
                        || (address instanceof Inet6Address && (raw[0] & 0xfe) == 0xfc)
                        || (raw.length == 4 && raw[0] == 100 && (raw[1] & 0xc0) == 64)) return true;
            }
        } catch (UnknownHostException unknown) {
            // The request itself reports this.
        }
        return false;
    }

    /** Returns an HTTPS origin, or null if the text holds anything else. */
    private static String origin(String text) {
        try {
            URI uri = new URI(text.trim());
            String host = uri.getHost(), path = uri.getRawPath();
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || host == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || !(path == null || path.isEmpty() || path.equals("/"))
                    || port == 0
                    || port > 65535) return null;
            return "https://"
                    + host.toLowerCase(Locale.ROOT)
                    + (port == -1 || port == 443 ? "" : ":" + port);
        } catch (URISyntaxException invalid) {
            return null;
        }
    }

    /** Returns the typed code, or null after telling the user it can't be one. */
    private String code(int id) {
        String code = field(id).getText().toString().trim();
        if (code.matches("[\\x21-\\x7e]+")) return code;
        tell(R.string.peer_bad_code);
        return null;
    }

    private void clearCodes() {
        field(R.id.peer_code).setText("");
        field(R.id.peer_files_code).setText("");
    }

    private EditText field(int id) {
        return findViewById(id);
    }

    private static JSONObject input(String action, String... pairs) {
        try {
            JSONObject input = new JSONObject().put("action", action);
            for (int i = 0; i < pairs.length; i += 2) input.put(pairs[i], pairs[i + 1]);
            return input;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void render() {
        boolean linked = state != null && state.linked();
        boolean chosen = linked && !state.projectId.isEmpty();
        text(
                R.id.peer_status,
                getString(
                        busy != 0
                                ? slow ? R.string.peer_slow : busy
                                : state == null
                                        ? R.string.peer_checking
                                        : state.removing
                                                ? R.string.peer_repair
                                                : chosen
                                                        ? R.string.peer_ready
                                                        : linked
                                                                ? R.string.peer_no_project
                                                                : R.string.peer_unlinked));
        // The notice says it when the state can't be read.
        show(R.id.peer_status, busy != 0 || state != null || notice == 0);
        if (notice != 0)
            text(
                    R.id.peer_notice,
                    getString(notice)
                            + (networkHint ? " " + getString(R.string.peer_lan_hint) : ""));
        show(R.id.peer_notice, notice != 0);
        show(R.id.peer_retry, busy == 0 && state == null && notice != 0);
        show(R.id.peer_setup, state != null && !linked);
        show(R.id.peer_linked, linked);
        if (linked) {
            String machine = named(state.label);
            row(findViewById(R.id.peer_machine), R.string.peer_machine, machine);
            row(
                    findViewById(R.id.peer_project),
                    R.string.peer_project,
                    chosen ? named(state.project) : getString(R.string.peer_none));
            show(R.id.peer_access, state.fullAccess != null);
            if (state.fullAccess != null)
                row(
                        findViewById(R.id.peer_access),
                        R.string.peer_access,
                        getString(
                                state.fullAccess
                                        ? R.string.peer_access_full
                                        : R.string.peer_access_limited));
            text(R.id.peer_choose, getString(chosen ? R.string.peer_change : R.string.peer_choose));
            show(R.id.peer_files, chosen);
            text(
                    R.id.peer_files_state,
                    state.attachments
                            ? getString(R.string.peer_files_on, machine)
                            : getString(R.string.peer_files_optional));
            text(R.id.peer_files_scope, getString(R.string.peer_files_scope, machine));
            text(R.id.peer_files_revoke, getString(R.string.peer_files_revoke, machine));
            text(R.id.peer_files_label, getString(R.string.peer_files_code, machine));
            show(R.id.peer_files_scope, !state.attachments);
            show(R.id.peer_files_fallback, !state.attachments);
            show(R.id.peer_files_form, !state.attachments);
        }
        show(R.id.peer_choose, linked && !state.removing);
        renderProjects(linked && !state.removing);

        for (int id :
                new int[] {
                    R.id.peer_link, R.id.peer_choose, R.id.peer_files_allow, R.id.peer_disconnect
                }) findViewById(id).setEnabled(busy == 0);
        // Reading the state doesn't interrupt typing.
        boolean typing = busy == 0 || busy == R.string.peer_checking;
        for (int id : new int[] {R.id.peer_url, R.id.peer_code, R.id.peer_files_code})
            findViewById(id).setEnabled(typing);
    }

    private void renderProjects(boolean linked) {
        ViewGroup list = findViewById(R.id.peer_projects);
        list.removeAllViews();
        boolean open = linked && projects != null;
        int count = open ? Math.min(projects.size(), MAX_PROJECTS) : 0;
        show(R.id.peer_pick, open);
        show(R.id.peer_projects, count > 0);
        if (!open) return;
        text(
                R.id.peer_pick,
                count == 0
                        ? getString(R.string.peer_empty)
                        : projects.size() >= MAX_PROJECTS
                                ? getString(R.string.peer_pick)
                                        + "\n"
                                        + getString(R.string.peer_more, count)
                                : getString(R.string.peer_pick));
        Map<String, Integer> titles = new HashMap<>();
        for (Project project : projects) titles.merge(project.title, 1, Integer::sum);
        String environment = state.environmentId, machine = named(state.label);
        for (Project project : projects.subList(0, count)) {
            View row = getLayoutInflater().inflate(R.layout.agents_row, list, false);
            row.findViewById(R.id.row_icon).setVisibility(View.GONE);
            ((TextView) row.findViewById(R.id.row_title)).setText(named(project.title));
            TextView note = row.findViewById(R.id.row_note);
            // Two projects can have the same name.
            note.setText(
                    titles.get(project.title) > 1
                            ? getString(R.string.peer_on_id, machine, ending(project.id))
                            : getString(R.string.peer_on, machine));
            note.setVisibility(View.VISIBLE);
            if (project.id.equals(state.projectId)) {
                TextView selected = row.findViewById(R.id.row_state);
                selected.setText(R.string.peer_selected);
                selected.setTextColor(ColorStateList.valueOf(getColor(R.color.jos_accent)));
                selected.setVisibility(View.VISIBLE);
            }
            on(row, () -> select(environment, project.id));
            row.setEnabled(busy == 0);
            list.addView(row);
        }
    }

    private static String ending(String id) {
        String plain = id.replaceAll("[^A-Za-z0-9]", "");
        return plain.substring(Math.max(0, plain.length() - 6));
    }

    private String named(String name) {
        return name.isEmpty() ? getString(R.string.peer_unnamed) : name;
    }

    private void row(View row, int title, String value) {
        row.setFocusable(false);
        row.findViewById(R.id.row_icon).setVisibility(View.GONE);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        TextView note = row.findViewById(R.id.row_note);
        note.setText(value);
        note.setVisibility(View.VISIBLE);
    }

    private void on(View view, Runnable action) {
        refuseCovered(view);
        view.setOnClickListener(
                clicked -> {
                    if (usable() && hasWindowFocus()) action.run();
                });
    }

    /** filterTouchesWhenObscured doesn't cover a partly covered window, and gives no reason. */
    private void refuseCovered(View button) {
        button.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.setPressed(false);
                    if (event.getActionMasked() == MotionEvent.ACTION_UP)
                        tell(R.string.peer_covered);
                    return true;
                });
    }

    /** Skips unchanged text, which a screen reader would announce again. */
    private void text(int id, String value) {
        TextView view = findViewById(id);
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    Insets bars =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout()
                                            | WindowInsets.Type.ime());
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return WindowInsets.CONSUMED;
                });
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        int light =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow()
                .getInsetsController()
                .setSystemBarsAppearance(
                        night == Configuration.UI_MODE_NIGHT_YES ? 0 : light, light);
    }
}
