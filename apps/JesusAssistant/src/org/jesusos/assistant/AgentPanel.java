package org.jesusos.assistant;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.view.View;
import android.widget.Button;

/** Only opens the controller UI. No command or captured content crosses the app boundary. */
final class AgentPanel {
    private AgentPanel() {}

    static void refresh(Activity activity) {
        View local = activity.findViewById(R.id.local_agent_open);
        local.setVisibility(View.GONE);
        if (!AgentMode.available(activity)) {
            activity.findViewById(R.id.agent_controls).setVisibility(View.GONE);
            return;
        }
        activity.findViewById(R.id.agent_controls).setVisibility(View.VISIBLE);
        boolean active = AgentMode.enabled(activity);
        if (active) {
            local.setVisibility(View.VISIBLE);
            local.setOnClickListener(
                    v -> {
                        if (AgentMode.enabled(activity))
                            activity.startActivity(
                                    new Intent(activity, LocalAgentActivity.class)
                                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
                    });
        }
        Button mode = activity.findViewById(R.id.agent_settings);
        mode.setText(active ? R.string.agent_on : R.string.agent_title);
        mode.setOnClickListener(v -> AgentMode.launch(activity));
        View stop = activity.findViewById(R.id.agent_panel_stop);
        stop.setVisibility(active ? View.VISIBLE : View.GONE);
        stop.setOnClickListener(
                v -> {
                    AgentMode.stop(activity);
                    refresh(activity);
                });
        View report = activity.findViewById(R.id.agent_report);
        report.setVisibility(active ? View.VISIBLE : View.GONE);
        report.setOnClickListener(
                v -> {
                    String text = AgentDiagnostics.report(activity);
                    if (!text.isEmpty())
                        new AlertDialog.Builder(activity)
                                .setTitle(R.string.agent_report)
                                .setMessage(text)
                                .setPositiveButton(android.R.string.ok, null)
                                .show();
                });
        phone(activity);
    }

    static void phone(Activity activity) {
        View phone = activity.findViewById(R.id.agent_phone);
        String pkg = AgentProvider.CONTROLLER;
        Intent launch = new Intent().setClassName(pkg, pkg + ".MainActivity");
        boolean visible =
                AgentMode.enabled(activity)
                        && AgentProvider.trusted(activity)
                        && launch.resolveActivityInfo(activity.getPackageManager(), 0) != null;
        phone.setVisibility(visible ? View.VISIBLE : View.GONE);
        phone.setOnClickListener(
                v -> {
                    if (!activity.hasWindowFocus()
                            || !AgentMode.enabled(activity)
                            || !AgentProvider.trusted(activity)) return;
                    try {
                        activity.startActivity(launch);
                    } catch (ActivityNotFoundException | SecurityException unavailable) {
                        phone.setVisibility(View.GONE);
                    }
                });
    }
}
