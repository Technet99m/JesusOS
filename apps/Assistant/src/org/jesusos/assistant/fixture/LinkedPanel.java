package org.jesusos.assistant.fixture;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.Selection;
import android.text.Spannable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jesusos.assistant.fixture.linked.Destination;
import org.jesusos.assistant.fixture.linked.LinkedThreads;
import org.jesusos.assistant.fixture.linked.LinkedThreads.Call;
import org.jesusos.assistant.fixture.linked.LinkedThreads.LinkedThread;
import org.jesusos.assistant.fixture.linked.LinkedThreads.State;
import org.jesusos.assistant.fixture.linked.LinkedThreads.Step;
import org.jesusos.assistant.fixture.linked.PreferencesRequestStore;
import org.jesusos.assistant.fixture.linked.Quote;
import org.jesusos.assistant.fixture.linked.SimulatedT3;
import org.jesusos.assistant.fixture.linked.T3Transport.Reply;

/** The linked T3 part of the panel. The host is simulated in this process and has no network. */
final class LinkedPanel {
    private static final String COMPOSE = "compose";
    private static final String FARM = "render-farm";
    private static final Destination OS = new Destination(FARM, "jesusos");
    private static final Destination WEB = new Destination(FARM, "website");
    private static final String SAMPLE_LINK =
            "https://reader@forum.example/t/render-notes?utm_source=mail&id=42#reply-42";
    private static final int REPLY_MS = 3000;

    // These outlive the activity, so a reply is saved even after the panel closes.
    private static final SimulatedT3 HOST = new SimulatedT3();
    private static final String SESSION = HOST.sessionId();
    private static final ScheduledExecutorService WORKER =
            Executors.newSingleThreadScheduledExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static LinkedPanel visible;
    private static boolean offline;

    static {
        HOST.addProject(OS);
        HOST.addProject(WEB);
    }

    private final Activity activity;
    private final BooleanSupplier unlocked;
    private final Runnable changed;
    private final LinkedThreads book;
    private final SharedPreferences storage;
    private final TextView comment;
    private final EditText instruction;
    private final RadioGroup projects;
    // Empty when closed, COMPOSE, or the launch request ID of the open thread.
    private String open;
    // Unsent text for COMPOSE and for follow-ups, by the same key.
    private final Map<String, String> drafts = new HashMap<>();
    private String project;
    private Quote quote;
    private boolean rendering;

    /** Throws IllegalArgumentException if saved requests are malformed. */
    LinkedPanel(Activity activity, BooleanSupplier unlocked, Runnable changed) {
        this.activity = activity;
        this.unlocked = unlocked;
        this.changed = changed;
        book = PreferencesRequestStore.open(activity);
        storage = activity.getSharedPreferences("linked-panel-v1", Context.MODE_PRIVATE);
        open = storage.getString("open", "");
        for (LinkedThread thread : book.threads()) {
            drafts.put(id(thread), storage.getString("draft." + id(thread), ""));
        }
        drafts.put(COMPOSE, storage.getString("draft." + COMPOSE, ""));
        project = storage.getString("project", "");
        String text = storage.getString("quote", "");
        quote = text.isEmpty() ? null : new Quote(text, storage.getString("link", ""));
        if (!open.isEmpty() && !open.equals(COMPOSE) && current() == null) {
            open = "";
        }

        comment = activity.findViewById(R.id.linked_comment);
        instruction = activity.findViewById(R.id.linked_instruction);
        projects = activity.findViewById(R.id.linked_projects);
        ((TextView) activity.findViewById(R.id.linked_source))
                .setText(activity.getString(R.string.linked_source, SAMPLE_LINK));
        instruction.setFilters(
                new InputFilter[] {new InputFilter.LengthFilter(LinkedThreads.MAX_INSTRUCTION)});
        instruction.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void onTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        if (!rendering && unlocked.getAsBoolean()) {
                            drafts.put(open, text.toString());
                            save();
                            showReview();
                        }
                    }
                });
        projects.setOnCheckedChangeListener(
                (group, id) -> {
                    if (!rendering && unlocked.getAsBoolean()) {
                        project =
                                id == R.id.linked_project_os
                                        ? OS.projectId
                                        : id == R.id.linked_project_web ? WEB.projectId : "";
                        save();
                        showReview();
                    }
                });
        on(R.id.linked_quote, this::quoteSelection);
        on(R.id.linked_review, this::review);
        on(R.id.linked_send, () -> start(false));
        on(R.id.linked_check, () -> start(true));
        on(R.id.linked_cancel, this::cancel);
        on(R.id.linked_forget, this::confirmForget);
    }

    private void on(int id, Runnable action) {
        activity.findViewById(id)
                .setOnClickListener(
                        view -> {
                            if (unlocked.getAsBoolean()) {
                                action.run();
                            }
                        });
    }

    boolean isOpen() {
        return !open.isEmpty();
    }

    void resume() {
        visible = this;
    }

    void pause() {
        if (visible == this) {
            visible = null;
        }
    }

    /** Leaves the linked view. A sent request continues and its result is saved. */
    void close() {
        show("");
    }

    /** Returns false when there is no room for another thread. */
    boolean compose() {
        if (book.threads().size() >= LinkedThreads.MAX_THREADS) {
            toast(R.string.linked_full);
            return false;
        }
        show(COMPOSE);
        return true;
    }

    private void show(String next) {
        if (!open.equals(next)) {
            open = next;
            // Persist the selected view before exposing it. A process death
            // immediately after navigation must not reopen the thread picker.
            if (!snapshot().commit()) toast(R.string.linked_not_saved);
        }
    }

    // Unsent input only. Requests are saved synchronously by PreferencesRequestStore.
    private void save() {
        snapshot().apply();
    }

    private SharedPreferences.Editor snapshot() {
        SharedPreferences.Editor edit = storage.edit().clear();
        drafts.forEach((key, text) -> edit.putString("draft." + key, text));
        return edit.putString("open", open)
                .putString("project", project)
                .putString("quote", quote == null ? "" : quote.text)
                .putString("link", quote == null ? "" : quote.permalink);
    }

    private String draft() {
        return drafts.getOrDefault(open, "");
    }

    private LinkedThread current() {
        for (LinkedThread thread : book.threads()) {
            if (id(thread).equals(open)) {
                return thread;
            }
        }
        return null;
    }

    private static String id(LinkedThread thread) {
        return thread.steps().get(0).requestId;
    }

    private void quoteSelection() {
        int from = Math.min(comment.getSelectionStart(), comment.getSelectionEnd());
        int to = Math.max(comment.getSelectionStart(), comment.getSelectionEnd());
        if (from < 0 || from == to) {
            toast(R.string.linked_select_first);
            return;
        }
        try {
            quote = new Quote(comment.getText().subSequence(from, to).toString(), SAMPLE_LINK);
        } catch (IllegalArgumentException invalid) {
            toast(R.string.linked_invalid);
            return;
        }
        Selection.removeSelection((Spannable) comment.getText());
        comment.clearFocus();
        save();
        changed.run();
    }

    private void review() {
        try {
            LinkedThread thread = current();
            if (thread == null) {
                Destination to = new Destination(FARM, project);
                LinkedThread created = book.create(to, quote, draft());
                drafts.remove(COMPOSE);
                project = "";
                quote = null;
                show(id(created));
            } else {
                book.followUp(thread, draft());
                drafts.remove(open);
                save();
            }
        } catch (IllegalArgumentException invalid) {
            toast(R.string.linked_invalid);
        } catch (IllegalStateException unsaved) {
            toast(R.string.linked_not_saved);
        }
        changed.run();
    }

    private void start(boolean lookup) {
        LinkedThread thread = current();
        try {
            String session = HOST.sessionId();
            Call call = lookup ? book.check(thread, session) : book.send(thread, session);
            if (call != null) {
                LinkedThreads requests = book;
                // Cancelling during this delay stops the call before it reaches the host.
                WORKER.schedule(
                        () -> {
                            Reply reply = call.run(HOST);
                            MAIN.post(
                                    () -> {
                                        requests.finish(call, reply);
                                        if (visible != null && visible.unlocked.getAsBoolean()) {
                                            visible.changed.run();
                                        }
                                    });
                        },
                        REPLY_MS,
                        TimeUnit.MILLISECONDS);
            }
        } catch (IllegalStateException unsaved) {
            toast(R.string.linked_not_sent);
        }
        changed.run();
    }

    private void cancel() {
        if (!book.cancel(current())) {
            toast(R.string.linked_not_saved);
        }
        changed.run();
    }

    private void confirmForget() {
        LinkedThread thread = current();
        new AlertDialog.Builder(activity)
                .setMessage(R.string.linked_forget_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(
                        R.string.linked_forget,
                        (dialog, button) -> {
                            if (unlocked.getAsBoolean() && thread == current()) {
                                if (!book.forget(thread)) {
                                    toast(R.string.linked_not_saved);
                                }
                                drafts.remove(open);
                                close();
                                changed.run();
                            }
                        })
                .show();
    }

    /** Lists linked threads. The caller leaves any local thread before the panel opens. */
    void addThreads(Menu menu, Runnable leaveLocal) {
        for (LinkedThread thread : book.threads()) {
            String title = thread.steps().get(0).instruction.split("\n", 2)[0];
            if (title.codePointCount(0, title.length()) > 24) {
                title = title.substring(0, title.offsetByCodePoints(0, 23)) + "…";
            }
            menu.add(
                            activity.getString(
                                    R.string.linked_label,
                                    activity.getString(R.string.farm),
                                    projectName(thread.destination),
                                    title))
                    .setCheckable(true)
                    .setChecked(id(thread).equals(open))
                    .setOnMenuItemClickListener(
                            item -> {
                                if (unlocked.getAsBoolean() && book.threads().contains(thread)) {
                                    leaveLocal.run();
                                    show(id(thread));
                                    changed.run();
                                }
                                return true;
                            });
        }
    }

    /** Test conditions for the simulated host. They reset when the process ends. */
    void addSimulation(Menu menu) {
        menu.add(R.string.linked_sim_offline)
                .setCheckable(true)
                .setChecked(offline)
                .setOnMenuItemClickListener(
                        item -> {
                            offline = !offline;
                            HOST.setOffline(FARM, offline);
                            return true;
                        });
        boolean signedOut = HOST.sessionId() == null;
        menu.add(R.string.linked_sim_signed_out)
                .setCheckable(true)
                .setChecked(signedOut)
                .setOnMenuItemClickListener(
                        item -> {
                            HOST.setSession(signedOut ? SESSION : null);
                            return true;
                        });
        menu.add(R.string.linked_sim_lost)
                .setOnMenuItemClickListener(
                        item -> {
                            HOST.failNext(SimulatedT3.Fault.DROP_REPLY);
                            return true;
                        });
    }

    void render() {
        LinkedThread thread = current();
        boolean composing = thread == null;
        visible(R.id.linked_compose, composing);
        visible(R.id.linked_saved, !composing);
        boolean followUp =
                !composing
                        && thread.steps().get(0).state() == State.ACCEPTED
                        && closed(thread.latest())
                        && thread.steps().size() < LinkedThreads.MAX_STEPS;
        visible(R.id.linked_input, composing || followUp);
        instruction.setHint(composing ? R.string.linked_instruction : R.string.linked_followup);
        rendering = true;
        if (!draft().contentEquals(instruction.getText())) {
            instruction.setText(draft());
            instruction.setSelection(instruction.length());
        }
        int checked =
                project.equals(OS.projectId)
                        ? R.id.linked_project_os
                        : project.equals(WEB.projectId) ? R.id.linked_project_web : View.NO_ID;
        if (projects.getCheckedRadioButtonId() != checked) {
            projects.check(checked);
        }
        rendering = false;
        text(
                R.id.linked_preview,
                quote == null ? activity.getString(R.string.linked_no_quote) : describe(quote));
        showReview();
        if (!composing) {
            showRequest(thread);
        }
    }

    private void showReview() {
        Button review = activity.findViewById(R.id.linked_review);
        boolean chosen = !open.equals(COMPOSE) || (quote != null && !project.isEmpty());
        review.setEnabled(chosen && !draft().trim().isEmpty());
        review.setAlpha(review.isEnabled() ? 1f : 0.5f);
    }

    private void showRequest(LinkedThread thread) {
        List<Step> steps = thread.steps();
        StringBuilder request =
                new StringBuilder(
                        activity.getString(
                                R.string.linked_request,
                                activity.getString(R.string.farm),
                                projectName(thread.destination),
                                steps.get(0).instruction,
                                describe(thread.quote)));
        for (Step step : steps.subList(1, steps.size())) {
            request.append(activity.getString(R.string.linked_request_followup, step.instruction));
        }
        if (!thread.threadLink().isEmpty()) {
            request.append(activity.getString(R.string.linked_request_thread, thread.threadLink()));
        }
        text(R.id.linked_request, request);

        Step step = thread.latest();
        State state = step.state();
        String status = activity.getString(status(step));
        if (step.maybeDelivered()
                && (state == State.OFFLINE || state == State.REVOKED || state == State.FAILED)) {
            status += " " + activity.getString(R.string.linked_maybe);
        }
        text(R.id.linked_status, status);
        boolean closed = closed(step);
        ((Button) activity.findViewById(R.id.linked_send))
                .setText(state == State.READY ? R.string.send : R.string.retry);
        visible(R.id.linked_send, !closed && state != State.SENDING && state != State.SESSION_LOST);
        visible(
                R.id.linked_check,
                !closed
                        && steps.size() == 1
                        && step.maybeDelivered()
                        && state != State.SENDING
                        && state != State.SESSION_LOST);
        visible(R.id.linked_cancel, !closed);
        visible(R.id.linked_forget, closed);
    }

    private static boolean closed(Step step) {
        return step.state() == State.ACCEPTED || step.state() == State.CANCELLED;
    }

    private static int status(Step step) {
        switch (step.state()) {
            case READY:
                return R.string.linked_ready;
            case SENDING:
                return R.string.linked_sending;
            case ACCEPTED:
                return R.string.linked_accepted;
            case UNCERTAIN:
                return R.string.linked_uncertain;
            case OFFLINE:
                return R.string.linked_offline;
            case REVOKED:
                return R.string.linked_revoked;
            case FAILED:
                return R.string.linked_failed;
            case SESSION_LOST:
                return R.string.linked_session_lost;
            default:
                return step.maybeDelivered()
                        ? R.string.linked_cancelled_maybe
                        : R.string.linked_cancelled;
        }
    }

    private String describe(Quote value) {
        return activity.getString(
                R.string.linked_quoted,
                value.text,
                value.permalink.isEmpty()
                        ? activity.getString(R.string.linked_no_link)
                        : value.permalink);
    }

    private String projectName(Destination destination) {
        return destination.equals(OS)
                ? activity.getString(R.string.linked_project_os)
                : destination.equals(WEB)
                        ? activity.getString(R.string.linked_project_web)
                        : destination.projectId;
    }

    private void visible(int id, boolean show) {
        activity.findViewById(id).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void text(int id, CharSequence value) {
        ((TextView) activity.findViewById(id)).setText(value);
    }

    private void toast(int message) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }
}
