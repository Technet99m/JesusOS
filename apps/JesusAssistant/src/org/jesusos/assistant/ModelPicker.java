package org.jesusos.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.widget.CheckedTextView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Full-screen shortcut settings. Nothing is written until Save. */
final class ModelPicker extends Dialog {
    private final Map<String, List<String>> choices;
    private final LinearLayout models;
    private final LinearLayout efforts;
    private final TextView hint;
    private String model;
    private String effort;

    static boolean available(Map<String, List<String>> choices, String value) {
        if (value.isEmpty()) return true;
        List<String> levels = choices.get(ScenarioModels.base(value));
        String level = ScenarioModels.effort(value);
        return levels != null && (level.isEmpty() || levels.contains(level));
    }

    ModelPicker(
            Activity owner,
            int title,
            String route,
            Map<String, List<String>> choices,
            String current,
            Consumer<String> save) {
        super(owner, R.style.JosTheme);
        this.choices = choices;
        model = ScenarioModels.base(current);
        effort = ScenarioModels.effort(current);
        setContentView(R.layout.model_picker);
        findViewById(R.id.agents_back).setOnClickListener(v -> cancel());
        ((TextView) findViewById(R.id.picker_route))
                .setText(getContext().getString(R.string.models_model, route));
        ((TextView) findViewById(R.id.picker_title)).setText(title);
        models = findViewById(R.id.picker_models);
        efforts = findViewById(R.id.picker_efforts);
        hint = findViewById(R.id.picker_hint);
        addModel("", getContext().getString(R.string.models_default));
        for (String key : choices.keySet()) {
            addModel(key, ScenarioModels.label(key));
        }
        findViewById(R.id.picker_save)
                .setOnClickListener(
                        v -> {
                            String value = selection();
                            if (!available(choices, value)) return;
                            dismiss();
                            save.accept(value);
                        });
        showSelection();
    }

    private String selection() {
        if (model.isEmpty() || effort.isEmpty()) return model;
        int split = model.indexOf('|');
        return ScenarioModels.encode(model.substring(0, split), model.substring(split + 1), effort);
    }

    private void addModel(String key, String label) {
        CheckedTextView option =
                (CheckedTextView) getLayoutInflater().inflate(R.layout.model_option, models, false);
        option.setText(label);
        option.setTag(key);
        option.setOnClickListener(
                v -> {
                    if (model.equals(key)) return;
                    model = key;
                    effort = "";
                    showSelection();
                    ScrollView scroll = findViewById(R.id.picker_scroll);
                    scroll.post(
                            () -> {
                                int bottom =
                                        efforts.getBottom()
                                                + getContext()
                                                        .getResources()
                                                        .getDimensionPixelSize(R.dimen.jos_space_2);
                                int target =
                                        Math.min(efforts.getTop(), bottom - scroll.getHeight());
                                if (target > scroll.getScrollY()) scroll.smoothScrollTo(0, target);
                            });
                });
        models.addView(option);
    }

    private void showSelection() {
        for (int i = 0; i < models.getChildCount(); i++) {
            CheckedTextView option = (CheckedTextView) models.getChildAt(i);
            boolean selected = model.equals(option.getTag());
            option.setChecked(selected);
            option.setTextColor(
                    getContext().getColor(selected ? R.color.jos_accent : R.color.jos_text));
            option.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    0, 0, selected ? R.drawable.jos_ic_done : 0, 0);
        }
        efforts.removeAllViews();
        List<String> levels = choices.getOrDefault(model, List.of());
        boolean valid = available(choices, selection());
        findViewById(R.id.picker_save).setEnabled(valid);
        hint.setVisibility(valid && !levels.isEmpty() ? View.GONE : View.VISIBLE);
        hint.setText(
                !valid
                        ? R.string.models_stale
                        : model.isEmpty()
                                ? R.string.models_effort_project
                                : R.string.models_effort_fixed);
        if (levels.isEmpty() && (effort.isEmpty() || !choices.containsKey(model))) return;
        List<String> options = new ArrayList<>();
        options.add("");
        options.addAll(levels);
        int columns = getContext().getResources().getConfiguration().fontScale > 1.2f ? 2 : 3;
        for (int i = 0; i < options.size(); ) {
            LinearLayout row = new LinearLayout(getContext());
            efforts.addView(
                    row,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            int remaining = options.size() - i;
            int count = remaining == 4 ? 2 : Math.min(remaining, columns);
            for (int j = 0; j < count; j++) {
                String level = options.get(i++);
                CheckedTextView chip =
                        (CheckedTextView)
                                getLayoutInflater().inflate(R.layout.model_effort, row, false);
                chip.setText(
                        level.isEmpty()
                                ? getContext().getString(R.string.models_effort_default)
                                : "xhigh".equals(level)
                                        ? getContext().getString(R.string.models_extra_high)
                                        : Character.toUpperCase(level.charAt(0))
                                                + level.substring(1));
                chip.setTag(level);
                chip.setOnClickListener(
                        v -> {
                            effort = level;
                            showEffort();
                        });
                row.addView(chip);
            }
        }
        showEffort();
    }

    private void showEffort() {
        for (int i = 0; i < efforts.getChildCount(); i++) {
            LinearLayout row = (LinearLayout) efforts.getChildAt(i);
            for (int j = 0; j < row.getChildCount(); j++) {
                CheckedTextView chip = (CheckedTextView) row.getChildAt(j);
                boolean checked = effort.equals(chip.getTag());
                chip.setChecked(checked);
                chip.setBackgroundResource(
                        checked ? R.drawable.jos_button_primary : R.drawable.jos_button_secondary);
                chip.setTextColor(
                        getContext().getColor(checked ? R.color.jos_on_accent : R.color.jos_text));
            }
        }
        if (available(choices, selection())) {
            hint.setVisibility(View.GONE);
            findViewById(R.id.picker_save).setEnabled(true);
        }
    }
}
