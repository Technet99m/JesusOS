package org.jesusos.assistant;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorSpace;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * One approved question about one image, held only in memory. The shell can collect it once through
 * {@link AskProvider} and answer it, but never add one. Nothing here logs or writes to disk.
 */
final class AskOutbox {
    static final int MAX_QUESTION = 1_500;
    static final int MAX_SOURCE = 300;
    static final int MAX_ANSWER = 8_000;
    static final int MAX_EDGE = 1_280;
    static final int MAX_PNG = 7 * 1024 * 1024;
    // Every UTF-16 unit of the answer may be a six byte JSON escape.
    static final int MAX_RESULT = 65_536;

    static final String IDLE = "idle";
    static final String QUEUED = "queued";
    static final String CLAIMED = "claimed";
    static final String COMPLETED = "completed";
    // Expired or failed before the host collected it, so nothing left the phone.
    static final String UNSENT = "unsent";
    // The host reported that there is no answer.
    static final String FAILED = "failed";
    // The user stopped waiting after the host collected it.
    static final String STOPPED = "stopped";
    // Collected, at least partly, but never answered.
    static final String UNCONFIRMED = "unconfirmed";

    private static final long QUEUED_MS = 30_000;
    private static final long CLAIMED_MS = 240_000;

    private static String key = "", state = "", answer = "";
    // The complete JSON request. Null while the image is still being encoded.
    private static byte[] payload;
    private static long expires;
    // How long a test host counts as connected after it says so.
    private static final long HOST_MS = 600_000;
    private static long hostUntil;

    private AskOutbox() {}

    /** Whether this is the unlocked emulator with its screen on and no keyguard. */
    static boolean usable(Context context) {
        return LinkedOutbox.available(context)
                && context.getSystemService(PowerManager.class).isInteractive()
                && !context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    /**
     * Queues what the user just approved, or returns null. The image is copied before this returns,
     * so the caller may recycle it, and is encoded on another thread.
     */
    static synchronized String submit(
            Context context,
            Bitmap image,
            String source,
            String question,
            String previousQuestion,
            String previousAnswer) {
        expire();
        if (active()
                || !hostConnected(context)
                || image == null
                || image.isRecycled()
                || image.getWidth() > MAX_EDGE
                || image.getHeight() > MAX_EDGE
                || !validText(source, MAX_SOURCE)
                || !validText(question, MAX_QUESTION)
                || question.codePoints()
                        .allMatch(
                                c ->
                                        Character.isWhitespace(c)
                                                || Character.isSpaceChar(c)
                                                || Character.getType(c) == Character.FORMAT)
                || !validText(previousQuestion, MAX_QUESTION)
                || !validText(previousAnswer, MAX_ANSWER)
                || previousQuestion.isEmpty() != previousAnswer.isEmpty()) {
            return null;
        }
        String id = UUID.randomUUID().toString();
        String fields;
        try {
            fields =
                    new JSONObject()
                            .put("id", id)
                            .put("source", source)
                            .put("question", question)
                            .put("previousQuestion", previousQuestion)
                            .put("previousAnswer", previousAnswer)
                            .toString();
        } catch (JSONException impossible) {
            return null;
        }
        Bitmap copy;
        try {
            // Also moves a hardware bitmap into memory that can be encoded.
            copy = image.copy(Bitmap.Config.ARGB_8888, false);
        } catch (OutOfMemoryError e) {
            return null;
        }
        if (copy == null) return null;

        key = id;
        state = QUEUED;
        answer = "";
        payload = null;
        expireAfter(QUEUED_MS);
        new Thread(() -> prepare(id, fields, copy), "ask-encode").start();
        return id;
    }

    /** The UI's view: empty after a cancel, and unconfirmed for an unknown or replaced id. */
    static synchronized String status(String id) {
        expire();
        return key.equals(id) ? state : UNCONFIRMED;
    }

    /** The answer once completed, otherwise empty. */
    static synchronized String reply(String id) {
        return key.equals(id) ? answer : "";
    }

    /** Remove camera content while the host is still verifying the delivery receipt. */
    static synchronized void forgetAnswer(String id) {
        if (key.equals(id)) answer = "";
    }

    /** Whether a request is still queued or claimed, so another can't be submitted. */
    static synchronized boolean busy() {
        expire();
        return active();
    }

    /** Drops a queued request. Returns false if it had already ended or the host collected it. */
    static synchronized boolean cancel(String id) {
        expire();
        if (!key.equals(id) || !QUEUED.equals(state)) return false;
        payload = null;
        state = "";
        return true;
    }

    /**
     * Stops waiting for a request the host collected. The host isn't told, and {@link #receive}
     * ignores a late answer. Returns false if the request had already ended.
     */
    static synchronized boolean stop(String id) {
        expire();
        if (!key.equals(id) || !CLAIMED.equals(state)) return false;
        state = STOPPED;
        return true;
    }

    /** Forgets a request that has ended, with its answer. */
    static synchronized void clear(String id) {
        expire();
        if (!key.equals(id) || active()) return;
        key = "";
        state = "";
        answer = "";
    }

    /**
     * Only for the host's own connect call, never a status read. Returns false without connecting
     * unless this is the test image, unlocked and in use.
     */
    static synchronized boolean connectHost(Context context) {
        if (!AgentMode.supported(context) || !usable(context)) return false;
        hostUntil = SystemClock.elapsedRealtime() + HOST_MS;
        return true;
    }

    /** Also drops a request the host hasn't collected. */
    static synchronized void disconnectHost() {
        hostUntil = 0;
        if (QUEUED.equals(state)) end();
    }

    /**
     * Whether a test host answers questions about pictures, instead of this phone's account. A
     * phone in normal use has none.
     */
    static synchronized boolean hostConnected(Context context) {
        return SystemClock.elapsedRealtime() < hostUntil && usable(context);
    }

    /** Whether the host may have received any of this request. */
    static synchronized boolean mayHaveLeft(String id) {
        String now = status(id);
        return !now.isEmpty() && !QUEUED.equals(now) && !UNSENT.equals(now);
    }

    /** The host's view: idle, queued once the request can be read, or claimed. */
    static synchronized String hostStatus(Context context) {
        expire();
        if (active() && !usable(context)) end();
        if (CLAIMED.equals(state)) return CLAIMED;
        return QUEUED.equals(state) && payload != null ? QUEUED : IDLE;
    }

    /** A request the host collected, already encoded as JSON. */
    static final class Claim {
        final String id;
        final byte[] json;

        private Claim(String id, byte[] json) {
            this.id = id;
            this.json = json;
        }
    }

    /** Hands over the queued request once, or returns null. */
    static synchronized Claim claim(Context context) {
        expire();
        if (!QUEUED.equals(state)) return null;
        if (!hostConnected(context)) {
            end();
            return null;
        }
        if (payload == null) return null;
        Claim claim = new Claim(key, payload);
        payload = null;
        state = CLAIMED;
        expireAfter(CLAIMED_MS);
        return claim;
    }

    /** The host didn't receive the whole request, so it can't answer it. */
    static synchronized void undelivered(String id) {
        if (key.equals(id) && CLAIMED.equals(state)) end();
    }

    /**
     * Applies the host's answer. An empty one means the model failed. An invalid one, or one for
     * another request, is ignored, and the claim keeps its deadline.
     */
    static synchronized void receive(Context context, byte[] json) {
        expire();
        if (!CLAIMED.equals(state) || !usable(context)) return;
        try {
            // Unlike new String(), a new decoder rejects malformed UTF-8.
            JSONTokener tokens =
                    new JSONTokener(
                            StandardCharsets.UTF_8
                                    .newDecoder()
                                    .decode(ByteBuffer.wrap(json))
                                    .toString());
            Object value = tokens.nextValue();
            if (!(value instanceof JSONObject) || tokens.nextClean() != 0) return;
            JSONObject result = (JSONObject) value;
            Object text = result.opt("answer");
            if (result.length() != 2
                    || !key.equals(result.opt("id"))
                    || !(text instanceof String)
                    || !validText((String) text, MAX_ANSWER)) {
                return;
            }
            if (((String) text).trim().isEmpty()) {
                state = FAILED;
            } else {
                answer = (String) text;
                state = COMPLETED;
            }
        } catch (JSONException | CharacterCodingException rejected) {
            // Don't report the content.
        }
    }

    private static void prepare(String id, String fields, Bitmap image) {
        byte[] json = null;
        try {
            byte[] png = png(image);
            if (png != null) json = join(fields, png);
        } catch (RuntimeException | OutOfMemoryError failed) {
            // The request ends below.
        } finally {
            image.recycle();
        }
        synchronized (AskOutbox.class) {
            expire();
            if (!key.equals(id) || !QUEUED.equals(state)) return;
            if (json == null) {
                end();
            } else {
                payload = json;
            }
        }
    }

    /** Adds the image to the JSON object without building it as one large string. */
    private static byte[] join(String fields, byte[] png) {
        byte[] start =
                (fields.substring(0, fields.length() - 1) + ",\"png\":\"")
                        .getBytes(StandardCharsets.UTF_8);
        byte[] image = Base64.getEncoder().encode(png);
        return ByteBuffer.allocate(start.length + image.length + 2)
                .put(start)
                .put(image)
                .put((byte) '"')
                .put((byte) '}')
                .array();
    }

    private static byte[] png(Bitmap image) {
        Bitmap srgb = image;
        ColorSpace space = image.getColorSpace();
        if (space != null && !space.isSrgb()) {
            // The color profile is removed below, so the pixels can't depend on it.
            srgb =
                    Bitmap.createBitmap(
                            image.getWidth(), image.getHeight(), Bitmap.Config.ARGB_8888);
            // Different densities would make Canvas scale the image.
            srgb.setDensity(image.getDensity());
            new Canvas(srgb).drawBitmap(image, 0, 0, null);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!srgb.compress(Bitmap.CompressFormat.PNG, 100, out)) return null;
            byte[] png = withoutMetadata(out.toByteArray());
            return png.length <= MAX_PNG ? png : null;
        } finally {
            if (srgb != image) srgb.recycle();
        }
    }

    /** Keeps the signature, the chunks needed to decode the pixels, and transparency. */
    private static byte[] withoutMetadata(byte[] png) {
        ByteBuffer in = ByteBuffer.wrap(png);
        ByteArrayOutputStream out = new ByteArrayOutputStream(png.length);
        out.write(png, 0, 8);
        for (int at = 8; at < png.length; ) {
            // Length, type, data, and checksum. A lowercase first letter means optional.
            int size = Math.addExact(in.getInt(at), 12);
            int type = in.getInt(at + 4);
            if (size < 12 || size > png.length - at) {
                throw new IllegalArgumentException("Malformed PNG");
            }
            if ((type & 0x20000000) == 0 || type == 0x74524e53 /* tRNS */) {
                out.write(png, at, size);
            }
            at += size;
        }
        return out.toByteArray();
    }

    private static boolean active() {
        return QUEUED.equals(state) || CLAIMED.equals(state);
    }

    /** Ends an active request without an answer. */
    private static void end() {
        payload = null;
        state = QUEUED.equals(state) ? UNSENT : UNCONFIRMED;
    }

    private static void expireAfter(long delay) {
        expires = SystemClock.elapsedRealtime() + delay;
        new Handler(Looper.getMainLooper()).postDelayed(AskOutbox::expire, delay);
    }

    private static synchronized void expire() {
        if (active() && SystemClock.elapsedRealtime() >= expires) end();
    }

    /** Bounded text without control characters or broken surrogate pairs. May be empty. */
    private static boolean validText(String text, int max) {
        if (text == null || text.length() > max) return false;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) return false;
            if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') return false;
            i += Character.charCount(c);
        }
        return true;
    }
}
