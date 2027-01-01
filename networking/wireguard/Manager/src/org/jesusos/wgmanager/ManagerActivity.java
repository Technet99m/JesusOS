package org.jesusos.wgmanager;

import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import org.jesusos.wireguard.ManagerSession.Action;
import org.jesusos.wireguard.ManagerSession.Review;
import org.jesusos.wireguard.ManagerSession.Row;

/** Offline fixture. The Live app shares only {@link SessionActivity}. */
public final class ManagerActivity extends SessionActivity {
    @Override
    void render(String message, boolean error) {
        notice(message, error);
        profiles.removeAllViews();
        Review pending = session == null ? null : session.pending();
        findViewById(R.id.saved_group).setVisibility(pending == null ? View.VISIBLE : View.GONE);
        findViewById(R.id.editor).setVisibility(pending == null ? View.GONE : View.VISIBLE);
        findViewById(R.id.instructions).setVisibility(pending == null ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.import_title))
                .setText(pending == null ? R.string.import_title : R.string.review_title);
        if (pending != null || !message.isEmpty()) top();
        config.setVisibility(pending == null ? View.VISIBLE : View.GONE);
        validate.setVisibility(pending == null ? View.VISIBLE : View.GONE);
        save.setVisibility(pending == null ? View.GONE : View.VISIBLE);
        review.setVisibility(pending == null ? View.GONE : View.VISIBLE);
        if (pending != null) {
            review.setText(
                    getString(R.string.summary, pending.number, pending.peers, pending.routes));
        }
        config.setEnabled(session != null && pending == null);
        validate.setEnabled(session != null && pending == null);
        save.setEnabled(pending != null);
        discard.setEnabled(session != null);
        discard.setText(pending == null ? R.string.clear : R.string.discard);
        if (session != null) {
            for (Row row : session.rows()) renderRow(row, pending == null);
        }
        if (session != null && pending == null)
            findViewById(R.id.editor).setVisibility(View.VISIBLE);
        findViewById(R.id.empty)
                .setVisibility(
                        session != null && profiles.getChildCount() == 0
                                ? View.VISIBLE
                                : View.GONE);
    }

    private void renderRow(Row row, boolean enabled) {
        View card = getLayoutInflater().inflate(R.layout.profile, profiles, false);
        card.setTag(row);
        TextView name = card.findViewById(R.id.name);
        name.setText(getString(R.string.profile, row.number));
        TextView state = card.findViewById(R.id.state);
        switch (row.state) {
            case RUNNING:
                state.setTextColor(getColor(R.color.active));
                state.setText(getString(R.string.running, row.run));
                break;
            case FAILED:
            case BLOCKED:
                state.setTextColor(getColor(R.color.danger));
                state.setText(R.string.reserved);
                break;
            case STOPPED:
                state.setText(R.string.stopped);
                break;
            case UNREADABLE:
                state.setTextColor(getColor(R.color.danger));
                state.setText(R.string.unreadable);
                break;
            case UNAVAILABLE:
                state.setTextColor(getColor(R.color.danger));
                state.setText(R.string.unavailable);
                break;
        }
        bind(card, row, enabled, R.id.start, Action.START);
        bind(card, row, enabled, R.id.restart, Action.RESTART);
        bind(card, row, enabled, R.id.stop, Action.STOP);
        bind(card, row, enabled, R.id.delete, Action.DELETE);
        profiles.addView(card);
    }

    private void bind(View card, Row row, boolean enabled, int id, Action action) {
        Button button = card.findViewById(id);
        button.setVisibility(row.allows(action) ? View.VISIBLE : View.GONE);
        button.setEnabled(enabled);
        button.setContentDescription(getString(R.string.action, button.getText(), row.number));
        button.setOnClickListener(
                v -> {
                    if (!interactive() || session.pending() != null) return;
                    if (action == Action.DELETE) {
                        confirmDeletion(
                                getString(R.string.confirm_delete, row.number),
                                model ->
                                        model.act(row, Action.DELETE)
                                                ? R.string.deleted
                                                : R.string.changed);
                    } else {
                        submit(
                                model ->
                                        model.act(row, action)
                                                ? R.string.updated
                                                : R.string.changed);
                    }
                });
    }
}
