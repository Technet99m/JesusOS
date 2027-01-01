package org.jesusos.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Searches a snapshot locally. Both actions hand the same conversation back to Agents. */
final class QuickHistory extends BaseAdapter {
    private static final String HIDE_FINISHED = "hide_finished";
    private final Dialog dialog;
    private final Consumer<QuickChat> open, promote;
    private List<QuickChat> visible = List.of();

    private static String environment(JSONObject response) throws Exception {
        Object id = response.get("environmentId");
        if (!(id instanceof String) || !ChatRoute.environment((String) id))
            throw new SecurityException();
        return (String) id;
    }

    static String environment(Context app) throws Exception {
        return environment(T3Runtime.call(app, "quickHistory", null, null));
    }

    /** Both clients use the same snapshot and in-place promotion. Null means unavailable. */
    static List<QuickChat> request(Context app, QuickChat promote) {
        try {
            if (promote != null) {
                return T3Runtime.call(app, "quickPromote", promote.threadId, null)
                                .getBoolean("promoted")
                        ? List.of()
                        : null;
            }
            JSONObject response = T3Runtime.call(app, "quickHistory", null, null);
            String env = environment(response), project = response.getString("projectName");
            JSONArray rows = response.getJSONArray("chats");
            List<QuickChat> chats = new ArrayList<>();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String id = row.getString("threadId");
                if (ChatRoute.handoff(env, id).isEmpty()) continue;
                chats.add(
                        new QuickChat(
                                env,
                                id,
                                row.getString("title"),
                                "",
                                row.getLong("updatedAt"),
                                project,
                                row.getBoolean("finished"),
                                row.optString("state")));
            }
            return chats;
        } catch (Exception unavailable) {
            return null;
        }
    }

    static Dialog show(
            Activity activity,
            List<QuickChat> chats,
            Consumer<QuickChat> open,
            Consumer<QuickChat> promote) {
        Dialog dialog = new Dialog(activity, R.style.JosTheme);
        dialog.setTitle(R.string.quick_chats);
        // The disposable phone is viewed through a mirrored display.
        if (!ProviderLoginSession.testEmulator()) {
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        dialog.getWindow().setDecorFitsSystemWindows(false);
        dialog.setContentView(R.layout.quick_history);
        dialog.findViewById(R.id.quick_root)
                .setOnApplyWindowInsetsListener(
                        (view, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.displayCutout()
                                                    | WindowInsets.Type.ime());
                            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                            return WindowInsets.CONSUMED;
                        });
        dialog.findViewById(R.id.quick_back).setOnClickListener(v -> dialog.dismiss());
        QuickHistory rows = new QuickHistory(dialog, open, promote);
        EditText search = dialog.findViewById(R.id.quick_search);
        ListView results = dialog.findViewById(R.id.quick_results);
        results.setItemsCanFocus(true);
        // Keep the search field in reach. The filter scrolls with the results above the keyboard.
        View header = dialog.getLayoutInflater().inflate(R.layout.quick_filter, results, false);
        results.addHeaderView(header);
        results.setAdapter(rows);
        SharedPreferences preferences = activity.getSharedPreferences("quick_history", 0);
        CheckBox hide = header.findViewById(R.id.quick_hide_finished);
        hide.setChecked(preferences.getBoolean(HIDE_FINISHED, false));
        TextView empty = header.findViewById(R.id.quick_empty);
        Runnable refresh =
                () -> {
                    String query = search.getText().toString();
                    rows.visible =
                            QuickChat.filter(
                                    chats, query, hide.isChecked(), System.currentTimeMillis());
                    if (rows.visible.isEmpty()) {
                        empty.setText(
                                chats.isEmpty()
                                        ? R.string.quick_empty
                                        : query.isBlank()
                                                ? R.string.quick_hidden
                                                : R.string.quick_no_matches);
                        empty.setVisibility(View.VISIBLE);
                    } else empty.setVisibility(View.GONE);
                    rows.notifyDataSetChanged();
                    results.setSelection(0);
                };
        refresh.run();
        hide.setOnCheckedChangeListener(
                (button, checked) -> {
                    preferences.edit().putBoolean(HIDE_FINISHED, checked).apply();
                    refresh.run();
                });
        search.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    public void afterTextChanged(Editable s) {
                        refresh.run();
                    }
                });
        dialog.show();
        return dialog;
    }

    private QuickHistory(Dialog dialog, Consumer<QuickChat> open, Consumer<QuickChat> promote) {
        this.dialog = dialog;
        this.open = open;
        this.promote = promote;
    }

    @Override
    public int getCount() {
        return visible.size();
    }

    @Override
    public QuickChat getItem(int position) {
        return visible.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View row, ViewGroup parent) {
        if (row == null) {
            row = dialog.getLayoutInflater().inflate(R.layout.quick_history_row, parent, false);
        }
        QuickChat chat = getItem(position);
        TextView title = row.findViewById(R.id.quick_title);
        title.setText(
                chat.title.isBlank()
                        ? row.getContext().getString(R.string.quick_untitled)
                        : chat.title);
        TextView preview = row.findViewById(R.id.quick_preview);
        preview.setText(chat.preview);
        preview.setVisibility(chat.preview.isBlank() ? View.GONE : View.VISIBLE);
        TextView details = row.findViewById(R.id.quick_details);
        String date =
                DateUtils.formatDateTime(
                        row.getContext(),
                        chat.updatedAt,
                        DateUtils.FORMAT_SHOW_DATE
                                | DateUtils.FORMAT_SHOW_TIME
                                | DateUtils.FORMAT_ABBREV_MONTH);
        details.setText(
                chat.projectName.isBlank()
                        ? date
                        : row.getContext()
                                .getString(R.string.quick_details, date, chat.projectName));
        row.findViewById(R.id.quick_open).setOnClickListener(v -> select(chat, open));
        row.findViewById(R.id.quick_promote).setOnClickListener(v -> select(chat, promote));
        return row;
    }

    private void select(QuickChat chat, Consumer<QuickChat> action) {
        if (!dialog.isShowing()) return;
        dialog.dismiss();
        action.accept(chat);
    }
}
