package org.jesusos.assistant;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jesusos.assistant.ScenarioModels.Scenario;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Lists only model identifiers returned by the phone service for the current route. */
public final class ModelSettingsActivity extends Activity {
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private int generation;
    private ModelPicker picker;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.models);
        AgentSettingsActivity.fitSystemBars(this, findViewById(R.id.agents_root));
        findViewById(R.id.agents_back).setOnClickListener(view -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!AssistActivity.unlocked(this)) return;
        generation++;
        load(R.id.models_phone, "");
        JSONObject peer = PeerSettings.selected(this);
        TextView heading = findViewById(R.id.models_link_name);
        View link = findViewById(R.id.models_link);
        int show = peer == null ? View.GONE : View.VISIBLE;
        heading.setVisibility(show);
        link.setVisibility(show);
        if (peer != null) {
            heading.setText(
                    getString(
                            R.string.models_link,
                            peer.optString("label"),
                            peer.optString("project")));
            load(R.id.models_link, peer.optString("routeId"));
        }
    }

    @Override
    protected void onPause() {
        generation++;
        if (picker != null) picker.dismiss();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void load(int id, String route) {
        int epoch = generation;
        Context app = getApplicationContext();
        render(id, route, null);
        worker.execute(
                () -> {
                    Map<String, List<String>> choices =
                            catalog(AgentsStatus.models(app, !route.isEmpty()), route);
                    runOnUiThread(
                            () -> {
                                if (epoch == generation) render(id, route, choices);
                            });
                });
    }

    private static Map<String, List<String>> catalog(JSONObject response, String route) {
        if (response == null || !route.equals(response.optString("routeId", null))) return Map.of();
        Map<String, List<String>> result = new LinkedHashMap<>();
        try {
            JSONArray models = response.getJSONArray("models");
            for (int i = 0; i < models.length() && i < 256; i++) {
                JSONObject m = models.getJSONObject(i);
                String provider = m.getString("instanceId");
                String slug = m.getString("model");
                List<String> efforts = new ArrayList<>();
                JSONArray levels = m.optJSONArray("efforts");
                if (levels != null) {
                    for (int j = 0; j < levels.length(); j++) {
                        String level = levels.getString(j);
                        ScenarioModels.encode(provider, slug, level);
                        if (!level.isEmpty() && !efforts.contains(level)) efforts.add(level);
                    }
                }
                result.put(ScenarioModels.encode(provider, slug), efforts);
            }
        } catch (JSONException | IllegalArgumentException malformed) {
            return Map.of();
        }
        return result;
    }

    private void render(int id, String route, Map<String, List<String>> choices) {
        LinearLayout group = findViewById(id);
        group.removeAllViews();
        row(
                group,
                route,
                choices,
                Scenario.OVERLAY,
                R.string.models_overlay,
                R.drawable.agents_ic_prompt);
        row(
                group,
                route,
                choices,
                Scenario.CAMERA,
                R.string.models_camera,
                R.drawable.jos_ic_image);
        if (route.isEmpty())
            row(
                    group,
                    route,
                    choices,
                    Scenario.SUMMARIES,
                    R.string.models_summaries,
                    R.drawable.agents_ic_drafts);
        if (choices == null || choices.isEmpty()) {
            View retry = getLayoutInflater().inflate(R.layout.agents_row, group, false);
            retry.findViewById(R.id.row_icon).setVisibility(View.GONE);
            ((TextView) retry.findViewById(R.id.row_title))
                    .setText(choices == null ? R.string.models_loading : R.string.models_retry);
            if (choices != null) retry.setOnClickListener(v -> load(id, route));
            group.addView(retry);
        }
    }

    private void row(
            LinearLayout group,
            String route,
            Map<String, List<String>> choices,
            Scenario scenario,
            int title,
            int icon) {
        View row = getLayoutInflater().inflate(R.layout.agents_row, group, false);
        group.addView(row);
        ((ImageView) row.findViewById(R.id.row_icon)).setImageResource(icon);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        String current = ModelPreferences.preferences(this).chosen(scenario, route);
        String summary =
                current.isEmpty()
                        ? getString(R.string.models_default)
                        : ScenarioModels.label(current);
        if (choices != null && !current.isEmpty() && !ModelPicker.available(choices, current))
            summary = getString(R.string.models_unavailable, summary);
        if (scenario == Scenario.SUMMARIES) summary = getString(R.string.models_inactive, summary);
        TextView note = row.findViewById(R.id.row_note);
        note.setText(summary);
        note.setVisibility(View.VISIBLE);
        if (choices == null || choices.isEmpty() && current.isEmpty()) {
            row.setEnabled(false);
            return;
        }
        row.setOnClickListener(
                v -> {
                    if (!hasWindowFocus()) return;
                    String destination =
                            route.isEmpty()
                                    ? getString(R.string.live_on_phone)
                                    : ((TextView) findViewById(R.id.models_link_name))
                                            .getText()
                                            .toString();
                    picker =
                            new ModelPicker(
                                    this,
                                    title,
                                    destination,
                                    choices,
                                    current,
                                    value -> {
                                        if (!AssistActivity.unlocked(this)) return;
                                        ModelPreferences.save(this, scenario, route, value);
                                        render(group.getId(), route, choices);
                                    });
                    picker.show();
                });
    }
}
