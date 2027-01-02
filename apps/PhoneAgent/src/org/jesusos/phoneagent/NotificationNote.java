package org.jesusos.phoneagent;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The text of one notification, shortened. Every word of it comes from another app or from whoever
 * wrote to the user, so it is data and never an instruction. No Android calls.
 */
final class NotificationNote {
    static final int MAX_TITLE = 200;
    static final int MAX_TEXT = 1000;
    static final int MAX_MESSAGES = 10;
    static final int MAX_MESSAGE = 500;
    private static final Pattern CODE =
            Pattern.compile("(?<![\\p{L}\\p{N}])\\p{Nd}(?:[ -]?\\p{Nd}){3,9}(?![\\p{L}\\p{N}])");

    /** Marks that need a letter, and letters and symbols that are drawn empty. */
    private static final Pattern BLANK =
            Pattern.compile("[\\p{M}\\u115f\\u1160\\u2800\\u3164\\uffa0]");

    static final class Message {
        final String from, text;
        final long time;

        /** The app says that the phone's owner wrote it. A sender without a name is not that. */
        final boolean outgoing;

        Message(String from, String text, long time, boolean outgoing) {
            this.from = from;
            this.text = text;
            this.time = time;
            this.outgoing = outgoing;
        }

        private boolean same(Message other) {
            return time == other.time
                    && outgoing == other.outgoing
                    && from.equals(other.from)
                    && text.equals(other.text);
        }
    }

    /** What the reader took from Android, before any of it is shortened. */
    static final class Draft {
        String key = "", app = "", label = "", group = "", category = "";
        String title = "", detail = "", text = "";
        int uid;
        long time;
        boolean summary, ongoing, secret;

        /** Several people get a reply. */
        boolean groupChat;

        /** The title is who gets a reply, and not a name that Android chose for lack of one. */
        boolean titled;

        List<Message> messages = new ArrayList<>();

        /**
         * How the app tells its chats and people apart, such as keys and addresses. They only go
         * into the digest, so that somebody else with the same name is another version.
         */
        List<String> identity = new ArrayList<>();

        /** Its reply, or null. The button's label and position, and the key of its text. */
        String reply;
    }

    final String key, app, label, group, category, title, detail, text;

    /**
     * The complete text, and that with everything else that a reply depends on. Only the first one
     * says whether there is something new to read.
     */
    final String content, digest;

    final int uid;
    final long time;
    final boolean summary, ongoing, redacted, groupChat;

    /** It says in full who would get a reply. Otherwise nobody can approve one. */
    final boolean clear;

    final List<Message> messages;
    private final boolean answerable;

    NotificationNote(Draft draft) {
        key = draft.key;
        app = draft.app;
        uid = draft.uid;
        label = line(draft.label, MAX_TITLE);
        group = draft.group;
        category = draft.category;
        time = draft.time;
        summary = draft.summary;
        ongoing = draft.ongoing;
        answerable = draft.reply != null;
        content = content(draft);
        digest = digest(draft, content);
        redacted = draft.secret || code(draft);
        groupChat = draft.groupChat;
        title = redacted || !draft.titled ? "" : name(draft.title, MAX_TITLE);
        detail = redacted ? "" : line(draft.detail, MAX_TITLE);
        clear = !title.isEmpty() && whole(draft.title, MAX_TITLE) && whole(draft.detail, MAX_TITLE);
        List<Message> kept = new ArrayList<>();
        if (!redacted) {
            int from = Math.max(0, draft.messages.size() - MAX_MESSAGES);
            for (Message m : draft.messages.subList(from, draft.messages.size()))
                kept.add(
                        new Message(
                                name(m.from, MAX_TITLE),
                                cut(m.text, MAX_MESSAGE),
                                m.time,
                                m.outgoing));
        }
        messages = Collections.unmodifiableList(kept);
        // The text of a conversation only repeats its last message.
        text = redacted || !kept.isEmpty() ? "" : cut(draft.text, MAX_TEXT);
    }

    /** Whether this version of a conversation still has every message of an earlier one. */
    boolean includes(NotificationNote earlier) {
        if (earlier.messages.isEmpty()
                || groupChat != earlier.groupChat
                || !title.equals(earlier.title)) return false;
        for (Message old : earlier.messages)
            if (messages.stream().noneMatch(old::same)) return false;
        return true;
    }

    /** {@code id} is null unless the user could answer this version. */
    JSONObject json(String id, boolean removed) throws JSONException {
        JSONObject json = new JSONObject().put("app", app).put("label", label);
        json.put("time", iso(time));
        put(json, "category", category);
        put(json, "title", title);
        put(json, "detail", detail);
        put(json, "text", text);
        if (!messages.isEmpty()) {
            JSONArray list = new JSONArray();
            for (Message m : messages) {
                JSONObject message = new JSONObject();
                if (m.outgoing) message.put("outgoing", true);
                else if (m.from.isEmpty()) message.put("unknown_sender", true);
                else message.put("from", m.from);
                list.put(message.put("text", m.text).put("time", iso(m.time)));
            }
            json.put("messages", list);
        }
        if (groupChat) json.put("group_chat", true);
        if (redacted) json.put("redacted", true);
        else if (answerable && !clear) json.put("unclear_recipient", true);
        if (ongoing) json.put("ongoing", true);
        if (removed) json.put("removed", true);
        if (id != null) json.put("reply_id", id);
        return json;
    }

    static String iso(long millis) {
        return java.time.Instant.ofEpochMilli(millis)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                .atZone(java.time.ZoneId.systemDefault())
                .toOffsetDateTime()
                .toString();
    }

    /** One line without hidden characters, so that it can't pass for a part of something else. */
    static String line(String value, int limit) {
        return cut(line(value), limit);
    }

    /** The same for a name. Empty if nobody could see any of what is left of it. */
    static String name(String value, int limit) {
        String name = line(value, limit);
        // The mark of the cut isn't part of the name.
        String seen = whole(value, limit) ? name : name.substring(0, name.length() - 1);
        return Fields.visible(BLANK.matcher(seen).replaceAll("")) ? name : "";
    }

    private static String line(String value) {
        return Fields.clean(value).replaceAll("[\\s\\p{Z}]+", " ").trim();
    }

    /** Whether {@link #line} keeps all of it. */
    static boolean whole(String value, int limit) {
        return line(value).length() <= limit;
    }

    private static String cut(String value, int limit) {
        String clean = Fields.clean(value).trim();
        if (clean.length() <= limit) return clean;
        int end = limit - 1;
        if (Character.isHighSurrogate(clean.charAt(end - 1))) end--;
        return clean.substring(0, end) + "…";
    }

    /**
     * Android already hides the sign-in codes it recognizes. This also covers a build without that
     * service, for English text.
     */
    private static boolean code(Draft draft) {
        List<String> parts = new ArrayList<>(List.of(draft.title, draft.detail, draft.text));
        for (Message m : draft.messages) parts.add(m.text);
        String all = String.join("\n", parts);
        return CODE.matcher(all).find() && Fields.credential(all);
    }

    /** Covers the complete text, not the shortened one, so that no change goes unnoticed. */
    private static String content(Draft draft) {
        MessageDigest hash = sha256();
        add(hash, draft.title, draft.detail, draft.text, Boolean.toString(draft.secret));
        add(hash, draft.groupChat + " " + draft.titled);
        for (Message m : draft.messages) add(hash, m.from, m.text, m.time + " " + m.outgoing);
        return Base64.getEncoder().encodeToString(hash.digest());
    }

    private static String digest(Draft draft, String content) {
        MessageDigest hash = sha256();
        add(hash, content, draft.key, draft.app, draft.label, Integer.toString(draft.uid));
        add(hash, draft.reply == null ? "" : "reply " + draft.reply);
        for (String id : draft.identity) add(hash, id);
        return Base64.getEncoder().encodeToString(hash.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void add(MessageDigest hash, String... values) {
        for (String value : values) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            hash.update(bytes);
        }
    }

    private static void put(JSONObject json, String name, String value) throws JSONException {
        if (!value.isEmpty()) json.put(name, value);
    }
}
