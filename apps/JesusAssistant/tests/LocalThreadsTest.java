package org.jesusos.assistant;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jesusos.assistant.LocalThreads.State;

public final class LocalThreadsTest {
    private static final String V1 = "local.threads.v1";
    private static final String V2 = "local.threads.v2";

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static LocalThreads fresh() {
        LocalThreads book = LocalThreads.restore(Map.of());
        check(book.ids().equals(List.of(book.currentId())));
        check(book.state() == State.DRAFT && book.draft().isEmpty() && book.times().isEmpty());
        return book;
    }

    private static Object requestTime(LocalThreads book) {
        book.edit("/time");
        Object token = book.submit();
        check(token != null && book.state() == State.CONFIRM);
        return token;
    }

    private static void exactCommandOnly() {
        LocalThreads book = fresh();
        book.edit("  ");
        check(book.submit() == null && book.state() == State.DRAFT);
        for (String text :
                List.of(
                        " /time",
                        "/time ",
                        "/TIME",
                        "/time\n",
                        "/time please",
                        "quote: /time",
                        "plain draft")) {
            book.edit(text);
            check(book.submit() == null && book.state() == State.OFFLINE);
            check(book.draft().equals(text) && book.times().isEmpty());
            book = LocalThreads.restore(book.snapshot());
            check(book.state() == State.OFFLINE && book.draft().equals(text));
            book.stop();
            check(book.state() == State.STOPPED && book.draft().equals(text));
            check(book.submit() == null && book.state() == State.OFFLINE);
        }
    }

    private static void requiresFreshConsent() {
        LocalThreads book = fresh();
        Object stopped = requestTime(book);
        check(book.submit() == null);
        check(!book.confirmTime(null, "late") && !book.confirmTime(new Object(), "late"));
        book.stop();
        check(!book.confirmTime(stopped, "late") && book.draft().equals("/time"));
        Object retry = book.submit();
        check(retry != stopped && !book.confirmTime(stopped, "late"));
        book.edit("replacement");
        check(!book.confirmTime(retry, "late") && book.state() == State.DRAFT);
        Object rejectedEdit = requestTime(book);
        try {
            book.edit("x".repeat(LocalThreads.MAX_DRAFT + 1));
            throw new AssertionError("Oversized draft accepted");
        } catch (IllegalArgumentException expected) {
            check(!book.confirmTime(rejectedEdit, "late"));
        }
        check(!book.confirmTime(requestTime(book), ""));
        check(book.state() == State.STOPPED && book.times().isEmpty());
        Object pending = book.submit();
        Map<String, String> stored = book.snapshot();
        check(book.state() == State.CONFIRM);
        LocalThreads restored = LocalThreads.restore(stored);
        check(restored.state() == State.STOPPED && restored.draft().equals("/time"));
        check(!restored.confirmTime(pending, "late"));
        Object approved = restored.submit();
        check(!restored.confirmTime(pending, "late"));
        check(restored.confirmTime(approved, "10:15"));
        check(!restored.confirmTime(approved, "duplicate"));
        check(restored.times().equals(List.of("10:15")) && restored.draft().isEmpty());
        restored = LocalThreads.restore(restored.snapshot());
        check(restored.state() == State.DRAFT && restored.times().equals(List.of("10:15")));
        check(restored.submit() == null && !restored.confirmTime(approved, "duplicate"));
    }

    private static void isolatesThreadsAndDrafts() {
        LocalThreads book = fresh();
        int first = book.currentId();
        check(book.confirmTime(requestTime(book), "10:01"));
        Object paused = requestTime(book);
        check(book.create());
        int second = book.currentId();
        check(second != first && book.times().isEmpty() && book.draft().isEmpty());
        check(!book.confirmTime(paused, "wrong thread"));
        check(book.confirmTime(requestTime(book), "11:02"));
        String draft = "personal\u0000<xml>\n\t💬\r\n test";
        book.edit(draft);
        book = LocalThreads.restore(book.snapshot());
        check(book.currentId() == second && book.ids().equals(List.of(first, second)));
        check(book.draft().equals(draft) && book.times().equals(List.of("11:02")));
        book.select(first);
        check(book.state() == State.STOPPED && book.draft().equals("/time"));
        check(book.times().equals(List.of("10:01")));
        Object beforeSwitch = book.submit();
        book.select(second);
        book.select(first);
        check(!book.confirmTime(beforeSwitch, "late") && book.state() == State.STOPPED);
        Object deleted = book.submit();
        book.deleteCurrent();
        check(!book.confirmTime(deleted, "deleted") && book.currentId() == second);
        check(book.ids().equals(List.of(second)) && book.draft().equals(draft));
        book.deleteCurrent();
        book = LocalThreads.restore(book.snapshot());
        check(book.currentId() > second && book.draft().isEmpty() && book.times().isEmpty());
        try {
            book.select(first);
            throw new AssertionError("Selected a deleted thread");
        } catch (IllegalArgumentException expected) {
            check(book.currentId() > second);
        }
    }

    private static void boundsHistoryAndDrafts() {
        LocalThreads book = fresh();
        for (int i = 0; i <= LocalThreads.MAX_TIMES; i++) {
            check(book.confirmTime(requestTime(book), "time " + i));
        }
        check(
                book.times().size() == LocalThreads.MAX_TIMES
                        && book.times().get(0).equals("time 1"));
        String draft = "雪".repeat(LocalThreads.MAX_DRAFT);
        book.edit(draft);
        try {
            book.edit(draft + "x");
            throw new AssertionError("Oversized draft accepted");
        } catch (IllegalArgumentException expected) {
            check(book.draft().equals(draft));
        }
        for (int i = 1; i < LocalThreads.MAX_THREADS; i++) {
            check(book.create());
            book.edit(draft);
        }
        check(!book.create() && book.ids().size() == LocalThreads.MAX_THREADS);
        book = LocalThreads.restore(book.snapshot());
        check(book.draft().equals(draft) && book.ids().size() == LocalThreads.MAX_THREADS);
        int old = book.currentId();
        book.deleteCurrent();
        check(book.create() && book.currentId() > old);
    }

    private static void sameContext(LocalThreads book, SharedDraft expected) {
        SharedDraft actual = book.context();
        check(actual != null && actual.text.equals(expected.text));
        check(actual.excerpt.equals(expected.excerpt));
        check(actual.source == null || actual.source.equals(expected.source));
        check((actual.source == null) == (expected.source == null));
        check(actual.shortened == expected.shortened);
        check(actual.linksChanged == expected.linksChanged);
    }

    private static void keepsContextUntilDeletion() {
        SharedDraft quote = SharedDraft.from("/time\nplease https://a.test/c?token=canary");
        LocalThreads book = fresh();
        int first = book.currentId();
        check(book.createDraft(quote) && book.draft().isEmpty());
        int shared = book.currentId();
        check(book.submit() == null && book.state() == State.DRAFT);
        for (String text : List.of("summarize", quote.text, quote.excerpt, "/time\n")) {
            book.edit(text);
            check(book.submit() == null && book.state() == State.OFFLINE);
            book = LocalThreads.restore(book.snapshot());
            check(book.draft().equals(text));
            sameContext(book, quote);
            book.stop();
            sameContext(book, quote);
        }
        book.edit("");
        check(book.submit() == null);
        // Only the typed instruction asks, and the quote outlives every outcome.
        Object stopped = requestTime(book);
        book.stop();
        check(!book.confirmTime(stopped, "late"));
        sameContext(book, quote);
        requestTime(book);
        book = LocalThreads.restore(book.snapshot());
        check(book.state() == State.STOPPED);
        check(book.confirmTime(book.submit(), "10:15") && book.draft().isEmpty());
        sameContext(book, quote);
        check(book.submit() == null);
        book.select(first);
        check(book.context() == null);
        check(book.create() && book.context() == null);
        book = LocalThreads.restore(book.snapshot());
        check(book.context() == null);
        book.select(shared);
        sameContext(book, quote);
        check(book.times().equals(List.of("10:15")));
        book.deleteCurrent();
        check(book.context() == null && !book.ids().contains(shared));
        byte[] raw = Base64.getDecoder().decode(book.snapshot().get(V2));
        check(!new String(raw, StandardCharsets.UTF_8).contains("please"));
        Object pending = requestTime(book);
        try {
            book.createDraft(null);
            throw new AssertionError("Missing context accepted");
        } catch (IllegalArgumentException expected) {
            check(book.confirmTime(pending, "10:16"));
        }
    }

    private static void restoresLargestStore() {
        String link = "https://a.test/";
        link += "p".repeat(SharedDraft.MAX_LINK - link.length());
        SharedDraft quote = SharedDraft.from("雪".repeat(5000) + " " + link);
        String draft = "雪".repeat(LocalThreads.MAX_DRAFT);
        String time = "雪".repeat(128);
        LocalThreads book = fresh();
        // Replace the initial thread so that every thread has context.
        int blank = book.currentId();
        for (int i = 1; i < LocalThreads.MAX_THREADS; i++) check(book.createDraft(quote));
        book.select(blank);
        book.deleteCurrent();
        check(book.createDraft(quote) && !book.createDraft(quote));
        for (int id : book.ids()) {
            book.select(id);
            for (int i = 0; i < LocalThreads.MAX_TIMES; i++) {
                check(book.confirmTime(requestTime(book), time));
            }
            book.edit(draft);
        }
        book = LocalThreads.restore(book.snapshot());
        check(book.ids().size() == LocalThreads.MAX_THREADS);
        for (int id : book.ids()) {
            book.select(id);
            sameContext(book, quote);
            check(book.draft().equals(draft) && book.times().size() == LocalThreads.MAX_TIMES);
        }
    }

    private interface Body {
        void write(DataOutputStream out) throws IOException;
    }

    /** One selected DRAFT thread, with the format's context bytes supplied by the caller. */
    private static Map<String, String> store(String key, Body context, String draft) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(8);
            out.writeInt(7);
            out.writeByte(1);
            out.writeInt(7);
            context.write(out);
            out.writeUTF("DRAFT");
            out.writeUTF(draft);
            out.writeByte(1);
            out.writeUTF("10:15");
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return Map.of(key, Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }

    private static void keepsLegacyDraftsEditable() {
        for (String draft :
                List.of(
                        "",
                        "/time",
                        "personal\u0000<xml>\n\t💬\r\n test",
                        SharedDraft.from("/time https://a.test/c").text,
                        "Shared text:\n> edited\n\nSource: https://a.test/?token=kept")) {
            LocalThreads book = LocalThreads.restore(store(V1, out -> {}, draft));
            check(book.ids().equals(List.of(7)) && book.currentId() == 7);
            check(book.draft().equals(draft) && book.context() == null);
            check(book.state() == State.DRAFT && book.times().equals(List.of("10:15")));
            Map<String, String> migrated = book.snapshot();
            check(migrated.keySet().equals(Set.of(V2)));
            book = LocalThreads.restore(migrated);
            check(book.draft().equals(draft) && book.context() == null);
            book.edit(draft + "!");
            check(book.draft().equals(draft + "!"));
        }
    }

    private static void rejectsCorruptContext() {
        LocalThreads book =
                LocalThreads.restore(
                        store(
                                V2,
                                out -> {
                                    out.writeByte(3);
                                    out.writeUTF("/time");
                                    out.writeUTF("https://a.test/c");
                                },
                                ""));
        check(book.context().excerpt.equals("/time") && book.submit() == null);
        check(book.context().source.equals("https://a.test/c"));
        for (int flags : new int[] {2, 4, 8, 16, 17, 0x80, 0xff}) {
            invalid(
                    store(
                            V2,
                            out -> {
                                out.writeByte(flags);
                                out.writeUTF("canary");
                            },
                            ""));
        }
        for (String excerpt :
                List.of("", " canary", "canary\u202e", "canary https://a.test/?canary x")) {
            invalid(
                    store(
                            V2,
                            out -> {
                                out.writeByte(1);
                                out.writeUTF(excerpt);
                            },
                            ""));
        }
        for (String source : List.of("", "canary", "https://a.test/?canary")) {
            invalid(
                    store(
                            V2,
                            out -> {
                                out.writeByte(3);
                                out.writeUTF("canary");
                                out.writeUTF(source);
                            },
                            ""));
        }
        // A corrupt second entry must not yield a partial store that a save could overwrite.
        LocalThreads mixed = fresh();
        mixed.edit("keep this draft");
        check(mixed.createDraft(SharedDraft.from("beforeXafter")));
        byte[] bytes = Base64.getDecoder().decode(mixed.snapshot().get(V2));
        int marker = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("beforeXafter");
        check(marker > 0);
        bytes[marker + 6] = '\t';
        invalid(Map.of(V2, Base64.getEncoder().encodeToString(bytes)));
        Map<String, String> legacy = store(V1, out -> {}, "canary");
        Map<String, String> stored = store(V2, out -> out.writeByte(0), "canary");
        check(LocalThreads.restore(stored).draft().equals("canary"));
        invalid(Map.of(V1, legacy.get(V1), V2, stored.get(V2)));
        invalid(Map.of(V1, stored.get(V2)));
        invalid(Map.of(V2, legacy.get(V1)));
    }

    private static void invalid(Map<String, ?> prefs) {
        try {
            LocalThreads.restore(prefs);
            throw new AssertionError("Accepted corrupt preferences");
        } catch (IllegalArgumentException expected) {
            check(expected.getCause() == null && !expected.getMessage().contains("canary"));
        }
    }

    private static void rejectsCorruption() {
        Map<String, String> valid = fresh().snapshot();
        String key = valid.keySet().iterator().next();
        String content = valid.get(key);
        invalid(null);
        invalid(Map.of(key, 123));
        invalid(Map.of(key, "canary!"));
        invalid(Map.of("unknown", content));
        invalid(Map.of(key, content, "other", "canary"));
        byte[] raw = Base64.getDecoder().decode(content);
        invalid(
                Map.of(
                        key,
                        Base64.getEncoder().encodeToString(Arrays.copyOf(raw, raw.length - 1))));
        invalid(
                Map.of(
                        key,
                        Base64.getEncoder().encodeToString(Arrays.copyOf(raw, raw.length + 1))));
        ByteBuffer.wrap(raw).putInt(4, 999); // Missing selected thread.
        invalid(Map.of(key, Base64.getEncoder().encodeToString(raw)));
        ByteBuffer.wrap(raw).putInt(0, 1).putInt(4, 1); // Reused identifier.
        invalid(Map.of(key, Base64.getEncoder().encodeToString(raw)));
    }

    public static void main(String[] args) {
        exactCommandOnly();
        requiresFreshConsent();
        isolatesThreadsAndDrafts();
        boundsHistoryAndDrafts();
        keepsContextUntilDeletion();
        restoresLargestStore();
        keepsLegacyDraftsEditable();
        rejectsCorruptContext();
        rejectsCorruption();
        System.out.println("LocalThreadsTest passed");
    }
}
