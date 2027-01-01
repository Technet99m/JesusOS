package org.jesusos.phoneagent;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int MAX_TASK = 500;
    private EditText request;
    private Button start;
    private TextView status;
    private boolean running;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.task);
        findViewById(R.id.page)
                .setOnApplyWindowInsetsListener(
                        (v, insets) -> {
                            android.graphics.Insets i =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.ime());
                            v.setPadding(i.left, i.top, i.right, i.bottom);
                            return insets;
                        });
        request = findViewById(R.id.request);
        start = findViewById(R.id.start);
        status = findViewById(R.id.status);
        start.setOnClickListener(
                v -> {
                    if (!hasWindowFocus()) return;
                    if (!Access.enabled(this)) {
                        openAssistant();
                        return;
                    }
                    if (!AgentService.connected()) {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        return;
                    }
                    String task = request.getText().toString().trim();
                    if (task.isEmpty()) {
                        request.setError("Describe a task first");
                        return;
                    }
                    if (task.length() > MAX_TASK) {
                        request.setError("Use up to " + MAX_TASK + " characters");
                        return;
                    }
                    getWindow().getInsetsController().hide(WindowInsets.Type.ime());
                    AgentService.start(this, task);
                });
    }

    private void openAssistant() {
        Intent setup =
                new Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(Access.ASSISTANT);
        if (setup.resolveActivity(getPackageManager()) == null) {
            setup = getPackageManager().getLaunchIntentForPackage(Access.ASSISTANT);
        }
        if (setup == null) {
            status.setText("The JesusOS assistant is not installed on this phone.");
            return;
        }
        startActivity(setup);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) refresh();
        else if (running) AgentService.leftStart(this);
    }

    @Override
    protected void onStop() {
        AgentService.leftStart(this);
        super.onStop();
    }

    void refresh() {
        running = AgentService.running();
        boolean ready = Access.enabled(this);
        boolean connected = AgentService.connected();
        TextView scope = findViewById(R.id.scope);
        scope.setText(
                Access.builtIn(this)
                        ? "Phone Use can open your apps, enter text and change data on this phone."
                                + " Text and controls from the app it opens go to the connected"
                                + " model.\n\nPassword fields and protected screens stop the task."
                                + " In Settings, it can only turn on dark theme. Each task ends"
                                + " after five minutes or a set number of steps. Press Stop or"
                                + " touch the screen to take over. Completed changes stay."
                        : "Available for five minutes per task · "
                                + String.join(", ", Access.apps(this).values())
                                + " · Settings (dark theme only)");
        start.setText(
                !ready
                        ? "Open T3 Code settings"
                        : connected ? "Start" : "Enable Phone Use in Accessibility");
        start.setEnabled(!running);
        request.setEnabled(!running);
        status.setText(
                !ready
                        ? "In T3 Code settings, turn on Phone access. Then come back here."
                        : !connected
                                ? "In Accessibility, choose Phone Use and turn on the service, then"
                                        + " come back here."
                                : running ? "Choosing an app…" : AgentService.outcome());
    }
}
