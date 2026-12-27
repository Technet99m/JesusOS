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
                    if (!hasWindowFocus() || !Access.enabled(this)) {
                        refresh();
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
                    getWindow().getInsetsController().hide(WindowInsets.Type.ime());
                    AgentService.start(this, task);
                });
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
                "Available for five minutes per task · "
                        + String.join(", ", Access.apps(this).values())
                        + " · Settings (dark theme only)");
        start.setText(connected ? "Start" : "Enable Phone Use in Accessibility");
        start.setEnabled(!running && ready);
        request.setEnabled(!running);
        status.setText(
                !ready
                        ? "Turn on Agent testing mode in the assistant on a development phone."
                        : !connected
                                ? "In Accessibility, choose Phone Use and turn on the service, then"
                                        + " come back here."
                                : running ? "Choosing an app…" : AgentService.outcome());
    }
}
