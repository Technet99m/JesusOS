package org.jesusos.assistant;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * The text of a camera conversation while the camera takes a new photo. At most one is kept, only
 * in memory, for a short time and for one use. It never holds an image. Main thread only.
 */
final class CameraAskSession {
    static final long TTL_MS = 120_000;
    static final int MAX_ANSWER = 8_000;

    private static CameraAskSession stored;

    /** The last answered turn, or two empty strings. */
    final String question, answer;

    /** Whether the turn went to the test host. The next photo must go to the same place. */
    final boolean host;

    final boolean include;
    /** Text typed but not sent. */
    final String draft;

    private final String token;
    private final long deadline;

    private CameraAskSession(
            String question,
            String answer,
            boolean include,
            String draft,
            boolean host,
            long deadline) {
        this.question = question;
        this.answer = answer;
        this.include = include;
        this.draft = draft;
        this.host = host;
        this.deadline = deadline;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    /** Replaces any stored session and returns the new one's token. */
    static String store(
            String question, String answer, boolean include, String draft, boolean host, long now) {
        stored = new CameraAskSession(question, answer, include, draft, host, now + TTL_MS);
        return stored.token;
    }

    /** The unexpired session with this token, or null. Any stored session is gone afterwards. */
    static CameraAskSession take(String token, long now) {
        CameraAskSession session = stored;
        stored = null;
        if (session == null || token == null || now >= session.deadline) return null;
        return MessageDigest.isEqual(
                        session.token.getBytes(StandardCharsets.UTF_8),
                        token.getBytes(StandardCharsets.UTF_8))
                ? session
                : null;
    }

    static void expire(long now) {
        if (stored != null && now >= stored.deadline) stored = null;
    }

    static String clip(String value, int max) {
        if (value.length() <= max) return value;
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }

    /** Unlike trim(), also covers no-break, ideographic and invisible characters. */
    static boolean blank(String value) {
        return value.codePoints()
                .allMatch(
                        c ->
                                Character.isWhitespace(c)
                                        || Character.isSpaceChar(c)
                                        || Character.isISOControl(c)
                                        || Character.getType(c) == Character.FORMAT);
    }
}
