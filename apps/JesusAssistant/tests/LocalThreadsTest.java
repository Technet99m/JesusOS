package org.jesusos.assistant;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.jesusos.assistant.LocalThreads.State;

public final class LocalThreadsTest {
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
        rejectsCorruption();
        System.out.println("LocalThreadsTest passed");
    }
}
