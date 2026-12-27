package org.jesusos.assistant;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jesusos.assistant.LocalThreads.State;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks before queuing a quoted draft, or one follow-up, for the emulator's linked test host. The
 * outbox holds one request, so each local thread keeps its own copy of the request it sent.
 */
final class LinkedPanel {
    private static final long CONSENT_MS = 30_000;
    private static final long REFRESH_MS = 1_000;

    /** Exactly what the consent screen shows. Exists only while that screen is in front. */
    private static final class Consent {
        final int localId;
        final String quote;
        final String instruction;
        final String threadId;
        final long deadline = SystemClock.elapsedRealtime() + CONSENT_MS;

        Consent(int localId, String quote, String instruction, String threadId) {
            this.localId = localId;
            this.quote = quote;
            this.instruction = instruction;
            this.threadId = threadId;
        }
    }

    private final Activity activity;
    private final LocalThreads book;
    private final BooleanSupplier interactive;
    private final SharedPreferences storage;
    private final ScrollView scroll;
    private final View section;
    private final EditText draft, followup;
    private final Runnable expire = this::cancel;
    private final Runnable tick = this::refresh;
    private Consent pending;
    // The selected local thread's saved request, or null.
    private JSONObject record;
    private boolean available, rendering;
    private int error;

    LinkedPanel(Activity activity, LocalThreads book, BooleanSupplier interactive) {
        this.activity = activity;
        this.book = book;
        this.interactive = interactive;
        storage = activity.getSharedPreferences("linked_threads", Context.MODE_PRIVATE);
        scroll = activity.findViewById(R.id.scroll);
        section = activity.findViewById(R.id.linked);
        draft = activity.findViewById(R.id.draft);
        followup = activity.findViewById(R.id.linked_followup);
        followup.setFilters(
                new InputFilter[] {new InputFilter.LengthFilter(LinkedOutbox.MAX_INSTRUCTION)});
        followup.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence text, int a, int b, int c) {}

                    @Override
                    public void onTextChanged(CharSequence text, int a, int b, int c) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        if (rendering || record == null || !interactive.getAsBoolean()) return;
                        try {
                            record.put("draft", text.toString());
                        } catch (JSONException impossible) {
                            throw new AssertionError(impossible);
                        }
                        storage.edit().putString(key(), record.toString()).apply();
                        show();
                    }
                });
        on(R.id.linked_review, () -> review(false));
        on(R.id.linked_followup_review, () -> review(true));
        on(R.id.linked_confirm, this::confirm);
        on(R.id.linked_cancel, this::cancel);
    }

    private void on(int id, Runnable action) {
        View button = activity.findViewById(id);
        // filterTouchesWhenObscured only covers the touched point, not a partly covered window.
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
                    if (interactive.getAsBoolean() && activity.hasWindowFocus()) action.run();
                });
    }

    boolean confirming() {
        return pending != null;
    }

    /** Drops an unanswered request. Nothing was queued. */
    void cancel() {
        section.removeCallbacks(expire);
        if (pending == null) return;
        pending = null;
        show();
    }

    void pause() {
        section.removeCallbacks(tick);
        cancel();
    }

    /** Rereads the outbox for the selected local thread. Repeats while its request is active. */
    void refresh() {
        section.removeCallbacks(tick);
        if (!interactive.getAsBoolean()) return;
        if (pending != null && pending.localId != book.currentId()) cancel();
        available = LinkedOutbox.available(activity);
        if (!available) cancel();
        JSONObject latest = available ? LinkedOutbox.latest(activity) : null;
        sync(latest);
        JSONObject next = load(key());
        SharedDraft context = book.context();
        // A reused local ID must not show an earlier thread's reply.
        if (next != null
                && (context == null || !next.optString("excerpt").equals(context.excerpt))) {
            next = null;
        }
        record = next;
        show();
        if (live(latest) && active(latest.optString("status"))) {
            section.postDelayed(tick, REFRESH_MS);
        }
    }

    /** Files the outbox's request under the local thread that sent it and forgets deleted ones. */
    private void sync(JSONObject latest) {
        SharedPreferences.Editor edit = storage.edit();
        for (String key : storage.getAll().keySet()) {
            if (book.ids().stream().noneMatch(id -> key.equals(Integer.toString(id)))) {
                edit.remove(key);
                continue;
            }
            JSONObject saved = load(key);
            if (saved == null || latest == null || !sent(saved, latest)) continue;
            JSONObject known = saved.optJSONObject("latest");
            if (known != null && known.toString().equals(latest.toString())) continue;
            try {
                edit.putString(key, saved.put("latest", latest).toString());
            } catch (JSONException impossible) {
                throw new AssertionError(impossible);
            }
        }
        edit.apply();
    }

    private static boolean sent(JSONObject saved, JSONObject latest) {
        // Identical quotes and instructions may be sent from different drafts.
        String id = latest.optString("id");
        return !id.isEmpty() && id.equals(saved.optString("requestId"));
    }

    private JSONObject load(String key) {
        try {
            String saved = storage.getString(key, null);
            return saved == null ? null : new JSONObject(saved);
        } catch (JSONException malformed) {
            return null;
        }
    }

    private String key() {
        return Integer.toString(book.currentId());
    }

    /** The last request this local thread sent, or null. */
    private JSONObject request() {
        return record == null ? null : record.optJSONObject("latest");
    }

    private boolean live(JSONObject latest) {
        JSONObject request = request();
        return request != null
                && latest != null
                && request.optString("id").equals(latest.optString("id"));
    }

    private static boolean active(String status) {
        return status.equals(LinkedOutbox.QUEUED)
                || status.equals(LinkedOutbox.CLAIMED)
                || status.equals(LinkedOutbox.RUNNING);
    }

    private boolean canStart() {
        JSONObject request = request();
        return available
                && book.context() != null
                && book.state() != State.CONFIRM
                && (request == null
                        // An unconfirmed request may have run, so this thread can't send another.
                        || (request.optString("status").equals(LinkedOutbox.FAILED)
                                && !request.optString("quote").isEmpty()));
    }

    private boolean canFollowUp() {
        JSONObject request = request();
        return available
                && book.context() != null
                && book.state() != State.CONFIRM
                && request != null
                && request.optString("status").equals(LinkedOutbox.COMPLETED)
                && !request.optString("quote").isEmpty()
                && !request.optString("threadId").isEmpty()
                && live(LinkedOutbox.latest(activity));
    }

    private void review(boolean followUp) {
        if (pending != null) return;
        refresh();
        String instruction = (followUp ? followup : draft).getText().toString().trim();
        if (!(followUp ? canFollowUp() : canStart())) return;
        String quote = followUp ? "" : book.context().excerpt;
        if (!LinkedOutbox.inScope(quote, instruction, followUp)) return;
        error = 0;
        pending =
                new Consent(
                        book.currentId(),
                        quote,
                        instruction,
                        followUp ? request().optString("threadId") : "");
        section.postDelayed(expire, CONSENT_MS);
        activity.getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        show();
        // Start at the top, so long text has to be scrolled past to reach Confirm.
        scroll.post(() -> scroll.scrollTo(0, section.getTop()));
    }

    private void confirm() {
        Consent consent = pending;
        if (consent == null) return;
        // One tap uses up the approval, whether or not the request can be queued.
        cancel();
        if (SystemClock.elapsedRealtime() >= consent.deadline) return;
        refresh();
        boolean followUp = !consent.threadId.isEmpty();
        if (consent.localId != book.currentId() || !(followUp ? canFollowUp() : canStart())) return;
        if (!submit(consent)) error = R.string.linked_not_queued;
        refresh();
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** Saves who is asking first, so a reply can always be matched to this local thread. */
    private boolean submit(Consent consent) {
        String key = key();
        String old = storage.getString(key, null);
        UUID requestId = UUID.randomUUID();
        try {
            JSONObject next =
                    new JSONObject()
                            .put("excerpt", book.context().excerpt)
                            .put("requestId", requestId.toString());
            if (request() != null) next.put("latest", request());
            // The outbox drops this reply once it holds the follow-up.
            if (!consent.threadId.isEmpty()) next.put("earlier", request().optString("reply"));
            if (storage.edit().putString(key, next.toString()).commit()
                    && LinkedOutbox.submit(
                            activity,
                            requestId,
                            consent.quote,
                            consent.instruction,
                            consent.threadId)) {
                return true;
            }
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
        storage.edit().putString(key, old).commit();
        return false;
    }

    /** Updates the views from what was last read. */
    void show() {
        boolean linked = available && book.context() != null;
        boolean confirming = pending != null;
        visible(section, linked);
        // Only the text being approved stays on screen.
        visible(R.id.local_compose, !confirming);
        visible(R.id.local_actions, !confirming);
        visible(R.id.linked_consent, confirming);
        text(R.id.linked_request, confirming ? describe(pending) : "");
        text(
                R.id.linked_disclosure,
                confirming
                        ? activity.getString(
                                pending.threadId.isEmpty()
                                        ? R.string.linked_disclosure_new
                                        : R.string.linked_disclosure_followup)
                        : "");

        boolean start = linked && !confirming && canStart();
        visible(R.id.linked_review, start);
        String quote = start ? book.context().excerpt : "";
        enable(
                R.id.linked_review,
                start && LinkedOutbox.inScope(quote, book.draft().trim(), false));
        String scope = "";
        if (start) {
            scope =
                    LinkedOutbox.LAB_QUOTE.equals(quote)
                            ? activity.getString(
                                    R.string.linked_scope, LinkedOutbox.LAB_INSTRUCTION)
                            : activity.getString(
                                    R.string.linked_scope_quote, LinkedOutbox.LAB_QUOTE);
        }
        optional(R.id.linked_scope, scope);

        JSONObject request = linked && !confirming ? request() : null;
        String status = request == null ? "" : status(request);
        if (linked && !confirming && error != 0) status = activity.getString(error);
        // Until the outbox holds the follow-up, the first reply is still the latest one.
        String earlier =
                request != null && sent(record, request) ? record.optString("earlier") : "";
        optional(
                R.id.linked_earlier,
                earlier.isEmpty() ? "" : activity.getString(R.string.linked_earlier, earlier));
        optional(R.id.linked_status, status);
        String reply = request == null ? "" : request.optString("reply");
        optional(
                R.id.linked_reply,
                reply.isEmpty() ? "" : activity.getString(R.string.linked_reply, reply));
        String thread = request == null ? "" : request.optString("threadId");
        optional(
                R.id.linked_thread,
                thread.isEmpty()
                        ? ""
                        : activity.getString(
                                        R.string.linked_thread, thread, request.optString("link"))
                                .trim());

        boolean follow = request != null && canFollowUp();
        String text = follow ? record.optString("draft") : "";
        visible(followup, follow);
        optional(
                R.id.linked_followup_scope,
                follow
                        ? activity.getString(R.string.linked_scope, LinkedOutbox.LAB_FOLLOW_UP)
                        : "");
        visible(R.id.linked_followup_review, follow);
        enable(R.id.linked_followup_review, LinkedOutbox.inScope("", text.trim(), true));
        if (!text.contentEquals(followup.getText())) {
            rendering = true;
            followup.setText(text);
            followup.setSelection(followup.length());
            rendering = false;
        }
    }

    /** Clears a failure message when the user moves on to other text. */
    void clearError() {
        error = 0;
    }

    private String describe(Consent consent) {
        return consent.threadId.isEmpty()
                ? activity.getString(
                        R.string.linked_consent_new, consent.quote, consent.instruction)
                : activity.getString(
                        R.string.linked_consent_followup, consent.threadId, consent.instruction);
    }

    private String status(JSONObject request) {
        int label;
        switch (request.optString("status")) {
            case LinkedOutbox.QUEUED:
                label = R.string.linked_queued;
                break;
            case LinkedOutbox.CLAIMED:
                label = R.string.linked_claimed;
                break;
            case LinkedOutbox.RUNNING:
                label = R.string.linked_running;
                break;
            case LinkedOutbox.COMPLETED:
                label = R.string.linked_completed;
                break;
            case LinkedOutbox.FAILED:
                label = R.string.linked_failed;
                break;
            case LinkedOutbox.UNCONFIRMED:
                label = R.string.linked_unconfirmed;
                break;
            default:
                label = R.string.linked_unknown;
        }
        return activity.getString(
                R.string.linked_status,
                activity.getString(label),
                request.optString("instruction"));
    }

    private void optional(int id, String value) {
        text(id, value);
        visible(id, !value.isEmpty());
    }

    private void text(int id, String value) {
        TextView view = activity.findViewById(id);
        // Setting the same text again would repeat it in a screen reader.
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void enable(int id, boolean enabled) {
        View view = activity.findViewById(id);
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.5f);
    }

    private void visible(int id, boolean shown) {
        visible(activity.findViewById(id), shown);
    }

    private static void visible(View view, boolean shown) {
        view.setVisibility(shown ? View.VISIBLE : View.GONE);
    }
}
