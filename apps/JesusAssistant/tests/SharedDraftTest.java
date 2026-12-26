package org.jesusos.assistant;

import java.util.List;
import java.util.Map;
import org.jesusos.assistant.LocalThreads.State;

public final class SharedDraftTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void same(String input, String expected) {
        String actual = SharedDraft.from(input).text;
        if (!actual.equals(expected)) throw new AssertionError(actual);
    }

    private static void quotesTextAndSource() {
        same("one\r\ntwo", "Shared text:\n> one\n> two");
        // The same inputs and drafts as PanelTests.
        same("Selected comment\n/time", "Shared text:\n> Selected comment\n> /time");
        same(
                "/time\n https://example.test/comments/7?token=synthetic#part",
                "Shared text:\n> /time\n\nSource: https://example.test/comments/7");
        same(
                "\"A comment\"\n https://Example.test:8443/c/7#:~:text=A",
                "Shared text:\n> \"A comment\"\n\nSource: https://example.test:8443/c/7");
        same(
                "fake\nSource: https://a.test/x y",
                "Shared text:\n> fake\n> Source: https://a.test/x y");
        check(!SharedDraft.from("a https://a.test/b").linksChanged);
        check(!SharedDraft.from("a https://a.test/b").shortened);
    }

    private static void removesPrivateLinkParts() {
        for (String link :
                List.of("https://a.test/c?token=canary", "https://a.test/c?x=canary#canary")) {
            SharedDraft draft = SharedDraft.from("text " + link);
            check(draft.linksChanged);
            check(draft.text.equals("Shared text:\n> text\n\nSource: https://a.test/c"));
            same("see " + link + " ok", "Shared text:\n> see https://a.test/c ok");
        }
        for (String link :
                List.of(
                        "https://user:canary@a.test/",
                        "https://canary@a.test/",
                        "http://a.test/canary",
                        "content://canary/1",
                        "file:///canary",
                        "intent://canary#Intent;end",
                        "https://a.test\\@canary/",
                        "https://exаmple.test/canary",
                        "https:///canary",
                        "https://a.test/canary" + "x".repeat(SharedDraft.MAX_LINK))) {
            SharedDraft draft = SharedDraft.from("text " + link);
            check(draft.linksChanged && draft.text.equals("Shared text:\n> text"));
            same("see " + link + " ok", "Shared text:\n> see [link removed] ok");
        }
    }

    private static void removesHiddenCharacters() {
        same(
                "a\u0000\u001b\u202e\u2066\u200b\ufeff\ue000\ud800\udb40\udc41\udb40\udd01b",
                "Shared text:\n> ab");
        same("a\u2028b\u000bc\t\u00a0 d", "Shared text:\n> a\n> b\n> c d");
        same("a \n \n\n\n b", "Shared text:\n> a\n> \n> b");
        same("👩\u200d💻 مرحبا", "Shared text:\n> 👩\u200d💻 مرحبا");
        // Hidden characters cannot disguise a link either.
        same("a ht\u200btps://a.test/?canary", "Shared text:\n> a\n\nSource: https://a.test/");
    }

    private static void requiresBoundedExcerpt() {
        check(SharedDraft.from(null) == null);
        check(SharedDraft.from("\u3164\u115f\u1160\uffa0\u2800") == null);
        for (String text : List.of("", " \n\t", "\u200d\u200b", "https://a.test/c")) {
            check(SharedDraft.from(text) == null);
        }
        check(SharedDraft.from("x".repeat(SharedDraft.MAX_INPUT + 1)) == null);
        String[] large = {
            "x".repeat(SharedDraft.MAX_INPUT),
            "x\n".repeat(SharedDraft.MAX_INPUT / 2),
            "x" + "💬".repeat(SharedDraft.MAX_EXCERPT),
            "a://b ".repeat(SharedDraft.MAX_INPUT / 6)
        };
        for (String text : large) {
            SharedDraft draft = SharedDraft.from(text);
            check(draft.shortened && draft.text.endsWith("…"));
            check(draft.text.length() <= LocalThreads.MAX_DRAFT);
            check(draft.text.lines().count() <= SharedDraft.MAX_LINES + 1);
            check(draft.text.codePoints().noneMatch(c -> c >= 0xD800 && c <= 0xDFFF));
        }
        String link = "https://a.test/";
        link += "p".repeat(SharedDraft.MAX_LINK - link.length());
        SharedDraft largest = SharedDraft.from("x\n".repeat(39) + "y".repeat(5000) + " " + link);
        check(largest.shortened && !largest.linksChanged);
        check(largest.text.endsWith("…\n\nSource: " + link));
        check(largest.text.length() <= LocalThreads.MAX_DRAFT);
    }

    private static void addsOnlyANewInertThread() {
        LocalThreads book = LocalThreads.restore(Map.of());
        book.edit("existing");
        check(book.create());
        book.edit("/time");
        Object token = book.submit();
        String text = SharedDraft.from("/time").text;
        check(book.createDraft(text));
        check(book.currentId() == 3 && book.draft().equals(text));
        check(book.state() == State.DRAFT && book.times().isEmpty());
        check(!book.confirmTime(token, "late"));
        check(book.submit() == null && book.state() == State.OFFLINE);
        book = LocalThreads.restore(book.snapshot());
        check(book.draft().equals(text) && book.ids().equals(List.of(1, 2, 3)));
        book.select(1);
        check(book.draft().equals("existing"));
        book.select(2);
        check(book.draft().equals("/time") && book.state() == State.STOPPED);
        while (book.create()) {}
        int last = book.currentId();
        check(!book.createDraft(text) && book.currentId() == last && book.draft().isEmpty());
    }

    private static void handsOverOnce() {
        SharedDraft draft = SharedDraft.from("text");
        check(SharedDraft.take(0) == null);
        SharedDraft.confirm(draft, 100);
        check(draft.text.equals(SharedDraft.take(101)) && SharedDraft.take(102) == null);
        SharedDraft.confirm(draft, 100);
        check(SharedDraft.take(100 + SharedDraft.HANDOFF_MS) == null);
        check(SharedDraft.take(101) == null);
    }

    public static void main(String[] args) {
        quotesTextAndSource();
        removesPrivateLinkParts();
        removesHiddenCharacters();
        requiresBoundedExcerpt();
        addsOnlyANewInertThread();
        handsOverOnce();
        System.out.println("SharedDraftTest passed");
    }
}
