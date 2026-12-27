package org.jesusos.assistant;

import android.app.Activity;
import android.app.voiceinteraction.VoiceInteractionManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.Callable;

/**
 * Asks one free question about one image. Nothing is sent before a separate review and approval,
 * which show everything that would leave the phone. Images stay in memory here, and leaving or
 * losing focus drops an unanswered approval.
 *
 * <p>While {@link AgentMode} is on, one tap on "Send once" replaces the review. Each tap still
 * sends at most one request, and stopping the mode ends that request and closes this screen.
 */
public final class AskActivity extends Activity {
    private static final int PICK = 1, ACCESS = 2;
    private static final int MAX_EDGE = 1280;
    private static final int MAX_BYTES = 24 * 1024 * 1024;
    private static final int MAX_QUESTION = 1500, MAX_SOURCE = 300, MAX_ANSWER = 8000;
    // Long enough to read a previous answer in the review.
    private static final long CONSENT_MS = 120_000;
    private static final long REFRESH_MS = 1_000;
    private static final String STOP_AGENT = "org.jesusos.assistant.STOP_AGENT";

    /** The last request, so reopening shows its answer. The image isn't kept. */
    private static Sent lastSent;

    /** The image on screen. These are exactly the pixels that would be sent. */
    private static final class Shot {
        final Bitmap image;
        final String source;
        // From the assistant gesture, so it can show more than the app itself.
        final boolean screenshot;
        boolean includeSource = true;

        Shot(Bitmap image, String source, boolean screenshot) {
            this.image = image;
            this.source = source;
            this.screenshot = screenshot;
        }
    }

    /** The answered turn a follow-up can include. Only ever one. */
    private static final class Turn {
        final String question, answer;
        boolean include = true;

        Turn(String question, String answer) {
            this.question = question;
            this.answer = answer;
        }
    }

    private static final class Sent {
        final String id, question;
        // Sent without a review, so stopping agent mode ends it.
        final boolean agent;

        Sent(String id, String question, boolean agent) {
            this.id = id;
            this.question = question;
            this.agent = agent;
        }
    }

    /** Exactly what the review shows. Exists only while the review is in front. */
    private static final class Consent {
        final Bitmap image;
        final String source, question, previousQuestion, previousAnswer;
        final long deadline = SystemClock.elapsedRealtime() + CONSENT_MS;

        Consent(Shot shot, String question, Turn previous) {
            boolean include = previous != null && previous.include;
            image = shot.image;
            source = shot.includeSource ? shot.source : "";
            this.question = question;
            previousQuestion = include ? previous.question : "";
            previousAnswer = include ? previous.answer : "";
        }
    }

    /** Survives rotation in memory. An approval never does. */
    private static final class Held {
        final Shot shot;
        final Sent sent;
        final Turn previous;
        final String question;

        Held(Shot shot, Sent sent, Turn previous, String question) {
            this.shot = shot;
            this.sent = sent;
            this.previous = previous;
            this.question = question;
        }
    }

    private final Runnable expire = () -> cancelReview(R.string.ask_expired);
    private final Runnable tick = this::render;
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    finish();
                }
            };
    private final BroadcastReceiver agentStopped =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    stopAgent();
                }
            };
    private ScrollView scroll;
    private ImageView image;
    private EditText question;
    private CheckBox source, includePrevious;
    private Shot shot;
    private Turn previous;
    private Consent pending;
    private Sent sent;
    private Bitmap drawn;
    // Identifies the image being opened. A result with another token is dropped.
    private Object opening;
    private int notice;
    private boolean resumed, registered;
    // Whether the screen currently offers "Send once" instead of a review.
    private boolean agentShown;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        // Always consumed, so a capture can't wait for a later launch.
        Bitmap raw = ScreenCapture.take();
        String rawSource = raw == null ? "" : ScreenCapture.source();
        if (!AssistActivity.unlocked(this)) {
            if (raw != null) raw.recycle();
            finish();
            return;
        }
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        registerReceiver(agentStopped, new IntentFilter(STOP_AGENT), RECEIVER_NOT_EXPORTED);
        registered = true;
        setContentView(R.layout.ask);
        fitSystemBars();
        scroll = findViewById(R.id.ask_scroll);
        image = findViewById(R.id.ask_image);
        question = findViewById(R.id.ask_question);
        source = findViewById(R.id.ask_source);
        includePrevious = findViewById(R.id.ask_include_previous);
        on(R.id.ask_enable, this::toggleScreenshots);
        on(R.id.ask_access, this::requestAccess);
        on(R.id.ask_pick, this::pick);
        on(R.id.ask_remove, this::remove);
        on(R.id.ask_review, this::review);
        on(R.id.ask_confirm, this::confirm);
        on(R.id.ask_cancel, this::cancel);
        on(R.id.ask_stop, this::stopWaiting);
        on(R.id.ask_followup, this::followUp);
        on(R.id.ask_clear, this::clearResult);
        on(R.id.ask_text_only, this::textOnly);
        findViewById(R.id.ask_close).setOnClickListener(view -> finish());
        // Not limited by ready() or covered touches, because stopping is always safe.
        findViewById(R.id.ask_agent_stop).setOnClickListener(view -> stopAgent());
        rejectCoveredTouches(source);
        rejectCoveredTouches(includePrevious);
        // Both are hidden during a review, so an approval can't outlive the choice it covered.
        source.setOnCheckedChangeListener(
                (view, checked) -> {
                    if (shot != null) shot.includeSource = checked;
                });
        includePrevious.setOnCheckedChangeListener(
                (view, checked) -> {
                    if (previous != null) previous.include = checked;
                });

        Held held = (Held) getLastNonConfigurationInstance();
        if (held != null) question.setText(held.question);
        if (raw != null) {
            openCapture(raw, rawSource);
        } else if (held != null) {
            shot = held.shot;
            sent = held.sent;
            previous = held.previous;
        } else {
            sent = lastSent;
        }
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Bitmap raw = ScreenCapture.take();
        if (raw == null) return;
        String rawSource = ScreenCapture.source();
        if (scroll == null || !AssistActivity.unlocked(this)) {
            raw.recycle();
            return;
        }
        question.setText("");
        openCapture(raw, rawSource);
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return scroll == null
                ? null
                : new Held(shot, sent, previous, question.getText().toString());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isFinishing()) AgentPanel.phone(this);
        resumed = AssistActivity.unlocked(this);
        if (resumed) render();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // System UI can cover a resumed activity without calling onPause.
        if (!hasFocus) cancelReview(R.string.ask_interrupted);
    }

    @Override
    protected void onPause() {
        resumed = false;
        cancelReview(R.string.ask_interrupted);
        if (scroll != null) scroll.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        opening = null;
        if (registered) {
            unregisterReceiver(screenOff);
            unregisterReceiver(agentStopped);
        }
        super.onDestroy();
    }

    private boolean ready() {
        return resumed && !isFinishing() && hasWindowFocus() && AssistActivity.unlocked(this);
    }

    // Agent mode

    private boolean agentActive() {
        return AgentMode.available(this) && AgentMode.enabled(this);
    }

    /** Turns the mode off, ends its request and closes this screen. Safe to repeat. */
    private void stopAgent() {
        // Off before the broadcast arrives if AgentMode sent it, so this can't loop.
        if (AgentMode.enabled(this)) AgentMode.stop(this);
        endAgent();
    }

    private void endAgent() {
        agentShown = false;
        cancelAgentRequest();
        finish();
    }

    /**
     * Ends a waiting request sent in agent mode, even if no AskActivity is open. A reviewed request
     * isn't affected. The host may still finish one it already received. Main thread only.
     */
    static void cancelAgentRequest() {
        Sent last = lastSent;
        if (last == null || !last.agent) return;
        if (AskOutbox.cancel(last.id)) {
            lastSent = null;
        } else {
            AskOutbox.stop(last.id);
        }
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
                    view.setPressed(false);
                    return true;
                });
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.ask_root)
                .setOnApplyWindowInsetsListener(
                        (view, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.ime()
                                                    | WindowInsets.Type.displayCutout());
                            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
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

    private boolean screenshotsEnabled() {
        return ScreenCapture.optedIn(this)
                && getPackageManager()
                                .getComponentEnabledSetting(
                                        new ComponentName(this, JesusVoiceService.class))
                        == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private void toggleScreenshots() {
        if ((shot != null && sent == null)
                || opening != null
                || pending != null
                || !ScreenCapture.allowed(this)) return;
        ScreenCapture.clear();
        boolean enable = !screenshotsEnabled();
        if (!getSharedPreferences("visual", MODE_PRIVATE)
                .edit()
                .putBoolean("gestures", enable)
                .commit()) return;
        notice = 0;
        // Leave the selected voice service bound. It falls back to the text panel
        // without keeping an image when gestures are off.
        if (enable)
            getPackageManager()
                    .setComponentEnabledSetting(
                            new ComponentName(this, JesusVoiceService.class),
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP);
        render();
    }

    private boolean canRequestAccess() {
        if (Build.VERSION.SDK_INT < 37 || !screenshotsEnabled() || !ScreenCapture.optedIn(this))
            return false;
        VoiceInteractionManager manager = getSystemService(VoiceInteractionManager.class);
        return manager != null
                && manager.getReadScreenContextRequestState()
                        == VoiceInteractionManager.READ_SCREEN_CONTEXT_REQUEST_STATE_REQUESTABLE;
    }

    private void requestAccess() {
        if (!canRequestAccess()
                || !ScreenCapture.allowed(this)
                || pending != null
                || shot != null
                || sent != null) return;
        try {
            startActivityForResult(
                    getSystemService(VoiceInteractionManager.class)
                            .createRequestReadScreenContextIntent(),
                    ACCESS);
        } catch (ActivityNotFoundException missing) {
            notice = R.string.ask_denied;
            render();
        }
    }

    // Opening an image

    private void pick() {
        if (pending != null || opening != null || (sent != null && waiting(status()))) return;
        notice = 0;
        try {
            startActivityForResult(
                    new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), PICK);
        } catch (ActivityNotFoundException missing) {
            notice = R.string.ask_no_picker;
        }
        render();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (scroll == null) return;
        if (code == ACCESS) {
            checkGrant(result == RESULT_OK, 8);
            return;
        }
        if (code != PICK || result != RESULT_OK || data == null) return;
        if (!AssistActivity.unlocked(this)) return;
        Uri uri = data.getData();
        // The system picker only returns MediaStore items. Nothing else is opened.
        if (uri == null
                || !"content".equals(uri.getScheme())
                || !MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            notice = R.string.ask_photo_failed;
            render();
            return;
        }
        // An answered question isn't carried over to a different image.
        if (sent != null) question.setText("");
        String label = getString(R.string.ask_source_picker);
        open(() -> readPhoto(uri, label), R.string.ask_photo_failed);
    }

    // The permission controller can return RESULT_OK just before the grant takes effect.
    private void checkGrant(boolean accepted, int remaining) {
        if (isFinishing() || isDestroyed() || opening != null || sent != null || shot != null)
            return;
        boolean granted = accepted && ScreenCapture.authorized(this);
        if (accepted && !granted && remaining > 0) {
            scroll.postDelayed(() -> checkGrant(true, remaining - 1), 125);
            return;
        }
        notice = granted ? R.string.ask_granted : R.string.ask_denied;
        render();
    }

    private void openCapture(Bitmap raw, String rawSource) {
        // An app chooses its own label, so it can't add lines or reorder text in the review.
        String label =
                rawSource == null
                        ? ""
                        : clip(
                                rawSource.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+", " ").trim(),
                                MAX_SOURCE);
        open(() -> new Shot(outgoing(raw), label, true), R.string.ask_capture_failed);
    }

    /** Replaces the current image, off the main thread. On failure there is no image. */
    private void open(Callable<Shot> reader, int failure) {
        cancelReview(0);
        Object token = new Object();
        opening = token;
        shot = null;
        sent = null;
        previous = null;
        notice = 0;
        render();
        new Thread(
                        () -> {
                            Shot read = null;
                            try {
                                read = reader.call();
                            } catch (Exception | OutOfMemoryError unreadable) {
                                // Not logged, because the message can include the photo's URI.
                            }
                            Shot next = read;
                            runOnUiThread(() -> opened(token, next, failure));
                        })
                .start();
    }

    private void opened(Object token, Shot next, int failure) {
        if (opening != token || isFinishing() || isDestroyed()) return;
        opening = null;
        shot = next;
        notice = next == null ? failure : 0;
        render();
    }

    private Shot readPhoto(Uri uri, String label) throws IOException {
        byte[] data;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            data = in.readNBytes(MAX_BYTES + 1);
        }
        if (data.length > MAX_BYTES) return null;
        Bitmap photo =
                ImageDecoder.decodeBitmap(
                        ImageDecoder.createSource(ByteBuffer.wrap(data)),
                        (decoder, info, ignored) -> {
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                            int width = info.getSize().getWidth();
                            int height = info.getSize().getHeight();
                            double scale = (double) MAX_EDGE / Math.max(width, height);
                            if (scale < 1) {
                                decoder.setTargetSize(scaled(width, scale), scaled(height, scale));
                            }
                        });
        return new Shot(outgoing(photo), label, false);
    }

    /**
     * The opaque sRGB image to preview and send, at most MAX_EDGE on its long side. Recycles the
     * original.
     */
    private static Bitmap outgoing(Bitmap original) {
        Bitmap readable = original;
        try {
            if (original.getConfig() == Bitmap.Config.HARDWARE) {
                readable = original.copy(Bitmap.Config.ARGB_8888, false);
                if (readable == null) throw new IllegalStateException();
            }
            int width = readable.getWidth(), height = readable.getHeight();
            double scale = Math.min(1, (double) MAX_EDGE / Math.max(width, height));
            Bitmap result =
                    Bitmap.createBitmap(
                            scaled(width, scale), scaled(height, scale), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            // Transparent pixels could otherwise look different here than to the model.
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(
                    readable,
                    null,
                    new Rect(0, 0, result.getWidth(), result.getHeight()),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            result.setHasAlpha(false);
            return result;
        } finally {
            if (readable != null && readable != original) readable.recycle();
            original.recycle();
        }
    }

    private static int scaled(int size, double scale) {
        return Math.max(1, (int) (size * scale));
    }

    private static String clip(String value, int max) {
        if (value.length() <= max) return value;
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }

    // Review

    /** Opens the review. In agent mode the same button sends once instead. */
    private void review() {
        if (shot == null || pending != null || sent != null || opening != null) return;
        // What the button said decides. If the mode has ended since, nothing is sent.
        boolean agent = agentShown;
        if (agent && !agentActive()) {
            endAgent();
            return;
        }
        // A new image can replace the screen of a request that is still waiting.
        if (AskOutbox.busy()) {
            notice = R.string.ask_busy;
            render();
            scrollToTop();
            return;
        }
        String asked = clip(question.getText().toString().trim(), MAX_QUESTION);
        boolean missing = blank(asked);
        notice = missing ? R.string.ask_question_missing : 0;
        if (!missing) {
            Consent consent = new Consent(shot, asked, previous);
            getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            if (agent) {
                submit(consent, true);
            } else {
                pending = consent;
                scroll.postDelayed(expire, CONSENT_MS);
            }
        }
        render();
        scrollToTop();
    }

    /** Unlike trim(), also covers no-break, ideographic and invisible characters. */
    private static boolean blank(String value) {
        return value.codePoints()
                .allMatch(
                        c ->
                                Character.isWhitespace(c)
                                        || Character.isSpaceChar(c)
                                        || Character.isISOControl(c)
                                        || Character.getType(c) == Character.FORMAT);
    }

    /** Drops an unanswered approval and returns to the question. Nothing was queued. */
    private void cancelReview(int reason) {
        if (pending == null) return;
        scroll.removeCallbacks(expire);
        pending = null;
        notice = reason;
        render();
    }

    private void confirm() {
        Consent consent = pending;
        if (consent == null) return;
        // One tap uses up the approval, whether or not the request can be queued.
        cancelReview(0);
        if (SystemClock.elapsedRealtime() >= consent.deadline) {
            notice = R.string.ask_expired;
        } else if (shot != null && shot.image == consent.image) {
            submit(consent, false);
        }
        render();
        scrollToTop();
    }

    private void submit(Consent consent, boolean agent) {
        String id =
                AskOutbox.submit(
                        this,
                        consent.image,
                        consent.source,
                        consent.question,
                        consent.previousQuestion,
                        consent.previousAnswer);
        if (id == null) {
            notice = R.string.ask_not_queued;
        } else {
            sent = new Sent(id, consent.question, agent);
            lastSent = sent;
        }
    }

    /** Leaves the review, or drops a request render-farm hasn't received. */
    private void cancel() {
        if (pending != null) {
            cancelReview(0);
            return;
        }
        if (sent == null) return;
        if (AskOutbox.cancel(sent.id)) {
            if (lastSent == sent) lastSent = null;
            sent = null;
            notice = R.string.ask_canceled;
        } else {
            // The host can claim it first. If it expired instead, the status says so.
            notice = status().equals(AskOutbox.UNSENT) ? 0 : R.string.ask_cancel_late;
        }
        render();
        scrollToTop();
    }

    /** Gives up on an answer. Only this phone knows, so the host may still finish. */
    private void stopWaiting() {
        if (sent == null) return;
        // If this returns false, the request has just ended and its result is shown.
        if (AskOutbox.stop(sent.id)) notice = 0;
        render();
        scrollToTop();
    }

    /** Drops an ended request from this phone, with its question, answer and image. */
    private void clearResult() {
        if (sent == null || waiting(status())) return;
        AskOutbox.clear(sent.id);
        if (lastSent == sent) lastSent = null;
        sent = null;
        shot = null;
        previous = null;
        question.setText("");
        notice = R.string.ask_cleared;
        render();
        scrollToTop();
    }

    private void remove() {
        if (sent != null) return;
        cancelReview(0);
        shot = null;
        previous = null;
        notice = R.string.ask_removed;
        render();
    }

    /** Returns to the question with the same image. An answered turn can be included. */
    private void followUp() {
        if (sent == null || shot == null || waiting(status())) return;
        String answer = reply();
        if (status().equals("completed") && !answer.isEmpty()) {
            previous = new Turn(sent.question, clip(answer, MAX_ANSWER));
            question.setText("");
        }
        sent = null;
        notice = 0;
        render();
        scrollToTop();
    }

    /** Leaves the image behind. The panel only opens, with nothing passed to it. */
    private void textOnly() {
        cancelReview(0);
        shot = null;
        previous = null;
        startActivity(new Intent(this, AssistActivity.class));
        finish();
    }

    // Views

    private String status() {
        String status = AskOutbox.status(sent.id);
        return status == null ? "" : status;
    }

    private String reply() {
        String reply = AskOutbox.reply(sent.id);
        return reply == null ? "" : reply;
    }

    private static boolean waiting(String status) {
        return status.equals("queued") || status.equals("claimed");
    }

    private void render() {
        if (scroll == null || isFinishing()) return;
        scroll.removeCallbacks(tick);
        boolean agent = agentActive();
        if (!agent) {
            // The broadcast can be missed, for example during a rotation.
            if (agentShown) {
                endAgent();
                return;
            }
            cancelAgentRequest();
            // Canceled before render-farm received it, so there is no status left to show.
            if (sent != null && sent.agent && status().isEmpty()) {
                sent = null;
                notice = R.string.ask_canceled;
            }
        }
        agentShown = agent;
        boolean result = sent != null;
        boolean reviewing = pending != null;
        boolean busy = opening != null;
        boolean composing = !result && !reviewing && !busy;
        String status = result ? status() : "";
        boolean waiting = waiting(status);

        text(
                R.id.ask_title,
                getString(
                        result
                                ? R.string.ask_title_result
                                : reviewing ? R.string.ask_title_review : R.string.ask_title));
        visible(R.id.ask_agent, agent);
        text(R.id.ask_notice, notice == 0 ? "" : getString(notice));
        visible(R.id.ask_notice, notice != 0);
        visible(R.id.ask_empty, !result && shot == null);
        text(
                R.id.ask_empty,
                getString(
                        busy
                                ? R.string.ask_opening
                                : agent ? R.string.ask_empty_agent : R.string.ask_empty));

        showImage();
        visible(R.id.ask_caption, shot != null);
        text(
                R.id.ask_caption,
                shot == null
                        ? ""
                        : getString(
                                result ? R.string.ask_caption_sent : R.string.ask_caption_exact,
                                shot.image.getWidth(),
                                shot.image.getHeight()));
        visible(R.id.ask_screenshot_note, shot != null && shot.screenshot && !result);
        visible(R.id.ask_remove, shot != null && !result);

        visible(R.id.ask_question, composing && shot != null);
        visible(R.id.ask_source, composing && shot != null && !shot.source.isEmpty());
        if (shot != null) {
            source.setText(getString(R.string.ask_source, shot.source));
            source.setChecked(shot.includeSource);
        }
        visible(R.id.ask_include_previous, composing && shot != null && previous != null);
        if (previous != null) includePrevious.setChecked(previous.include);

        visible(R.id.ask_asked, reviewing || result);
        text(R.id.ask_asked_text, reviewing ? pending.question : result ? sent.question : "");
        visible(R.id.ask_consent, reviewing);
        showConsent();
        visible(R.id.ask_destination_box, shot != null && !result);
        visible(R.id.ask_agent_note, agent && composing && shot != null);

        visible(R.id.ask_result, result);
        showResult(status);

        boolean queued = status.equals("queued");
        visible(R.id.ask_actions, reviewing || queued);
        // Keeps its space while queued, so a second tap on Confirm can't cancel.
        findViewById(R.id.ask_confirm).setVisibility(reviewing ? View.VISIBLE : View.INVISIBLE);
        text(
                R.id.ask_cancel,
                getString(queued ? R.string.ask_cancel_request : R.string.ask_cancel));

        boolean claimed = status.equals("claimed");
        visible(R.id.ask_stop_note, claimed);
        visible(R.id.ask_stop, claimed);

        visible(R.id.ask_clear, result && !waiting);
        text(
                R.id.ask_clear,
                getString(
                        status.equals("completed")
                                ? R.string.ask_clear
                                : R.string.ask_clear_request));
        visible(R.id.ask_followup, result && !waiting && shot != null);
        text(
                R.id.ask_followup,
                getString(status.equals("completed") ? R.string.ask_followup : R.string.ask_again));

        boolean setup =
                ((result && !waiting) || (composing && shot == null))
                        && ScreenCapture.allowed(this);
        visible(R.id.ask_enable, setup);
        visible(R.id.ask_access, setup && !result && canRequestAccess());
        visible(R.id.ask_opt_in, setup);
        text(R.id.ask_opt_in, getString(agent ? R.string.ask_opt_in_agent : R.string.ask_opt_in));
        if (setup)
            text(
                    R.id.ask_enable,
                    getString(screenshotsEnabled() ? R.string.ask_disable : R.string.ask_enable));
        visible(R.id.ask_pick, composing || (result && !waiting));
        text(
                R.id.ask_pick,
                getString(shot == null && !result ? R.string.ask_pick : R.string.ask_pick_other));
        visible(R.id.ask_text_only, !reviewing);
        visible(R.id.ask_review, composing && shot != null);
        text(R.id.ask_review, getString(agent ? R.string.ask_send_once : R.string.ask_review));
        // Keeps its space while waiting, so a second tap on Send once can't cancel.
        if (waiting && sent.agent) findViewById(R.id.ask_review).setVisibility(View.INVISIBLE);
    }

    /** Fills in the review, or empties it so hidden views don't keep the text. */
    private void showConsent() {
        if (pending == null) {
            text(R.id.ask_source_text, "");
            text(R.id.ask_previous_question, "");
            text(R.id.ask_previous_answer, "");
            return;
        }
        text(
                R.id.ask_source_text,
                pending.source.isEmpty() ? getString(R.string.ask_source_omitted) : pending.source);
        boolean context = !pending.previousQuestion.isEmpty();
        visible(R.id.ask_previous, context);
        text(R.id.ask_previous_question, pending.previousQuestion);
        text(R.id.ask_previous_answer, pending.previousAnswer);
    }

    private void showImage() {
        Bitmap next = shot == null ? null : shot.image;
        image.setVisibility(next == null ? View.GONE : View.VISIBLE);
        if (next == drawn) return;
        drawn = next;
        image.setImageDrawable(next == null ? null : new BitmapDrawable(getResources(), next));
    }

    /** Shows the request's status and answer, or empties them so hidden views don't keep them. */
    private void showResult(String status) {
        if (sent == null) {
            text(R.id.ask_status, "");
            text(R.id.ask_reply, "");
            scroll.setKeepScreenOn(false);
            return;
        }
        int label;
        switch (status) {
            case "queued":
                label = R.string.ask_queued;
                break;
            case "claimed":
                label = R.string.ask_claimed;
                break;
            case "completed":
                label = R.string.ask_completed;
                break;
            case "unsent":
                label = R.string.ask_unsent;
                break;
            case "failed":
                label = R.string.ask_failed;
                break;
            case "stopped":
                label = R.string.ask_stopped;
                break;
            case "unconfirmed":
                label = R.string.ask_unconfirmed;
                break;
            default:
                label = R.string.ask_unknown;
        }
        text(R.id.ask_status, getString(label));
        String reply = reply();
        visible(R.id.ask_reply_label, !reply.isEmpty());
        visible(R.id.ask_reply, !reply.isEmpty());
        text(R.id.ask_reply, reply);
        boolean waiting = waiting(status);
        // The foreground wait is bounded by AskOutbox. A deliberate lock still closes it.
        scroll.setKeepScreenOn(waiting);
        visible(R.id.ask_waiting, waiting);
        if (resumed && waiting) scroll.postDelayed(tick, REFRESH_MS);
    }

    private void scrollToTop() {
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    private void text(int id, String value) {
        TextView view = findViewById(id);
        // Setting the same text again would repeat it in a screen reader.
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void visible(int id, boolean shown) {
        findViewById(id).setVisibility(shown ? View.VISIBLE : View.GONE);
    }
}
