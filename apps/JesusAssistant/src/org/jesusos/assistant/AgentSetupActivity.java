package org.jesusos.assistant;

import android.app.Activity;
import android.app.voiceinteraction.VoiceInteractionManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Explains phone access and turns it on or off. After Turn on it opens Android's assistant settings
 * and then its screen access request, once each, and last offers Phone Use. The user makes every
 * choice there. It closes when setup finishes, and each step can be retried.
 */
public final class AgentSetupActivity extends Activity {
    private static final int ACCESS = 1;
    private static final int APPS = 2;
    // Android applies the role and the access grant shortly after its own screens close.
    private static final long REFRESH_MS = 500;

    private final Runnable tick = this::render;
    // Android can connect or disconnect the service after its settings close.
    private final AccessibilityManager.AccessibilityServicesStateChangeListener servicesChanged =
            manager -> render();
    private View root;
    private boolean resumed;
    // Close once ready. Not set when a finished setup is reopened to turn agent mode off.
    private boolean settingUp;
    private boolean askedAssistant, askedAccess;
    private int notice;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean wizard =
                "org.lineageos.settings.device.SUW_SETTINGS".equals(getIntent().getAction());
        if (wizard) setResult(RESULT_OK);
        if (!AgentMode.supported(this) || (state == null && wizard && AgentMode.decided(this))) {
            finish();
            return;
        }
        setContentView(R.layout.agent_setup);
        root = findViewById(R.id.agent_root);
        fitSystemBars();
        on(R.id.agent_enable, this::enable);
        on(R.id.agent_assistant, this::openAssistant);
        on(R.id.agent_access, this::openAccess);
        on(R.id.agent_phone_settings, this::openPhoneUse);
        on(R.id.agent_phone_apps, this::openApps);
        // Turning it off works even if something covers the button.
        findViewById(R.id.agent_off).setOnClickListener(view -> turnOff());
        findViewById(R.id.agent_close).setOnClickListener(view -> finish());
        getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::finish);
        if (state != null) {
            settingUp = state.getBoolean("settingUp");
            askedAssistant = state.getBoolean("askedAssistant");
            askedAccess = state.getBoolean("askedAccess");
            notice = state.getInt("notice");
        } else if (AgentMode.saved(this)) {
            // Resumes an unfinished setup, but only opens system screens on a tap.
            settingUp = AgentMode.available(this) && !AgentMode.ready(this);
            askedAssistant = askedAccess = true;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        // Changing the assistant can restart this process.
        state.putBoolean("settingUp", settingUp);
        state.putBoolean("askedAssistant", askedAssistant);
        state.putBoolean("askedAccess", askedAccess);
        state.putInt("notice", notice);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        getSystemService(AccessibilityManager.class)
                .addAccessibilityServicesStateChangeListener(servicesChanged);
        render();
    }

    @Override
    protected void onPause() {
        resumed = false;
        getSystemService(AccessibilityManager.class)
                .removeAccessibilityServicesStateChangeListener(servicesChanged);
        if (root != null) root.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) render();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == ACCESS) notice = result == RESULT_OK ? 0 : R.string.agent_access_denied;
    }

    private boolean interactive() {
        return resumed && hasWindowFocus() && AgentMode.available(this);
    }

    private void on(int id, Runnable action) {
        View button = findViewById(id);
        // filterTouchesWhenObscured doesn't cover a partly covered window.
        button.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.setPressed(false);
                    return true;
                });
        button.setOnClickListener(
                view -> {
                    if (interactive()) action.run();
                });
    }

    private void enable() {
        askedAssistant = askedAccess = false;
        settingUp = AgentMode.enable(this);
        notice = settingUp ? 0 : R.string.agent_save_failed;
        render();
    }

    @Override
    public void finish() {
        if (root != null && !AgentMode.decided(this)) AgentMode.stop(this);
        super.finish();
    }

    private void turnOff() {
        boolean first = !AgentMode.decided(this);
        settingUp = false;
        notice = AgentMode.disable(this) ? 0 : R.string.agent_off_failed;
        if (first && notice == 0) finish();
        else render();
    }

    private void openAssistant() {
        if (!AgentMode.saved(this)) return;
        askedAssistant = settingUp = true;
        notice = 0;
        // Restores gesture screenshots if they were turned off on the question screen.
        if (!AgentMode.enable(this)) {
            settingUp = false;
            notice = R.string.agent_save_failed;
        } else if (!open(Settings.ACTION_VOICE_INPUT_SETTINGS)
                && !open(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            notice = R.string.agent_no_settings;
        }
        render();
    }

    private boolean open(String action) {
        try {
            startActivity(new Intent(action));
            return true;
        } catch (ActivityNotFoundException missing) {
            return false;
        }
    }

    private void openAccess() {
        if (!AgentMode.saved(this) || !AgentMode.assistantActive(this)) return;
        askedAccess = settingUp = true;
        notice = 0;
        VoiceInteractionManager manager = getSystemService(VoiceInteractionManager.class);
        if (manager == null
                || manager.getReadScreenContextRequestState()
                        != VoiceInteractionManager.READ_SCREEN_CONTEXT_REQUEST_STATE_REQUESTABLE) {
            // Android stops showing the request after repeated refusals. Its settings still work.
            openAssistant();
            return;
        }
        try {
            startActivityForResult(manager.createRequestReadScreenContextIntent(), ACCESS);
        } catch (ActivityNotFoundException missing) {
            openAssistant();
        }
    }

    /** Only opens Android's list. The user turns Phone Use on or off there. */
    private void openPhoneUse() {
        notice =
                open(Settings.ACTION_ACCESSIBILITY_SETTINGS) ? 0 : R.string.agent_phone_no_settings;
        if (notice != 0) render();
    }

    private void openApps() {
        if (!AgentsStatus.phoneUseInstalled(this)) return;
        notice = 0;
        // Starting for a result lets the controller verify the calling package.
        String controller = AgentProvider.CONTROLLER;
        try {
            startActivityForResult(
                    new Intent().setClassName(controller, controller + ".AppExclusionsActivity"),
                    APPS);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            notice = R.string.agent_phone_apps_unavailable;
            render();
        }
    }

    private void render() {
        if (root == null || !resumed || isFinishing()) return;
        root.removeCallbacks(tick);
        boolean enabled = AgentMode.saved(this);
        boolean assistant = enabled && AgentMode.assistantActive(this);
        boolean ready = assistant && AgentMode.ready(this);
        boolean phoneUse = AgentsStatus.phoneUseInstalled(this);
        boolean phoneUseOn = phoneUse && AgentsStatus.phoneUseOn(this);
        // The last step. Agents can answer without it, but can't work inside apps.
        boolean needsPhoneUse = ready && phoneUse && !phoneUseOn;
        if (ready && settingUp && !needsPhoneUse) {
            Toast.makeText(this, R.string.agent_ready, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        int status;
        if (!enabled) {
            status = AgentMode.decided(this) ? R.string.agent_is_off : R.string.agent_undecided;
        } else if (ready) {
            status = needsPhoneUse ? R.string.agent_need_phone : R.string.agent_ready;
        } else if (assistant) {
            status = R.string.agent_need_access;
        } else {
            status =
                    AgentMode.roleHeld(this)
                            ? R.string.agent_need_reselect
                            : R.string.agent_need_assistant;
        }
        text(R.id.agent_status, status);
        show(R.id.agent_notice, notice != 0);
        if (notice != 0) text(R.id.agent_notice, notice);
        show(R.id.agent_enable, !enabled);
        show(R.id.agent_assistant, enabled && !assistant);
        show(R.id.agent_access, assistant && !ready);
        boolean decided = AgentMode.decided(this);
        // Stays visible after a failed save so it can be tried again.
        show(R.id.agent_off, enabled || !decided || notice == R.string.agent_off_failed);
        text(R.id.agent_off, decided ? R.string.agent_turn_off : R.string.agent_keep_off);
        // Let people exclude apps before they turn on phone access.
        show(R.id.agent_phone_use, phoneUse);
        show(R.id.agent_phone_settings, needsPhoneUse || phoneUseOn);
        text(
                R.id.agent_phone_status,
                phoneUseOn ? R.string.agent_phone_on : R.string.agent_phone_off);

        if (!enabled || ready) return;
        if (interactive() && !assistant && !askedAssistant) openAssistant();
        else if (interactive() && assistant && !askedAccess) openAccess();
        else root.postDelayed(tick, REFRESH_MS);
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** Skips unchanged text, which a screen reader would announce on every refresh. */
    private void text(int id, int string) {
        TextView view = findViewById(id);
        String value = getString(string);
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
