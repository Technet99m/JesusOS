package org.jesusos.wgmanager;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.net.VpnService;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.ManagerSession.Action;
import org.jesusos.wireguard.ManagerSession.Review;
import org.jesusos.wireguard.ManagerSession.Row;
import org.jesusos.wireguard.ManagerSession.State;
import org.jesusos.wireguard.StoreException;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class LiveActivity extends SessionActivity implements ServiceConnection {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile TunnelService service;
    private boolean bound;
    private final Runnable refresh =
            new Runnable() {
                @Override
                public void run() {
                    if (service != null && service.revoked()) {
                        finish();
                        return;
                    }
                    if (session != null && !busy) {
                        samples = service.stats();
                        service.traffic.add(SystemClock.elapsedRealtime(), samples);
                        showSamples();
                    }
                    handler.postDelayed(this, 1000);
                }
            };

    private static final int FILE = 2, IMAGE = 3, CAMERA = 4, QR = 5;
    private static LiveActivity owner;
    private static final Executor DOCUMENTS = Executors.newSingleThreadExecutor();
    private int next;
    private int vpnNotice;
    private Uri picked;
    private AlertDialog dialog;
    private QrCamera scanner;
    private CancellationSignal reading;

    /** Number of the tunnel whose page is open, or 0. */
    private int open;

    private boolean pasting;

    /** Says where the configuration under review came from. */
    private int source;

    private volatile Map<Integer, String> names = Collections.emptyMap();
    private Map<Integer, Traffic.Sample> samples = Collections.emptyMap();
    private TextView title;
    private EditText newName;
    private CheckBox power;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (isFinishing()) return;
        title = findViewById(R.id.title);
        newName = findViewById(R.id.new_name);
        power = findViewById(R.id.power);
        prepareTraffic(R.id.all_traffic, 5);
        prepareTraffic(R.id.one_traffic, 7);
        findViewById(R.id.up).setOnClickListener(v -> back());
        power.setOnClickListener(v -> toggle(power, open));
        onTap(discard, this::leaveEditor);
        onTap(save, this::saveTunnel);
        onTap(findViewById(R.id.restart), () -> act(row(open), Action.RESTART));
        onTap(findViewById(R.id.rename), () -> rename(row(open)));
        onTap(findViewById(R.id.delete), () -> delete(row(open)));
        onTap(findViewById(R.id.paste), this::paste);
        onTap(findViewById(R.id.file), () -> pick(FILE));
        onTap(findViewById(R.id.qr), this::chooseQr);
        if (state == null) shortcut(getIntent());
    }

    private void onTap(View view, Runnable action) {
        view.setOnClickListener(
                v -> {
                    if (interactive()) action.run();
                });
    }

    private void prepareTraffic(int frame, int rows) {
        graph(frame).setRows(rows);
        // The title and the longest rates need about 360dp at the normal text size.
        Configuration screen = getResources().getConfiguration();
        if (360 * screen.fontScale <= screen.screenWidthDp - 32) return;
        View rate = findViewById(frame).findViewById(R.id.rate);
        ((ViewGroup) rate.getParent()).removeView(rate);
        rate.setPadding(0, 0, 0, 0);
        ((ViewGroup) findViewById(frame).findViewById(R.id.graph_body))
                .addView(
                        rate,
                        0,
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TrafficView graph(int frame) {
        return findViewById(frame).findViewById(R.id.graph);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        shortcut(intent);
    }

    private void shortcut(Intent intent) {
        // Only the action selects UI. Never accept a configuration or URI here.
        String action = intent.getAction();
        next =
                "org.jesusos.wgmanager.action.IMPORT_FILE".equals(action)
                        ? FILE
                        : "org.jesusos.wgmanager.action.IMPORT_QR".equals(action) ? QR : 0;
        picked = null;
        open = 0;
    }

    /** Act on what came back from the picker, a permission prompt or a Settings shortcut. */
    private void importsReady() {
        if (vpnNotice != 0) {
            notice(getString(vpnNotice), vpnNotice == R.string.denied);
            vpnNotice = 0;
        }
        int action = next;
        Uri uri = picked;
        next = 0;
        picked = null;
        if (uri != null) read(uri, action == IMAGE);
        else if (action == FILE) pick(FILE);
        else if (action == QR) chooseQr();
        else if (action == CAMERA) camera();
    }

    private void paste() {
        pasting = true;
        source = R.string.found_paste;
        render("", false);
        config.requestFocus();
        top();
    }

    private void leaveEditor() {
        config.setText(null);
        pasting = false;
        if (session.pending() == null) {
            render("", false);
            return;
        }
        submit(
                model -> {
                    model.discard();
                    return R.string.discarded;
                });
    }

    private void back() {
        if (session == null || (!pasting && open == 0 && session.pending() == null)) {
            finish();
            return;
        }
        if (busy) return;
        if (pasting || session.pending() != null) {
            leaveEditor();
            return;
        }
        open = 0;
        render("", false);
    }

    @Override
    @SuppressWarnings("deprecation") // Still called at this target SDK.
    public void onBackPressed() {
        back();
    }

    private Row row(int number) {
        if (session != null) {
            for (Row row : session.rows()) if (row.number == number) return row;
        }
        return null;
    }

    private String name(int number) {
        String name = names.get(number);
        return name == null ? getString(R.string.default_name, number) : name;
    }

    private boolean nameTaken(int number, String name) {
        String wanted = name.isEmpty() ? getString(R.string.default_name, number) : name;
        for (Row row : session.rows()) {
            if (row.number != number && name(row.number).equalsIgnoreCase(wanted)) return true;
        }
        return false;
    }

    private boolean writeName(int number, String name) {
        boolean written = TunnelNames.write(this, number, name);
        names = TunnelNames.read(this);
        return written;
    }

    private void saveTunnel() {
        Review approval = session.pending();
        if (approval == null) return;
        String name = Labels.name(newName.getText().toString());
        if (nameTaken(approval.number, name)) {
            message(R.string.same_name);
            return;
        }
        submit(
                model -> {
                    // Write the name first. It replaces one left by an earlier tunnel in this
                    // slot, and a failure leaves the review open with nothing saved.
                    if (!writeName(approval.number, name)) return R.string.name_problem;
                    return model.save(approval) ? R.string.saved : R.string.changed;
                });
    }

    private void rename(Row row) {
        if (row == null) return;
        View view = getLayoutInflater().inflate(R.layout.rename, null);
        EditText field = view.findViewById(R.id.rename_field);
        field.setHint(getString(R.string.default_name, row.number));
        field.setText(names.get(row.number));
        field.setSelection(field.length());
        AlertDialog prompt =
                new AlertDialog.Builder(this)
                        .setView(view)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.save, null)
                        .create();
        dialog = prompt;
        prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prompt.getWindow()
                .setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        prompt.show();
        field.requestFocus();
        // Set here instead of in the builder, to keep the dialog open when the name is taken.
        prompt.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                        v -> {
                            if (dialog != prompt || busy || row(row.number) != row) return;
                            String name = Labels.name(field.getText().toString());
                            if (nameTaken(row.number, name)) {
                                ((TextView) view.findViewById(R.id.rename_problem))
                                        .setText(R.string.same_name);
                                return;
                            }
                            prompt.dismiss();
                            submit(
                                    model ->
                                            writeName(row.number, name)
                                                    ? R.string.updated
                                                    : R.string.name_problem);
                        });
    }

    private void delete(Row row) {
        if (row == null) return;
        if (!row.allows(Action.DELETE)) {
            message(row.allows(Action.STOP) ? R.string.stop_first : R.string.unavailable_detail);
            return;
        }
        confirmDeletion(
                getString(R.string.confirm_delete, name(row.number)),
                model -> {
                    if (!model.act(row, Action.DELETE)) return R.string.changed;
                    // If this fails, saving a tunnel in the slot replaces the name.
                    writeName(row.number, "");
                    return R.string.deleted;
                });
    }

    private void toggle(CheckBox box, int number) {
        Row row = row(number);
        // The square shows the tunnel, not the tap. It changes once the tunnel does.
        box.setChecked(row != null && row.allows(Action.STOP));
        if (row == null || !interactive()) return;
        act(row, row.allows(Action.STOP) ? Action.STOP : Action.START);
    }

    private void act(Row row, Action action) {
        if (row == null || session.pending() != null || !row.allows(action)) return;
        if (action != Action.STOP) {
            Intent prompt = VpnService.prepare(this);
            if (prompt != null) {
                startActivityForResult(prompt, 1);
                return;
            }
            // Carry the last counters over before the device is replaced.
            if (action == Action.RESTART) service.stats();
        }
        submit(model -> model.act(row, action) ? R.string.updated : R.string.changed);
    }

    @Override
    void working() {
        // Later steps are quick. Leave the page in place instead of flashing a message.
        if (session == null) super.working();
    }

    @Override
    boolean failed(int result) {
        return super.failed(result) || result == R.string.name_problem;
    }

    private static void show(View view, boolean visible) {
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override
    void render(String message, boolean error) {
        notice(message, error);
        Review pending = session == null ? null : session.pending();
        Row row = row(open);
        if (row == null) open = 0;
        if (pending != null) pasting = false;
        boolean editing = pending != null || pasting;
        boolean list = session != null && !editing && row == null;
        show(findViewById(R.id.saved_group), list);
        show(findViewById(R.id.detail), !editing && row != null);
        show(power, !editing && row != null);
        // Opened from the launcher, the list has nothing to go up to.
        show(findViewById(R.id.up), !list || !isTaskRoot());
        show(findViewById(R.id.editor), editing);
        show(config, pasting);
        show(validate, pasting);
        show(findViewById(R.id.instructions), pasting);
        show(findViewById(R.id.found), pending != null);
        show(save, pending != null);
        config.setEnabled(pasting);
        validate.setEnabled(pasting);
        save.setEnabled(pending != null);
        discard.setEnabled(editing);
        if (editing) title.setText(R.string.import_title);
        else title.setText(row == null ? getString(R.string.app_name) : name(row.number));
        if (pending != null) showReview(pending);
        else newName.setText(null);
        if (!editing)
            getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(title.getWindowToken(), 0);
        if (session == null) return;

        List<Row> rows = session.rows();
        boolean same = profiles.getChildCount() == rows.size();
        for (int i = 0; same && i < rows.size(); i++)
            same = profiles.getChildAt(i).getTag().equals(rows.get(i).number);
        // Keep the cards, and with them focus, while the same tunnels are listed.
        if (!same) {
            profiles.removeAllViews();
            for (Row next : rows) addCard(next.number);
        }
        show(findViewById(R.id.empty), rows.isEmpty());
        samples = service.stats();
        showSamples();
        if (!editing) importsReady();
    }

    private void showReview(Review pending) {
        text(R.id.import_title, getString(source));
        text(R.id.found_peers, Integer.toString(pending.peers));
        text(R.id.found_routes, Integer.toString(pending.routes));
        review.setText(R.string.summary);
        newName.setHint(getString(R.string.default_name, pending.number));
        newName.requestFocus();
        newName.post(
                () ->
                        getSystemService(InputMethodManager.class)
                                .showSoftInput(newName, InputMethodManager.SHOW_IMPLICIT));
    }

    private void addCard(int number) {
        View card = getLayoutInflater().inflate(R.layout.tunnel, profiles, false);
        card.setTag(number);
        onTap(
                card.findViewById(R.id.body),
                () -> {
                    open = number;
                    render("", false);
                    top();
                });
        CheckBox box = card.findViewById(R.id.toggle);
        box.setOnClickListener(v -> toggle(box, number));
        profiles.addView(card);
    }

    private static void text(TextView view, CharSequence value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    private void text(int id, CharSequence value) {
        text((TextView) findViewById(id), value);
    }

    private CharSequence accentArrows(String value) {
        SpannableString text = new SpannableString(value);
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '↓' || value.charAt(i) == '↑')
                text.setSpan(new ForegroundColorSpan(getColor(R.color.accent)), i, i + 1, 0);
        }
        return text;
    }

    private void showSamples() {
        String all = getString(R.string.all_tunnels);
        boolean off = true;
        for (Row row : session.rows()) off &= row.state == State.STOPPED;
        showTraffic(R.id.all_traffic, all, Traffic.ALL, 5, !samples.isEmpty(), off);
        for (int i = 0; i < profiles.getChildCount(); i++) {
            View card = profiles.getChildAt(i);
            Row row = row((Integer) card.getTag());
            if (row != null) showCard(card, row);
        }
        Row row = row(open);
        if (row != null) showDetail(row);
    }

    private void showTraffic(
            int frame, String label, int key, int rows, boolean running, boolean off) {
        View view = findViewById(frame);
        text((TextView) view.findViewById(R.id.graph_title), label);
        graph(frame).show(service.traffic.levels(key, rows));
        TextView rate = view.findViewById(R.id.rate);
        long tx = service.traffic.tx(key), rx = service.traffic.rx(key);
        if (!running || tx == Traffic.UNKNOWN) {
            int state = running ? R.string.measuring : off ? R.string.off : R.string.none;
            text(rate, getString(state));
            rate.setContentDescription(null);
            return;
        }
        String down = Labels.bytes(rx), up = Labels.bytes(tx);
        String shown = getString(R.string.rates, down, up);
        if (TextUtils.equals(rate.getText(), shown)) return;
        rate.setText(accentArrows(shown));
        rate.setContentDescription(getString(R.string.spoken_rates, down, up));
    }

    private boolean blocked(Row row) {
        // A running tunnel can lose its device before the session notices.
        return row.state == State.FAILED
                || row.state == State.BLOCKED
                || (row.state == State.RUNNING && !samples.containsKey(row.number));
    }

    private static String age(Traffic.Sample sample) {
        return Labels.age(System.currentTimeMillis() / 1000 - sample.handshake);
    }

    private void showCard(View card, Row row) {
        String first, second = "", spoken = "";
        boolean on = false, problem = false;
        if (blocked(row)) {
            problem = true;
            first = getString(R.string.blocked);
            second = spoken = getString(R.string.blocked_hint);
        } else if (row.state == State.RUNNING) {
            on = true;
            Traffic.Sample sample = samples.get(row.number);
            first =
                    sample.handshake == 0
                            ? getString(R.string.on_waiting)
                            : getString(R.string.on_handshake, age(sample));
            String down = Labels.bytes(sample.rx), up = Labels.bytes(sample.tx);
            second = getString(R.string.totals, down, up);
            spoken = getString(R.string.spoken_totals, down, up);
        } else if (row.state == State.STOPPED) {
            first = getString(R.string.off);
        } else {
            problem = true;
            boolean unreadable = row.state == State.UNREADABLE;
            first = getString(unreadable ? R.string.unreadable : R.string.unavailable);
            second =
                    spoken =
                            getString(
                                    unreadable
                                            ? R.string.unreadable_hint
                                            : R.string.unavailable_hint);
        }
        String name = name(row.number);
        text((TextView) card.findViewById(R.id.tunnel_name), name);
        TextView state = card.findViewById(R.id.tunnel_state);
        text(state, first);
        state.setTextColor(getColor(problem ? R.color.danger : on ? R.color.ink : R.color.muted));
        TextView data = card.findViewById(R.id.tunnel_data);
        if (!TextUtils.equals(data.getText(), second)) data.setText(accentArrows(second));
        data.setTextColor(getColor(on ? R.color.ink : R.color.muted));
        show(data, !second.isEmpty());
        View body = card.findViewById(R.id.body);
        Integer border =
                problem ? R.drawable.frame_danger : on ? R.drawable.frame_active : R.drawable.frame;
        if (!border.equals(body.getTag())) {
            body.setBackgroundResource(border);
            body.setTag(border);
        }
        body.setContentDescription(name + ", " + first + (spoken.isEmpty() ? "" : ", " + spoken));
        showSwitch(card.findViewById(R.id.toggle), row);
    }

    private void showSwitch(CheckBox box, Row row) {
        box.setChecked(row.allows(Action.STOP));
        show(box, row.allows(Action.STOP) || row.allows(Action.START));
        box.setContentDescription(name(row.number));
    }

    private void showDetail(Row row) {
        Traffic.Sample sample = samples.get(row.number);
        String label = getString(R.string.traffic);
        boolean off = row.state == State.STOPPED;
        showTraffic(R.id.one_traffic, label, row.number, 7, sample != null, off);
        showSwitch(power, row);
        int problem = 0;
        if (blocked(row)) problem = R.string.blocked_detail;
        else if (row.state == State.UNREADABLE) problem = R.string.unreadable_detail;
        else if (row.state == State.UNAVAILABLE) problem = R.string.unavailable_detail;
        show(findViewById(R.id.problem), problem != 0);
        if (problem != 0) text(R.id.problem, getString(problem));
        // Counters belong to a run. Stopping resets them.
        String none = getString(off ? R.string.off : R.string.none);
        String handshake = none;
        if (sample != null)
            handshake =
                    sample.handshake == 0
                            ? getString(R.string.waiting)
                            : getString(R.string.ago, age(sample));
        text(R.id.handshake, handshake);
        text(R.id.received, sample == null ? none : Labels.bytes(sample.rx));
        text(R.id.sent, sample == null ? none : Labels.bytes(sample.tx));
        boolean readable = row.peers > 0;
        text(R.id.peers, readable ? Integer.toString(row.peers) : none);
        text(R.id.routes, readable ? Integer.toString(row.routes) : none);
        View restart = findViewById(R.id.restart);
        restart.setEnabled(row.allows(Action.RESTART));
        restart.setAlpha(row.allows(Action.RESTART) ? 1 : 0.4f);
        // Still tappable while the tunnel is on, to say why it cannot be deleted.
        findViewById(R.id.delete).setAlpha(row.allows(Action.DELETE) ? 1 : 0.4f);
    }

    private void pick(int code) {
        Intent picker =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(code == IMAGE ? "image/*" : "*/*")
                        .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(picker, code);
        } catch (ActivityNotFoundException | SecurityException failure) {
            message(R.string.no_picker);
        }
    }

    private void message(int id) {
        notice(getString(id), true);
    }

    private void chooseQr() {
        View sources = getLayoutInflater().inflate(R.layout.qr_sources, null);
        AlertDialog choices =
                new AlertDialog.Builder(this)
                        .setTitle(R.string.qr_title)
                        .setView(sources)
                        .setNegativeButton(R.string.cancel, null)
                        .create();
        dialog = choices;
        choices.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        sources.findViewById(R.id.image)
                .setOnClickListener(
                        v -> {
                            if (!canImport()) return;
                            choices.dismiss();
                            pick(IMAGE);
                        });
        sources.findViewById(R.id.camera)
                .setOnClickListener(
                        v -> {
                            if (!canImport()) return;
                            choices.dismiss();
                            if (checkSelfPermission(Manifest.permission.CAMERA)
                                    == PackageManager.PERMISSION_GRANTED) camera();
                            else
                                requestPermissions(
                                        new String[] {Manifest.permission.CAMERA}, CAMERA);
                        });
        choices.show();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != CAMERA) return;
        next = CAMERA;
        if (canImport()) importsReady();
    }

    private void camera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            message(R.string.no_camera);
            return;
        }
        scanner =
                new QrCamera(
                        this,
                        text -> {
                            if (text == null) message(R.string.no_camera);
                            else validateFrom(R.string.found_qr, text);
                        });
        scanner.show();
    }

    private void validateFrom(int origin, String text) {
        source = origin;
        validateInput(text);
    }

    private void read(Uri uri, boolean image) {
        CancellationSignal token = new CancellationSignal();
        reading = token;
        AlertDialog progress =
                new AlertDialog.Builder(this)
                        .setMessage(R.string.reading)
                        .setNegativeButton(R.string.cancel, (d, i) -> cancelRead())
                        .setOnCancelListener(d -> cancelRead())
                        .create();
        dialog = progress;
        progress.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        progress.show();
        DOCUMENTS.execute(
                () -> {
                    if (token.isCanceled()) return;
                    String text = DocumentImport.read(getContentResolver(), uri, image, token);
                    handler.post(
                            () -> {
                                if (reading != token) return;
                                reading = null;
                                progress.dismiss();
                                if (text == null)
                                    message(image ? R.string.image_error : R.string.file_error);
                                else
                                    validateFrom(
                                            image ? R.string.found_qr : R.string.found_file, text);
                            });
                });
    }

    private void cancelRead() {
        if (reading == null) return;
        CancellationSignal token = reading;
        reading = null;
        token.cancel();
    }

    @Override
    void connect() {
        // Settings and launcher tasks can both exist. Only one resumed
        // activity may use the service's pending review at a time.
        if (owner != null && owner != this) {
            finish();
            return;
        }
        owner = this;
        bound = bindService(new Intent(this, TunnelService.class), this, BIND_AUTO_CREATE);
        if (!bound) finish();
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        service = ((TunnelService.Local) binder).service();
        connected();
        handler.post(refresh);
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        finish();
    }

    @Override
    protected void onPause() {
        if (owner == this) owner = null;
        if (scanner != null) scanner.close();
        scanner = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
        cancelRead();
        picked = null;
        next = 0;
        pasting = false;
        if (newName != null) newName.setText(null);
        handler.removeCallbacks(refresh);
        TunnelService previous = service;
        service = null;
        if (bound) {
            unbindService(this);
            bound = false;
        }
        super.onPause();
        if (previous != null) WORK.execute(previous::discardPending);
    }

    @Override
    ManagerSession openSession() throws StoreException {
        ManagerSession opened = service.session();
        names = TunnelNames.read(this);
        return opened;
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == FILE || code == IMAGE) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                next = code;
                picked = data.getData();
            }
            return;
        }
        if (code == 1) vpnNotice = result == RESULT_OK ? R.string.authorized : R.string.denied;
    }
}
