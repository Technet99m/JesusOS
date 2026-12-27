package org.jesusos.assistant;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.Formatter;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks an agent about one text or one file that another app shared. The share stays in memory and
 * is dropped when the user leaves. Only a tap on Send, on this unlocked and uncovered screen, sends
 * it. The answer then appears here, and leaving hands it over to Agents.
 */
public final class SendToAgentActivity extends Activity {
    private static final long SETTLE_MS = 500;
    // ReplyStream refuses a longer request line. This leaves room for what it adds.
    private static final int MAX_ENCODED = 470 * 1024;

    /** Survives a rebuilt screen, for example after the text size changed. Never on disk. */
    private static final class Held {
        SendToAgentReader reader;
        SendToAgentReader.Shared shared;
        SendToAgentRun run;
        JSONObject peer;
        String request = "";
        boolean remote;
        int notice, readFailure;

        /** A read may finish between detaching the old screen and attaching its replacement. */
        void retainRead(SendToAgentReader.Shared result, int refusal) {
            reader = null;
            shared = result;
            readFailure = refusal;
        }
    }

    private Held held;
    private EditText request;
    private RadioGroup targets;
    private boolean built, resumed;
    // Send works only once what it would do has been on screen for a moment.
    private long settledAt;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        Intent intent = getIntent();
        setIntent(new Intent());
        // Even a locked replacement must release the reader and any in-flight run.
        held = (Held) getLastNonConfigurationInstance();
        if (!AssistActivity.unlocked(this)) return;
        if (!RuntimeProduct.owner(this)) {
            refuse(R.string.send_to_agent_unavailable);
            return;
        }
        if (held == null) {
            // Android restarted the app, and an old share isn't read again.
            if (state != null) {
                finish();
                return;
            }
            held = new Held();
            try {
                held.shared = SendToAgentReader.text(intent);
                if (held.shared == null) held.reader = SendToAgentReader.file(this, intent);
            } catch (SendToAgentReader.Refused refused) {
                refuse(refused.message);
                return;
            }
            if (held.reader != null) held.reader.start(this::onRead);
        } else if (held.readFailure != 0) {
            refuse(held.readFailure);
            return;
        } else if (held.reader != null) {
            held.reader.listen(this::onRead);
        }
        build();
        if (held.run != null) held.run.listen(this::render);
        render();
    }

    private void build() {
        setContentView(R.layout.send_to_agent);
        fitSystemBars();
        request = findViewById(R.id.send_to_agent_request);
        targets = findViewById(R.id.send_to_agent_targets);
        request.setText(held.request);
        ((RadioButton) findViewById(R.id.send_to_agent_machine)).setChecked(held.remote);
        rejectCoveredTouches(findViewById(R.id.send_to_agent_phone));
        rejectCoveredTouches(findViewById(R.id.send_to_agent_machine));
        targets.setOnCheckedChangeListener(
                (group, id) -> {
                    boolean remote = id == R.id.send_to_agent_machine;
                    if (held == null || held.remote == remote) return;
                    held.remote = remote;
                    held.notice = 0;
                    settle();
                    render();
                });
        on(R.id.send_to_agent_send, this::send);
        on(
                R.id.send_to_agent_again,
                () -> {
                    if (held.run == null || !held.run.canRetry()) return;
                    settle();
                    held.run.retry();
                    render();
                });
        on(
                R.id.send_to_agent_open_chat,
                () -> {
                    if (held.run == null || held.run.state.threadId.isEmpty()) return;
                    held.run.openChat(this);
                    held.run = null;
                    finish();
                });
        // Stopping and closing are always safe.
        findViewById(R.id.send_to_agent_stop)
                .setOnClickListener(
                        view -> {
                            if (held == null || held.run == null) return;
                            held.run.stop();
                            render();
                        });
        findViewById(R.id.send_to_agent_close).setOnClickListener(view -> finish());
        built = true;
    }

    private void refuse(int message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        finish();
    }

    private void onRead(SendToAgentReader.Shared shared, int refusal) {
        held.reader = null;
        if (shared == null) {
            refuse(refusal);
            return;
        }
        held.shared = shared;
        settle();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = AssistActivity.unlocked(this);
        if (!resumed || !built) return;
        if (held.run == null) choosePeer();
        settle();
        render();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) settle();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Also when the phone locks.
        if (!isChangingConfigurations() && !isFinishing()) finish();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        if (!built || held == null || isFinishing()) return null;
        Held next = held;
        next.request = request.getText().toString();
        if (next.reader != null) next.reader.listen(next::retainRead);
        if (next.run != null) next.run.listen(null);
        // The next screen owns it now, so onDestroy doesn't drop it.
        held = null;
        return next;
    }

    @Override
    public void finish() {
        leave();
        super.finish();
    }

    @Override
    protected void onDestroy() {
        leave();
        super.onDestroy();
    }

    /** Drops a share that wasn't sent, and lets a run go on without this screen. */
    private void leave() {
        Held last = held;
        held = null;
        if (built) {
            ((ImageView) findViewById(R.id.send_to_agent_picture)).setImageDrawable(null);
            request.setText("");
        }
        if (last == null) return;
        if (last.reader != null) last.reader.cancel();
        if (last.run != null) last.run.leave();
        if (last.shared != null) last.shared.wipe();
    }

    // Destination

    /** The phone unless the user picks the paired machine here. */
    private void choosePeer() {
        JSONObject now = usable(PeerSettings.selected(this));
        if (held.remote && !same(held.peer, now)) {
            held.remote = false;
            held.notice = R.string.send_to_agent_moved;
        }
        held.peer = now;
    }

    private static JSONObject usable(JSONObject peer) {
        return peer == null || peer.isNull("environmentId") || environment(peer).isEmpty()
                ? null
                : peer;
    }

    private static String environment(JSONObject peer) {
        return peer.optString("environmentId");
    }

    private boolean takesFiles(JSONObject peer) {
        return held.shared == null || !held.shared.file() || peer.optBoolean("attachments");
    }

    private boolean same(JSONObject shown, JSONObject now) {
        return shown != null
                && now != null
                && environment(shown).equals(environment(now))
                && shown.optString("routeId").equals(now.optString("routeId"))
                && shown.optString("projectId").equals(now.optString("projectId"))
                && takesFiles(now);
    }

    private String machine(JSONObject peer) {
        // The other machine chose these names.
        String label = label(peer, "label");
        String project = label(peer, "project");
        if (label.isEmpty()) label = getString(R.string.send_to_agent_machine_unnamed);
        return project.isEmpty()
                ? label
                : getString(R.string.send_to_agent_machine, label, project);
    }

    private static String label(JSONObject peer, String key) {
        String text = peer.isNull(key) ? "" : SendToAgentInput.clean(peer.optString(key));
        return SendToAgentInput.head(text.replaceAll("\\s+", " ").trim(), 60);
    }

    // Sending

    private void settle() {
        settledAt = SystemClock.uptimeMillis() + SETTLE_MS;
    }

    private boolean ready() {
        return resumed
                && held != null
                && !isFinishing()
                && hasWindowFocus()
                && SystemClock.uptimeMillis() >= settledAt
                && AssistActivity.unlocked(this);
    }

    private void on(int id, Runnable action) {
        View button = findViewById(id);
        rejectCoveredTouches(button);
        button.setOnClickListener(
                view -> {
                    if (ready()) action.run();
                });
    }

    /** filterTouchesWhenObscured only covers the touched point, not a partly covered window. */
    private static void rejectCoveredTouches(View target) {
        target.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.cancelPendingInputEvents();
                    view.setPressed(false);
                    return true;
                });
    }

    private void send() {
        SendToAgentReader.Shared shared = held.shared;
        if (shared == null || held.run != null) return;
        String asked = SendToAgentInput.clean(request.getText().toString()).trim();
        if (SendToAgentInput.blank(asked)) {
            show(R.string.send_to_agent_missing);
            return;
        }
        String message = SendToAgentInput.message(asked, shared.text);
        if (SendToAgentInput.bytes(message) > SendToAgentInput.MAX_MESSAGE) {
            show(R.string.send_to_agent_message_long);
            return;
        }
        boolean remote = held.remote;
        choosePeer();
        // The destination on screen isn't the real one any more, so the user has to look again.
        if (remote && !held.remote) {
            settle();
            render();
            return;
        }
        try {
            JSONObject out =
                    new JSONObject()
                            .put(
                                    "environmentId",
                                    remote ? environment(held.peer) : LiveReplyState.LOCAL)
                            .put("threadId", "")
                            .put("routeId", remote ? held.peer.getString("routeId") : null)
                            .put("commandId", UUID.randomUUID().toString())
                            .put("messageId", UUID.randomUUID().toString())
                            .put("text", message);
            if (shared.file()) {
                JSONObject file =
                        new JSONObject()
                                .put("name", shared.name)
                                .put("mimeType", shared.type)
                                .put("data", Base64.encodeToString(shared.data, Base64.NO_WRAP));
                out.put("context", new JSONObject().put("file", file));
                // Encoding makes some files much longer than others.
                if (SendToAgentInput.bytes(out.toString()) > MAX_ENCODED) {
                    show(R.string.send_to_agent_encoded_large);
                    return;
                }
            }
            String machine = remote ? machine(held.peer) : getString(R.string.send_to_agent_phone);
            SendToAgentRun run = new SendToAgentRun(this, out, asked, machine, remote);
            run.listen(this::render);
            run.dispatch();
            held.run = run;
        } catch (JSONException | RuntimeException failed) {
            // Not logged, because the message can quote the share.
            show(R.string.send_to_agent_unsent);
            return;
        }
        held.notice = 0;
        request.clearFocus();
        getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        render();
        ScrollView scroll = findViewById(R.id.send_to_agent_scroll);
        View turn = findViewById(R.id.send_to_agent_turn);
        scroll.post(() -> scroll.smoothScrollTo(0, turn.getTop()));
    }

    // Views

    private void show(int message) {
        held.notice = message;
        render();
    }

    private void render() {
        if (!built || held == null) return;
        if (held.run != null && held.run.unsent) {
            // It never became a message, so the request can be edited and sent as a new one.
            held.notice =
                    held.run.stopping
                            ? R.string.send_to_agent_unsent_stopped
                            : reason(held.run.state, R.string.send_to_agent_unsent);
            held.run.leave();
            held.run = null;
            choosePeer();
            settle();
        }
        SendToAgentRun run = held.run;
        SendToAgentReader.Shared shared = held.shared;
        visible(R.id.send_to_agent_opening, shared == null);
        visible(R.id.send_to_agent_shared, shared != null);
        visible(R.id.send_to_agent_bottom, shared != null);
        if (shared != null) renderShared(shared);
        renderTargets(run);
        visible(R.id.send_to_agent_compose, run == null);
        visible(R.id.send_to_agent_turn, run != null);
        visible(R.id.send_to_agent_status, run != null);
        visible(R.id.send_to_agent_actions, run != null);
        int notice = held.notice;
        if (run != null) {
            notice = notice(run);
            renderRun(run);
        }
        text(R.id.send_to_agent_notice, notice == 0 ? "" : getString(notice));
        visible(R.id.send_to_agent_notice, notice != 0);
        // Only while text is on its way. A deliberate lock still closes this screen.
        findViewById(R.id.send_to_agent_scroll).setKeepScreenOn(run != null && run.state.running());
    }

    private void renderShared(SendToAgentReader.Shared shared) {
        boolean file = shared.file();
        text(
                R.id.send_to_agent_shared_label,
                getString(
                        file
                                ? R.string.send_to_agent_file_label
                                : R.string.send_to_agent_text_label));
        visible(R.id.send_to_agent_name, file);
        visible(R.id.send_to_agent_details, file);
        visible(R.id.send_to_agent_picture, shared.picture != null);
        String body = file ? shared.excerpt : shared.text;
        visible(R.id.send_to_agent_text, body != null);
        text(R.id.send_to_agent_text, body == null ? "" : body);
        String note = "";
        if (file) {
            text(R.id.send_to_agent_name, shared.name);
            text(
                    R.id.send_to_agent_details,
                    getString(
                            R.string.send_to_agent_details,
                            getString(kind(shared.type)),
                            Formatter.formatShortFileSize(this, shared.data.length)));
            ImageView picture = findViewById(R.id.send_to_agent_picture);
            if (shared.picture != null && picture.getDrawable() == null)
                picture.setImageBitmap(shared.picture);
            if (shared.picture != null) note = getString(R.string.send_to_agent_note_picture);
            else if (shared.excerpt == null) note = getString(R.string.send_to_agent_note_pdf);
            if (shared.cut) note = getString(R.string.send_to_agent_note_cut);
            if (shared.hidden)
                note = (note + "\n" + getString(R.string.send_to_agent_note_hidden)).trim();
        }
        text(R.id.send_to_agent_note, note);
        visible(R.id.send_to_agent_note, !note.isEmpty());
    }

    private static int kind(String type) {
        switch (type) {
            case SendToAgentInput.JPEG:
                return R.string.send_to_agent_type_jpeg;
            case SendToAgentInput.PNG:
                return R.string.send_to_agent_type_png;
            case SendToAgentInput.PDF:
                return R.string.send_to_agent_type_pdf;
            default:
                return R.string.send_to_agent_type_text;
        }
    }

    private void renderTargets(SendToAgentRun run) {
        JSONObject peer = held.peer;
        boolean choice = run == null && held.shared != null && peer != null;
        visible(R.id.send_to_agent_where, choice);
        if (choice) {
            boolean allowed = takesFiles(peer);
            text(R.id.send_to_agent_machine, machine(peer));
            findViewById(R.id.send_to_agent_machine).setEnabled(allowed);
            visible(R.id.send_to_agent_no_files, !allowed);
            text(
                    R.id.send_to_agent_no_files,
                    allowed ? "" : getString(R.string.send_to_agent_no_files, machine(peer)));
        }
        int target = held.remote ? R.id.send_to_agent_machine : R.id.send_to_agent_phone;
        if (targets.getCheckedRadioButtonId() != target) targets.check(target);
        String line;
        if (run == null) {
            line =
                    held.remote
                            ? getString(R.string.send_to_agent_to_machine, machine(peer))
                            : getString(R.string.send_to_agent_to_phone);
        } else {
            line = run.state.running() ? getString(R.string.send_to_agent_leave) : run.machine;
        }
        text(R.id.send_to_agent_destination, line);
    }

    private void renderRun(SendToAgentRun run) {
        LiveReplyState state = run.state;
        text(R.id.send_to_agent_question, run.question);
        CharSequence answer = styled(state.answer());
        text(R.id.send_to_agent_reply, answer);
        visible(R.id.send_to_agent_reply, answer.length() > 0);

        int label, icon = R.drawable.jos_ic_pending, tint = R.color.jos_info;
        switch (state.phase) {
            case DONE:
                label = R.string.send_to_agent_done;
                icon = R.drawable.jos_ic_done;
                tint = R.color.jos_accent;
                break;
            case STOPPED:
                label = R.string.send_to_agent_stopped;
                icon = R.drawable.jos_ic_close;
                tint = R.color.jos_text_muted;
                break;
            case FAILED:
                label = R.string.send_to_agent_failed;
                icon = R.drawable.jos_ic_error;
                tint = R.color.jos_error;
                break;
            case WAITING:
                label = R.string.send_to_agent_waiting;
                break;
            case SENDING:
                label = R.string.send_to_agent_sending;
                break;
            default:
                label = R.string.send_to_agent_working;
        }
        if (state.live() && state.reconnecting) label = R.string.send_to_agent_reconnecting;
        if (state.live() && run.stopping) label = R.string.send_to_agent_stopping;
        text(R.id.send_to_agent_status, getString(label));
        TextView chip = findViewById(R.id.send_to_agent_status);
        chip.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        chip.setCompoundDrawableTintList(ColorStateList.valueOf(getColor(tint)));

        visible(R.id.send_to_agent_stop, state.live() && !run.stopping);
        visible(R.id.send_to_agent_open_chat, !state.threadId.isEmpty());
        visible(R.id.send_to_agent_again, run.canRetry());
    }

    private static int notice(SendToAgentRun run) {
        LiveReplyState state = run.state;
        switch (state.phase) {
            case WAITING:
                return run.stopping ? 0 : R.string.send_to_agent_waiting_note;
            case STOPPED:
                return R.string.send_to_agent_stopped_note;
            case FAILED:
                if (run.stopping) return R.string.send_to_agent_stop_unclear;
                return reason(
                        state,
                        run.canRetry()
                                ? R.string.send_to_agent_unclear
                                : R.string.send_to_agent_broken);
            case DONE:
                if (state.answer().isEmpty()) return R.string.send_to_agent_no_text;
                return state.truncated ? R.string.send_to_agent_truncated : 0;
            default:
                return 0;
        }
    }

    private static int reason(LiveReplyState state, int other) {
        if ("signed_out".equals(state.reason)) return R.string.send_to_agent_signed_out;
        if ("limit".equals(state.reason)) return R.string.send_to_agent_limit;
        return other;
    }

    /** Links are only styled. Nothing in an answer can be opened from here. */
    private static CharSequence styled(String markdown) {
        LiveReplyText reply = LiveReplyText.of(markdown);
        SpannableString out = new SpannableString(reply.text);
        for (LiveReplyText.Range range : reply.ranges) {
            Object span;
            switch (range.style) {
                case BOLD:
                case HEADING:
                    span = new StyleSpan(Typeface.BOLD);
                    break;
                case ITALIC:
                    span = new StyleSpan(Typeface.ITALIC);
                    break;
                case CODE:
                    span = new TypefaceSpan("monospace");
                    break;
                default:
                    continue;
            }
            out.setSpan(span, range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    private void text(int id, CharSequence value) {
        TextView view = findViewById(id);
        // Setting the same text again would repeat it in a screen reader.
        if (!value.toString().contentEquals(view.getText())) view.setText(value);
    }

    private void visible(int id, boolean shown) {
        findViewById(id).setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.send_to_agent_root)
                .setOnApplyWindowInsetsListener(
                        (view, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.ime()
                                                    | WindowInsets.Type.displayCutout());
                            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                            visible(
                                    R.id.send_to_agent_header,
                                    AskActivity.titleFits(this, insets, bars));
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
