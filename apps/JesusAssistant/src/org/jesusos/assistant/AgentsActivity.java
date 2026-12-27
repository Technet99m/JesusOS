package org.jesusos.assistant;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * The home of everything an agent can do on this phone. It starts nothing by itself, holds no
 * request and shows only status that Android, Phone Use or the on-phone service just reported.
 */
public final class AgentsActivity extends Activity {
    private static final String CAMERA = "org.lineageos.aperture";
    private static final long REFRESH_MS = 2_000;

    /** The one thing to do next, most urgent first. */
    private enum Next {
        NONE,
        STOP_TASK,
        FINISH_SIGN_IN,
        SET_UP,
        RETRY_SERVICE,
        READ_RESULT
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService checker = Executors.newSingleThreadExecutor();
    private final Runnable tick = this::refresh;
    private View root;
    private boolean resumed, refreshing, checking;
    // Null until the first answer.
    private AgentsStatus.Phone phone;
    private Boolean service;
    private JSONObject checked;
    private boolean checkFailed;
    private CancellationSignal probe;
    // The result the user dismissed. Phone Use keeps repeating it until the next task.
    private String dismissed = "";
    private Next next = Next.NONE;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.agents);
        root = findViewById(R.id.agents_root);
        fitSystemBars();
        if (state != null) dismissed = state.getString("dismissed", "");

        row(R.id.agents_new, R.drawable.agents_ic_prompt, R.string.agents_new);
        ((ImageView) findViewById(R.id.agents_new).findViewById(R.id.row_icon))
                .setImageTintList(ColorStateList.valueOf(getColor(R.color.jos_accent)));
        note(R.id.agents_new, getString(R.string.agents_new_note));
        on(R.id.agents_new, () -> open(T3Activity.class));
        row(R.id.agents_picture, R.drawable.jos_ic_image, R.string.agents_picture);
        on(R.id.agents_picture, () -> open(AskActivity.class));
        row(R.id.agents_camera, R.drawable.agents_ic_camera, R.string.agents_camera);
        on(R.id.agents_camera, this::openCamera);
        row(R.id.agents_phone, R.drawable.agents_ic_phone, R.string.agents_phone);
        on(R.id.agents_phone, this::openPhone);

        row(R.id.agents_mode, R.drawable.jos_ic_active, R.string.agent_title);
        on(R.id.agents_mode, () -> AgentMode.launch(this));
        row(R.id.agents_access, R.drawable.agents_ic_phone, R.string.agent_phone);
        on(R.id.agents_access, this::openAccessibility);
        row(R.id.agents_service, R.drawable.agents_ic_prompt, R.string.agents_service);
        on(R.id.agents_service, this::check);
        row(R.id.agents_account, R.drawable.agents_ic_account, R.string.agents_account);
        on(R.id.agents_account, () -> open(ProviderLoginActivity.class));

        on(R.id.agents_drafts, () -> open(AssistActivity.class));
        on(R.id.agents_diagnostics, this::diagnostics);
        on(R.id.agents_next_action, this::act);
        on(R.id.agents_next_dismiss, this::dismiss);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("dismissed", dismissed);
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

    private void refresh() {
        root.removeCallbacks(tick);
        if (!resumed || refreshing) return;
        refreshing = true;
        worker.execute(
                () -> {
                    AgentsStatus.Phone task = AgentsStatus.phone(getApplicationContext());
                    boolean runs =
                            AgentsStatus.systemApp(getApplicationContext())
                                    && AgentsStatus.serviceRuns();
                    runOnUiThread(
                            () -> {
                                refreshing = false;
                                phone = task;
                                service = runs;
                                if (!resumed) return;
                                render();
                                root.postDelayed(tick, REFRESH_MS);
                            });
                });
    }

    private void render() {
        boolean supported = AgentMode.supported(this);
        boolean on = AgentMode.saved(this);
        boolean ready = on && AgentMode.ready(this);
        boolean installed = phone != null && phone.installed;

        state(
                R.id.agents_mode,
                !supported
                        ? R.string.agents_unsupported
                        : !on
                                ? R.string.agents_off
                                : ready ? R.string.agents_on : R.string.agents_unfinished,
                ready ? R.color.jos_accent : R.color.jos_text_muted);
        findViewById(R.id.agents_mode).setEnabled(supported);
        state(
                R.id.agents_access,
                phone == null
                        ? R.string.agents_checking
                        : !installed
                                ? R.string.agents_missing
                                : phone.running
                                        ? R.string.agents_working
                                        : phone.on ? R.string.agents_on : R.string.agents_off,
                installed && phone.on ? R.color.jos_accent : R.color.jos_text_muted);
        findViewById(R.id.agents_access).setEnabled(installed);
        state(
                R.id.agents_service,
                checking || service == null
                        ? R.string.agents_checking
                        : service ? R.string.agents_running : R.string.agents_no_answer,
                service != null && !service ? R.color.jos_error : R.color.jos_accent);
        note(R.id.agents_service, checkResult());
        boolean signingIn = ProviderLoginActivity.pending();
        state(
                R.id.agents_account,
                signingIn ? R.string.agents_waiting : R.string.agents_manage,
                signingIn ? R.color.jos_info : R.color.jos_text_muted);

        note(
                R.id.agents_phone,
                getString(
                        !on
                                ? R.string.agents_phone_needs_mode
                                : phone != null && !phone.on
                                        ? R.string.agents_phone_needs_access
                                        : R.string.agents_phone_note));
        show(R.id.agents_phone, supported && (phone == null || installed));
        show(R.id.agents_camera, cameraIntent().resolveActivity(getPackageManager()) != null);
        show(R.id.agents_picture, LinkedOutbox.available(this));
        show(R.id.agents_diagnostics, on);

        Next now;
        if (phone != null && phone.running) now = Next.STOP_TASK;
        else if (signingIn) now = Next.FINISH_SIGN_IN;
        else if (supported && !ready) now = Next.SET_UP;
        else if (service != null && !service) now = Next.RETRY_SERVICE;
        else if (phone != null && !phone.outcome.isEmpty() && !phone.resultId.equals(dismissed))
            now = Next.READ_RESULT;
        else now = Next.NONE;
        renderNext(now, on);
    }

    private void renderNext(Next now, boolean on) {
        next = now;
        show(R.id.agents_next, now != Next.NONE);
        show(R.id.agents_next_dismiss, now == Next.READ_RESULT);
        int icon, title, action;
        String body;
        switch (now) {
            case STOP_TASK:
                icon = R.drawable.jos_ic_active;
                title = R.string.agents_task_title;
                body = getString(R.string.agents_task_body);
                action = R.string.agents_task_stop;
                break;
            case FINISH_SIGN_IN:
                icon = R.drawable.jos_ic_pending;
                title = R.string.agents_sign_in_title;
                body = getString(R.string.agents_sign_in_body);
                action = R.string.agents_sign_in_action;
                break;
            case SET_UP:
                icon = R.drawable.agents_ic_prompt;
                title = on ? R.string.agents_finish_title : R.string.agents_setup_title;
                body = getString(on ? R.string.agents_finish_body : R.string.agents_setup_body);
                action = on ? R.string.agents_finish_action : R.string.agents_setup_action;
                break;
            case RETRY_SERVICE:
                icon = R.drawable.jos_ic_error;
                title = R.string.agents_service_title;
                body = getString(R.string.agents_service_body);
                action = R.string.agents_service_retry;
                break;
            case READ_RESULT:
                icon = R.drawable.agents_ic_phone;
                title = R.string.agents_result_title;
                body = phone.outcome;
                action = R.string.agents_result_open;
                break;
            default:
                return;
        }
        ((ImageView) findViewById(R.id.agents_next_icon)).setImageResource(icon);
        text(findViewById(R.id.agents_next_title), getString(title));
        text(findViewById(R.id.agents_next_body), body);
        text(findViewById(R.id.agents_next_action), getString(action));
    }

    private void act() {
        switch (next) {
            case STOP_TASK:
                AgentsStatus.stopPhone(this);
                break;
            case FINISH_SIGN_IN:
                open(ProviderLoginActivity.class);
                break;
            case SET_UP:
                AgentMode.launch(this);
                break;
            case RETRY_SERVICE:
                service = null;
                render();
                break;
            case READ_RESULT:
                openPhone();
                break;
            default:
                return;
        }
        refresh();
    }

    private void dismiss() {
        if (phone != null) dismissed = phone.resultId;
        render();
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

    private void openPhone() {
        if (!AgentMode.enabled(this)) {
            AgentMode.launch(this);
            return;
        }
        if (!AgentProvider.trusted(this)) return;
        start(
                new Intent()
                        .setClassName(
                                AgentProvider.CONTROLLER,
                                AgentProvider.CONTROLLER + ".MainActivity"));
    }

    private void openAccessibility() {
        start(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    private static Intent cameraIntent() {
        return new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(CAMERA, CAMERA + ".CameraLauncher")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private void openCamera() {
        start(cameraIntent());
    }

    private void start(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            // The next refresh hides whatever just went away.
            refresh();
        }
    }

    private void on(int id, Runnable action) {
        findViewById(id)
                .setOnClickListener(
                        view -> {
                            if (resumed && hasWindowFocus()) action.run();
                        });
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

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** Skips unchanged text, which a screen reader would announce on every refresh. */
    private static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    Insets bars =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout());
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
