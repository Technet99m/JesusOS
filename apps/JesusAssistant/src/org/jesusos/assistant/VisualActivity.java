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
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Insets;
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
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.Callable;

/**
 * Previews one image and asks before queuing it. Only the synthetic lab crop can be queued. Images
 * stay in memory here, and leaving or losing focus drops an unanswered approval.
 */
public final class VisualActivity extends Activity {
    private static final int PICK = 1, ACCESS = 2;
    private static final int LAB_WIDTH = 150;
    private static final int LAB_HEIGHT = 60;
    private static final int MAX_BYTES = 24 * 1024 * 1024;
    private static final long MAX_PIXELS = 8_000_000;
    private static final int MAX_PREVIEW_EDGE = 1600;
    private static final long CONSENT_MS = 30_000;
    private static final long REFRESH_MS = 1_000;
    private static final String BROWSER = "org.lineageos.jelly";
    private static final String PICKER = "picker";

    /** The queued request. VisualOutbox takes one per process, so reopening shows its reply. */
    private static String lastRequest;

    /** The image on screen. If sendable, these are exactly the pixels that would be sent. */
    private static final class Shot {
        final Bitmap image;
        final String source;
        final boolean sendable;
        boolean includeSource = true;

        Shot(Bitmap image, String source, boolean sendable) {
            this.image = image;
            this.source = source;
            this.sendable = sendable;
        }
    }

    /** Exactly what the review shows. Exists only while the review is in front. */
    private static final class Consent {
        final Bitmap image;
        final String source;
        final long deadline = SystemClock.elapsedRealtime() + CONSENT_MS;

        Consent(Shot shot) {
            image = shot.image;
            source = shot.includeSource ? shot.source : "";
        }
    }

    /** Survives rotation in memory. An approval never does. */
    private static final class Held {
        final Shot shot;
        final String request;

        Held(Shot shot, String request) {
            this.shot = shot;
            this.request = request;
        }
    }

    private final Runnable expire = () -> cancelReview(R.string.visual_expired);
    private final Runnable tick = this::render;
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    finish();
                }
            };
    private ScrollView scroll;
    private ImageView image;
    private CheckBox source;
    private Shot shot;
    private Consent pending;
    private String request;
    private Bitmap drawn;
    // Identifies the image being opened. A result with another token is dropped.
    private Object opening;
    private int notice;
    private boolean resumed, registered;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        // Always consumed, so a capture can't wait for a later launch.
        Bitmap raw = ScreenCapture.take();
        if (!AssistActivity.unlocked(this)) {
            if (raw != null) raw.recycle();
            return;
        }
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        registered = true;
        setContentView(R.layout.visual);
        fitSystemBars();
        scroll = findViewById(R.id.visual_scroll);
        image = findViewById(R.id.visual_image);
        source = findViewById(R.id.visual_source);
        on(R.id.visual_enable, this::toggleScreenshots);
        on(R.id.visual_access, this::requestAccess);
        on(R.id.visual_pick, this::pick);
        on(R.id.visual_remove, this::remove);
        on(R.id.visual_review, this::review);
        on(R.id.visual_confirm, this::confirm);
        on(R.id.visual_cancel, () -> cancelReview(0));
        on(R.id.visual_text_only, this::textOnly);
        findViewById(R.id.visual_close).setOnClickListener(view -> finish());
        rejectCoveredTouches(source);
        source.setOnCheckedChangeListener((view, checked) -> includeSource(checked));

        Held held = (Held) getLastNonConfigurationInstance();
        if (raw != null) {
            openCapture(raw);
        } else if (held != null) {
            shot = held.shot;
            request = held.request;
        } else {
            request = lastRequest;
        }
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Bitmap raw = ScreenCapture.take();
        if (raw == null) return;
        if (!AssistActivity.unlocked(this)) {
            raw.recycle();
            return;
        }
        request = null;
        openCapture(raw);
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return new Held(shot, request);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = AssistActivity.unlocked(this);
        if (resumed) render();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // System UI can cover a resumed activity without calling onPause.
        if (!hasFocus) cancelReview(R.string.visual_interrupted);
    }

    @Override
    protected void onPause() {
        resumed = false;
        cancelReview(R.string.visual_interrupted);
        if (scroll != null) scroll.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        opening = null;
        if (registered) unregisterReceiver(screenOff);
        super.onDestroy();
    }

    private boolean ready() {
        return resumed && hasWindowFocus() && AssistActivity.unlocked(this);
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
        findViewById(R.id.visual_root)
                .setOnApplyWindowInsetsListener(
                        (view, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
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
        return getPackageManager()
                        .getComponentEnabledSetting(
                                new ComponentName(this, JesusVoiceService.class))
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private void toggleScreenshots() {
        if ((shot != null && request == null)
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
        getPackageManager()
                .setComponentEnabledSetting(
                        new ComponentName(this, JesusVoiceService.class),
                        !enable
                                ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                                : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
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
                || request != null) return;
        try {
            startActivityForResult(
                    getSystemService(VoiceInteractionManager.class)
                            .createRequestReadScreenContextIntent(),
                    ACCESS);
        } catch (ActivityNotFoundException missing) {
            notice = R.string.visual_denied;
            render();
        }
    }

    // Opening an image

    private void pick() {
        if (request != null || pending != null || opening != null) return;
        notice = 0;
        try {
            startActivityForResult(
                    new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), PICK);
        } catch (ActivityNotFoundException missing) {
            notice = R.string.visual_no_picker;
        }
        render();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == ACCESS) {
            checkGrant(result == RESULT_OK, 8);
            return;
        }
        if (code != PICK || result != RESULT_OK || data == null || request != null) return;
        if (!AssistActivity.unlocked(this)) return;
        Uri uri = data.getData();
        // The system picker only returns MediaStore items. Nothing else is opened.
        if (uri == null
                || !"content".equals(uri.getScheme())
                || !MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            shot = null;
            notice = R.string.visual_photo_failed;
            render();
            return;
        }
        open(() -> readPhoto(uri), R.string.visual_photo_failed);
    }

    // The permission controller can return RESULT_OK just before the grant takes effect.
    private void checkGrant(boolean accepted, int remaining) {
        if (isFinishing() || isDestroyed() || opening != null || request != null || shot != null)
            return;
        boolean granted = accepted && ScreenCapture.authorized(this);
        if (accepted && !granted && remaining > 0) {
            scroll.postDelayed(() -> checkGrant(true, remaining - 1), 125);
            return;
        }
        notice = granted ? R.string.visual_granted : R.string.visual_denied;
        render();
    }

    private void openCapture(Bitmap raw) {
        open(
                () -> {
                    Bitmap crop = labCrop(raw, true);
                    if (crop != raw) raw.recycle();
                    return crop == null ? null : new Shot(crop, BROWSER, true);
                },
                R.string.visual_capture_rejected);
    }

    /** Replaces the current image, off the main thread. On failure there is no image. */
    private void open(Callable<Shot> reader, int failure) {
        cancelReview(0);
        Object token = new Object();
        opening = token;
        shot = null;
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

    private Shot readPhoto(Uri uri) throws IOException {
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
                            double scale = Math.sqrt((double) MAX_PIXELS / width / height);
                            // Screenshots fit, so lab pixels are never resampled.
                            if (scale < 1) {
                                decoder.setTargetSize(scaled(width, scale), scaled(height, scale));
                            }
                        });
        Bitmap crop = labCrop(photo, false);
        if (crop != null) {
            if (crop != photo) photo.recycle();
            return new Shot(crop, PICKER, true);
        }
        double scale = (double) MAX_PREVIEW_EDGE / Math.max(photo.getWidth(), photo.getHeight());
        if (scale < 1) {
            Bitmap small =
                    Bitmap.createScaledBitmap(
                            photo,
                            scaled(photo.getWidth(), scale),
                            scaled(photo.getHeight(), scale),
                            true);
            photo.recycle();
            photo = small;
        }
        return new Shot(photo, PICKER, false);
    }

    private static int scaled(int size, double scale) {
        return Math.max(1, (int) (size * scale));
    }

    /** The recognized lab image, or null for anything else. */
    private static Bitmap labCrop(Bitmap full, boolean screenshot) {
        Bitmap crop = LabImage.crop(full, screenshot);
        return crop != null && crop.getWidth() == LAB_WIDTH && crop.getHeight() == LAB_HEIGHT
                ? crop
                : null;
    }

    // Review

    private void includeSource(boolean include) {
        if (shot == null || shot.includeSource == include) return;
        if (ready()) {
            shot.includeSource = include;
            // The approval covered the earlier choice.
            cancelReview(R.string.visual_source_changed);
        }
        render();
    }

    private void review() {
        if (shot == null || !shot.sendable || pending != null || request != null) return;
        notice = 0;
        pending = new Consent(shot);
        scroll.postDelayed(expire, CONSENT_MS);
        render();
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    /** Drops an unanswered approval and returns to the preview. Nothing was queued. */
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
            notice = R.string.visual_expired;
        } else if (shot != null && shot.sendable && shot.image == consent.image) {
            request = VisualOutbox.submit(consent.image, consent.source);
            if (request == null) notice = R.string.visual_not_queued;
            else lastRequest = request;
        }
        render();
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    private void remove() {
        cancelReview(0);
        shot = null;
        notice = R.string.visual_removed;
        render();
    }

    /** Leaves the image behind. The panel only opens, with nothing passed to it. */
    private void textOnly() {
        cancelReview(0);
        shot = null;
        startActivity(new Intent(this, AssistActivity.class));
        finish();
    }

    // Views

    private void render() {
        if (scroll == null) return;
        scroll.removeCallbacks(tick);
        boolean result = request != null;
        boolean reviewing = pending != null;
        boolean busy = opening != null;
        boolean sendable = shot != null && shot.sendable;
        boolean composing = !result && !reviewing && !busy;

        text(
                R.id.visual_title,
                getString(
                        result
                                ? R.string.visual_title_result
                                : reviewing
                                        ? R.string.visual_title_review
                                        : R.string.visual_title));
        text(R.id.visual_notice, notice == 0 ? "" : getString(notice));
        visible(R.id.visual_notice, notice != 0);
        visible(R.id.visual_empty, !result && shot == null);
        text(R.id.visual_empty, getString(busy ? R.string.visual_opening : R.string.visual_empty));

        showImage();
        visible(R.id.visual_caption, shot != null);
        text(
                R.id.visual_caption,
                shot == null
                        ? ""
                        : getString(
                                result
                                        ? R.string.visual_caption_sent
                                        : sendable
                                                ? R.string.visual_caption_exact
                                                : R.string.visual_caption_local));
        visible(R.id.visual_remove, shot != null && !result);

        visible(R.id.visual_source, sendable && !result);
        if (sendable) {
            source.setText(
                    getString(
                            R.string.visual_source,
                            getString(
                                    BROWSER.equals(shot.source)
                                            ? R.string.visual_source_browser
                                            : R.string.visual_source_picker)));
            source.setChecked(shot.includeSource);
        }
        visible(R.id.visual_request, sendable || result);
        visible(R.id.visual_consent, reviewing);

        visible(R.id.visual_result, result);
        if (result) showResult();
        else scroll.setKeepScreenOn(false);

        boolean setup = (result || (composing && shot == null)) && ScreenCapture.allowed(this);
        visible(R.id.visual_enable, setup);
        visible(R.id.visual_access, setup && !result && canRequestAccess());
        visible(R.id.visual_opt_in, setup);
        if (setup)
            text(
                    R.id.visual_enable,
                    getString(
                            screenshotsEnabled()
                                    ? R.string.visual_disable
                                    : R.string.visual_enable));
        visible(R.id.visual_pick, composing);
        text(
                R.id.visual_pick,
                getString(shot == null ? R.string.visual_pick : R.string.visual_pick_other));
        visible(R.id.visual_text_only, !reviewing);
        visible(R.id.visual_review, composing && sendable);
    }

    private void showImage() {
        Bitmap next = shot == null ? null : shot.image;
        image.setVisibility(next == null ? View.GONE : View.VISIBLE);
        if (next == drawn) return;
        drawn = next;
        if (next == null) {
            image.setImageDrawable(null);
            return;
        }
        BitmapDrawable drawable = new BitmapDrawable(getResources(), next);
        // Enlarge the outgoing pixels without blending them.
        drawable.setFilterBitmap(!shot.sendable);
        image.setImageDrawable(drawable);
        image.setContentDescription(
                getString(shot.sendable ? R.string.visual_image_lab : R.string.visual_image_local));
    }

    private void showResult() {
        String status = VisualOutbox.status(request);
        String reply = VisualOutbox.reply(request);
        String link = VisualOutbox.link(request);
        int label;
        switch (status) {
            case "queued":
                label = R.string.visual_queued;
                break;
            case "claimed":
                label = R.string.visual_claimed;
                break;
            case "completed":
                label = R.string.visual_completed;
                break;
            case "unconfirmed":
                label = R.string.visual_unconfirmed;
                break;
            default:
                label = R.string.visual_unknown;
        }
        text(R.id.visual_status, getString(label));
        visible(R.id.visual_reply_label, !reply.isEmpty());
        visible(R.id.visual_reply, !reply.isEmpty());
        text(R.id.visual_reply, reply);
        visible(R.id.visual_link_label, !link.isEmpty());
        visible(R.id.visual_link, !link.isEmpty());
        text(R.id.visual_link, link);
        boolean ended = status.equals("completed") || status.equals("unconfirmed");
        // The foreground wait is bounded by VisualOutbox. A deliberate lock still closes it.
        scroll.setKeepScreenOn(!ended);
        visible(R.id.visual_waiting, !ended);
        if (resumed && !ended) scroll.postDelayed(tick, REFRESH_MS);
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
