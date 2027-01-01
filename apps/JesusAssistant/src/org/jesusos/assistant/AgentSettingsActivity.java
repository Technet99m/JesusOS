package org.jesusos.assistant;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONObject;

/**
 * Settings for the T3 Code app, opened from Android's Settings, the app icon and App info. It starts
 * no request and shows only what Android and the phone's service just reported.
 */
public final class AgentSettingsActivity extends Activity {
    private static final long REFRESH_MS = 3_000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService checker = Executors.newSingleThreadExecutor();
    private final Runnable tick = this::refresh;
    private View root;
    private boolean resumed, refreshing, checking;
    // Null until the first answer, or while the service doesn't say.
    private Boolean service, signedIn;
    private JSONObject checked;
    private boolean checkFailed;
    // Null while Phone Use doesn't answer.
    private Bundle rules;
    private CancellationSignal probe;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.agents);
        root = findViewById(R.id.agents_root);
        fitSystemBars(this, root);

        row(R.id.agents_account, R.drawable.agents_ic_account, R.string.agents_account);
        on(R.id.agents_account, () -> open(ProviderLoginActivity.class));
        row(R.id.agents_models, R.drawable.agents_ic_prompt, R.string.models_title);
        note(R.id.agents_models, getString(R.string.models_note));
        on(R.id.agents_models, () -> open(ModelSettingsActivity.class));
        row(R.id.agents_machines, R.drawable.agents_ic_connection, R.string.agents_machines);
        note(R.id.agents_machines, getString(R.string.agents_machines_note));
        on(R.id.agents_machines, this::machines);
        row(R.id.agents_peer, R.drawable.agents_ic_connection, R.string.agents_peer);
        note(R.id.agents_peer, getString(R.string.agents_peer_note));
        on(R.id.agents_peer, () -> open(PeerSettingsActivity.class));
        row(R.id.agents_access, R.drawable.agents_ic_phone, R.string.agent_title);
        note(R.id.agents_access, getString(R.string.agents_access_note));
        on(R.id.agents_access, () -> AgentMode.launch(this));
        row(R.id.agents_service, R.drawable.agents_ic_connection, R.string.agents_service);
        on(R.id.agents_service, this::check);
        row(R.id.agents_drafts, R.drawable.agents_ic_drafts, R.string.agents_drafts);
        note(R.id.agents_drafts, getString(R.string.agents_drafts_note));
        on(R.id.agents_drafts, () -> open(AssistActivity.class));
        row(R.id.agents_web, R.drawable.agents_ic_connection, R.string.agents_web);
        note(R.id.agents_web, getString(R.string.agents_web_note));
        on(R.id.agents_web, () -> T3Activity.web(this, null));
        row(R.id.agents_diagnostics, R.drawable.agents_ic_diagnostics, R.string.agent_report);
        on(R.id.agents_diagnostics, this::diagnostics);
        on(R.id.agents_back, this::finish);

        check(
                R.id.quick_corner,
                R.string.quick_corner,
                on -> QuickChatSettings.corner(this, on));
        check(
                R.id.quick_screen,
                R.string.quick_screen,
                on -> {
                    // Android's own question comes with Phone access.
                    if (!QuickChatSettings.screen(this, on)) AgentMode.launch(this);
                });
        check(
                R.id.quick_rewrite,
                R.string.quick_rewrite,
                on -> QuickChatSettings.rewrite(this, on));
        rule(R.id.ask_message, R.string.ask_message, QuickChatSettings.MESSAGE);
        rule(R.id.ask_calendar, R.string.ask_calendar, QuickChatSettings.CALENDAR);
        rule(R.id.ask_settings, R.string.ask_settings, QuickChatSettings.SETTINGS);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        render();
        refresh();
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (probe != null) {
            probe.cancel();
            probe = null;
            checking = false;
        }
        root.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        checker.shutdownNow();
        super.onDestroy();
    }

    private static final int NETWORK = 3;
    private static final String LAN = "android.permission.ACCESS_LOCAL_NETWORK";

    private void machines() {
        if (android.os.Build.VERSION.SDK_INT >= 37
                && checkSelfPermission(LAN)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                getPackageManager().getPermissionInfo(LAN, 0);
                requestPermissions(new String[] {LAN}, NETWORK);
                return;
            } catch (android.content.pm.PackageManager.NameNotFoundException unsupported) {
                // The local network permission is optional on some system builds.
            }
        }
        T3Activity.connections(this);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        // Public HTTPS environments are still usable without LAN access.
        if (request != NETWORK || results.length == 0) return;
        if (results[0] != android.content.pm.PackageManager.PERMISSION_GRANTED)
            android.widget.Toast.makeText(
                            this, R.string.agents_lan_off, android.widget.Toast.LENGTH_LONG)
                    .show();
        T3Activity.connections(this);
    }

    private void refresh() {
        root.removeCallbacks(tick);
        if (!resumed || refreshing) return;
        refreshing = true;
        worker.execute(
                () -> {
                    boolean runs =
                            AgentsStatus.systemApp(getApplicationContext())
                                    && AgentsStatus.serviceRuns();
                    Boolean account = runs ? AgentsStatus.signedIn() : null;
                    Bundle asks = QuickChatSettings.rules(getApplicationContext());
                    runOnUiThread(
                            () -> {
                                refreshing = false;
                                if (!java.util.Objects.equals(signedIn, account))
                                    StatusProvider.changed(this);
                                service = runs;
                                signedIn = account;
                                rules = asks;
                                if (!resumed) return;
                                render();
                                root.postDelayed(tick, REFRESH_MS);
                            });
                });
    }

    private void render() {
        if (ProviderLoginActivity.pending())
            state(R.id.agents_account, R.string.agents_waiting, R.color.jos_info);
        else if (signedIn == null)
            state(R.id.agents_account, R.string.agents_manage, R.color.jos_text_muted);
        else if (signedIn)
            state(R.id.agents_account, R.string.agents_signed_in, R.color.jos_accent);
        else state(R.id.agents_account, R.string.agents_signed_out, R.color.jos_text_muted);

        checked(R.id.quick_corner, QuickChatSettings.corner(this));
        checked(R.id.quick_screen, QuickChatSettings.screen(this));
        checked(R.id.quick_rewrite, QuickChatSettings.rewrite(this));
        checked(R.id.ask_message, rule(QuickChatSettings.MESSAGE));
        checked(R.id.ask_calendar, rule(QuickChatSettings.CALENDAR));
        checked(R.id.ask_settings, rule(QuickChatSettings.SETTINGS));

        boolean supported = AgentMode.supported(this);
        boolean on = AgentMode.saved(this);
        boolean complete =
                on
                        && AgentMode.ready(this)
                        && (AgentsStatus.phoneUseOn(this) || !AgentsStatus.phoneUseInstalled(this));
        state(
                R.id.agents_access,
                !supported
                        ? R.string.agents_unsupported
                        : complete
                                ? R.string.agents_on
                                : on ? R.string.agents_unfinished : R.string.agents_off,
                complete ? R.color.jos_accent : R.color.jos_text_muted);
        findViewById(R.id.agents_access).setEnabled(supported);

        state(
                R.id.agents_service,
                checking || service == null
                        ? R.string.agents_checking
                        : service ? R.string.agents_running : R.string.agents_no_answer,
                service != null && !service ? R.color.jos_error : R.color.jos_text_muted);
        note(R.id.agents_service, checkResult());
        findViewById(R.id.agents_diagnostics).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** The service tests itself, the sign-in server and the model server. Takes a few seconds. */
    private void check() {
        if (checking) return;
        checking = true;
        checked = null;
        checkFailed = false;
        render();
        CancellationSignal current = new CancellationSignal();
        probe = current;
        checker.execute(
                () -> {
                    JSONObject reply = AgentsStatus.check(current);
                    runOnUiThread(
                            () -> {
                                if (probe != current) return;
                                probe = null;
                                checking = false;
                                checked = reply;
                                checkFailed = reply == null;
                                if (resumed) render();
                            });
                });
    }

    private String checkResult() {
        if (checking) return getString(R.string.agents_check_running);
        if (checkFailed) return getString(R.string.agents_check_failed);
        if (checked == null) return getString(R.string.agents_check_hint);
        List<String> silent = new ArrayList<>();
        if (!checked.optBoolean("runtime")) silent.add(getString(R.string.agents_check_runtime));
        if (!checked.optBoolean("auth")) silent.add(getString(R.string.agents_check_auth));
        if (!checked.optBoolean("model")) silent.add(getString(R.string.agents_check_model));
        return silent.isEmpty()
                ? getString(R.string.agents_check_passed)
                : getString(R.string.agents_check_silent, String.join(", ", silent));
    }

    private void diagnostics() {
        String text = AgentDiagnostics.report(this);
        if (text.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.agent_report)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void open(Class<? extends Activity> screen) {
        startActivity(new Intent(this, screen).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private void on(int id, Runnable action) {
        findViewById(id)
                .setOnClickListener(
                        view -> {
                            if (resumed && hasWindowFocus()) action.run();
                        });
    }

    private Boolean rule(String name) {
        return rules == null ? null : rules.getBoolean(name);
    }

    private void rule(int id, int title, String name) {
        check(
                id,
                title,
                on ->
                        worker.execute(
                                () -> {
                                    boolean saved =
                                            QuickChatSettings.rule(
                                                    getApplicationContext(), name, on);
                                    Bundle now = QuickChatSettings.rules(getApplicationContext());
                                    runOnUiThread(
                                            () -> {
                                                rules = now;
                                                if (!resumed) return;
                                                render();
                                                if (!saved)
                                                    Toast.makeText(
                                                                    this,
                                                                    R.string.ask_not_saved,
                                                                    Toast.LENGTH_LONG)
                                                            .show();
                                            });
                                }));
    }

    /** A line that turns something on or off. It shows what was saved, not what was tapped. */
    private void check(int id, int title, Consumer<Boolean> change) {
        View row = findViewById(id);
        ((TextView) row.findViewById(R.id.check_title)).setText(title);
        row.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.setClassName(Switch.class.getName());
                        info.setCheckable(true);
                        info.setChecked(host.isActivated());
                    }
                });
        on(
                id,
                () -> {
                    change.accept(!row.isActivated());
                    render();
                });
    }

    private void checked(int id, Boolean on) {
        View row = findViewById(id);
        boolean yes = on != null && on;
        row.setActivated(yes);
        row.setEnabled(on != null);
        TextView box = row.findViewById(R.id.check_box);
        text(box, on == null ? "" : on ? "[■]" : "[ ]");
        box.setTextColor(getColor(yes ? R.color.jos_accent : R.color.jos_text_muted));
    }

    private void row(int id, int icon, int title) {
        View row = findViewById(id);
        ((ImageView) row.findViewById(R.id.row_icon)).setImageResource(icon);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
    }

    private void state(int id, int value, int color) {
        TextView view = findViewById(id).findViewById(R.id.row_state);
        view.setVisibility(View.VISIBLE);
        text(view, getString(value));
        view.setTextColor(ColorStateList.valueOf(getColor(color)));
    }

    private void note(int id, String value) {
        TextView view = findViewById(id).findViewById(R.id.row_note);
        view.setVisibility(View.VISIBLE);
        text(view, value);
    }

    /** Skips unchanged text, which a screen reader would announce on every refresh. */
    private static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    static void fitSystemBars(Activity activity, View root) {
        activity.getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    Insets bars =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout());
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return WindowInsets.CONSUMED;
                });
        int night =
                activity.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK;
        int light =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        activity.getWindow()
                .getInsetsController()
                .setSystemBarsAppearance(
                        night == Configuration.UI_MODE_NIGHT_YES ? 0 : light, light);
    }
}
