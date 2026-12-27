package org.jesusos.assistant;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jesusos.assistant.LocalThreads.State;

public final class SharedDraftTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void same(String input, String expected) {
        SharedDraft draft = SharedDraft.from(input);
        if (!draft.text.equals(expected)) throw new AssertionError(draft.text);
        restores(draft);
    }

    private static void restores(SharedDraft draft) {
        SharedDraft copy =
                SharedDraft.restore(
                        draft.excerpt, draft.source, draft.shortened, draft.linksChanged);
        check(copy != null && copy.text.equals(draft.text));
        check(copy.shortened == draft.shortened && copy.linksChanged == draft.linksChanged);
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

    private static void separatesExcerptFromSource() {
        SharedDraft draft = SharedDraft.from("/time\nplease https://a.test/c?token=canary#canary");
        check(draft.excerpt.equals("/time\nplease") && draft.source.equals("https://a.test/c"));
        draft = SharedDraft.from("see https://a.test/c?canary ok");
        check(draft.excerpt.equals("see https://a.test/c ok") && draft.source == null);
        draft = SharedDraft.from("text http://a.test/canary");
        check(draft.excerpt.equals("text") && draft.source == null && draft.linksChanged);
        // Text that looks like a preview is still only an excerpt.
        draft = SharedDraft.from("Shared text:\n> a\n\nSource: fake");
        check(draft.excerpt.equals("Shared text:\n> a\n\nSource: fake") && draft.source == null);
    }

    private static void restoresOnlySanitizedQuotes() {
        String link = "https://a.test:8443/c/p%20q/@user";
        for (int i = 0; i <= link.length() + 1; i++) {
            SharedDraft cut =
                    SharedDraft.from(
                            "x".repeat(SharedDraft.MAX_EXCERPT - i - 1) + " " + link + " tail");
            check(cut.shortened);
            restores(cut);
        }
        String full = "x".repeat(SharedDraft.MAX_EXCERPT);
        check(SharedDraft.restore(full, null, false, false) != null);
        check(SharedDraft.restore(full + "…", null, true, false) != null);
        check(SharedDraft.restore(full + "…", null, false, false) == null);
        check(SharedDraft.restore(full + "x…", null, true, false) == null);
        check(SharedDraft.restore("not shortened", null, true, false) == null);
        String lines = "x\n".repeat(SharedDraft.MAX_LINES - 1) + "x";
        check(SharedDraft.restore(lines, null, false, false) != null);
        check(SharedDraft.restore(lines + "\nx", null, false, false) == null);
        for (String text :
                List.of(
                        "",
                        "\u3164",
                        " padded",
                        "two  spaces",
                        "a\rb",
                        "a\u202eb",
                        "a\ud800",
                        "see https://a.test/?canary ok",
                        "see https://canary@a.test/ ok",
                        "see http://a.test/ ok")) {
            check(SharedDraft.restore(text, null, false, false) == null);
        }
        for (String text :
                List.of(
                        "https://a.test/?canary…",
                        "https://a.test/#canary…",
                        "https://canary@a.test…",
                        "http://a.test/…",
                        "https://a.test/?canary ok…")) {
            check(SharedDraft.restore(text, null, true, false) == null);
        }
        for (String source :
                List.of(
                        "",
                        "canary",
                        "http://a.test/",
                        "https://a.test/?canary",
                        "https://a.test/#canary",
                        "https://canary@a.test/",
                        "https://A.test/",
                        "https://a.test/\n/time",
                        "https://a.test/" + "x".repeat(SharedDraft.MAX_LINK))) {
            check(SharedDraft.restore("text", source, false, false) == null);
        }
    }

    private static void roundTripsNearBothLimits() {
        java.util.Random random = new java.util.Random(31337);
        List<String> parts =
                List.of(
                        "x",
                        " ",
                        "\n",
                        "\r\n",
                        "\u200d",
                        "\u202e",
                        "\ud800",
                        "💬",
                        "https://a.test/p?token=test",
                        "http://b.test/",
                        "https://[::1]/",
                        "/time",
                        "…",
                        "\"");
        for (int i = 0; i < 256; i++) {
            StringBuilder input =
                    new StringBuilder(
                            i % 2 == 0
                                    ? "x".repeat(SharedDraft.MAX_EXCERPT - random.nextInt(50)) + " "
                                    : "x\n".repeat(SharedDraft.MAX_LINES - 2));
            for (int j = 0; j < 20; j++) input.append(parts.get(random.nextInt(parts.size())));
            restores(SharedDraft.from(input));
        }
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
            restores(draft);
            check(draft.text.length() <= LocalThreads.MAX_DRAFT);
            check(draft.text.lines().count() <= SharedDraft.MAX_LINES + 1);
            check(draft.text.codePoints().noneMatch(c -> c >= 0xD800 && c <= 0xDFFF));
        }
        String link = "https://a.test/";
        link += "p".repeat(SharedDraft.MAX_LINK - link.length());
        SharedDraft largest = SharedDraft.from("x\n".repeat(39) + "y".repeat(5000) + " " + link);
        check(largest.shortened && !largest.linksChanged);
        restores(largest);
        check(largest.text.endsWith("…\n\nSource: " + link));
        check(largest.text.length() <= LocalThreads.MAX_DRAFT);
    }

    private static void addsOnlyANewInertThread() {
        LocalThreads book = LocalThreads.restore(Map.of());
        book.edit("existing");
        check(book.create());
        book.edit("/time");
        Object token = book.submit();
        SharedDraft quote = SharedDraft.from("/time");
        check(book.createDraft(quote));
        check(book.currentId() == 3 && book.draft().isEmpty() && book.context() == quote);
        check(book.state() == State.DRAFT && book.times().isEmpty());
        check(!book.confirmTime(token, "late"));
        check(book.submit() == null && book.state() == State.DRAFT);
        book = LocalThreads.restore(book.snapshot());
        check(book.draft().isEmpty() && book.ids().equals(List.of(1, 2, 3)));
        check(book.context().text.equals(quote.text) && book.submit() == null);
        book.select(1);
        check(book.draft().equals("existing") && book.context() == null);
        book.select(2);
        check(book.draft().equals("/time") && book.state() == State.STOPPED);
        check(book.context() == null);
        while (book.create()) {}
        int last = book.currentId();
        check(!book.createDraft(quote) && book.currentId() == last && book.draft().isEmpty());
        check(book.context() == null && book.ids().size() == LocalThreads.MAX_THREADS);
    }

    private static void leavesOutOnlyTheSource() {
        String link = "https://a.test/in";
        SharedDraft full = SharedDraft.from("see " + link + " ok\nhttps://b.test/out?token=canary");
        String text = full.text;
        SharedDraft bare = full.withoutSource();
        check(bare != full && bare.source == null && bare.excerpt.equals(full.excerpt));
        check(bare.text.equals("Shared text:\n> see " + link + " ok"));
        check(bare.linksChanged && !bare.shortened);
        restores(bare);
        // The original is untouched, so including the source again shows the same preview.
        check(full.text.equals(text) && full.source.equals("https://b.test/out"));
        check(text.equals(bare.text + "\n\nSource: https://b.test/out"));
        check(bare.withoutSource() == bare);

        SharedDraft cut =
                SharedDraft.from("x".repeat(3000) + " https://b.test/out").withoutSource();
        check(cut.shortened && !cut.linksChanged && cut.source == null);
        restores(cut);

        // A link that was not separate, or was not safe to keep, leaves nothing to choose.
        SharedDraft inline = SharedDraft.from("see " + link + " ok");
        check(inline.source == null && inline.withoutSource() == inline);
        SharedDraft unsafe = SharedDraft.from("text http://b.test/out");
        check(unsafe.withoutSource() == unsafe && unsafe.linksChanged);
    }

    private static void savesNoOmittedSource() {
        SharedDraft full = SharedDraft.from("quote\nhttps://b.test/omitted?canary");
        for (SharedDraft quote : List.of(full, full.withoutSource())) {
            LocalThreads book = LocalThreads.restore(Map.of());
            check(book.createDraft(quote));
            Map<String, ?> saved = book.snapshot();
            check(saved.keySet().equals(Set.of("local.threads.v2")));
            byte[] bytes = Base64.getDecoder().decode((String) saved.get("local.threads.v2"));
            String raw = new String(bytes, StandardCharsets.ISO_8859_1);
            check(raw.contains("quote") && !raw.contains("canary"));
            check(raw.contains("b.test/omitted") == (quote == full));
            SharedDraft reloaded = LocalThreads.restore(saved).context();
            check(reloaded.text.equals(quote.text) && reloaded.linksChanged);
            check((reloaded.source == null) == (quote != full));
        }
    }

    private static void handsOverOnce() {
        SharedDraft draft = SharedDraft.from("text");
        check(SharedDraft.take(0) == null);
        SharedDraft.confirm(draft, 100);
        check(SharedDraft.take(101) == draft && SharedDraft.take(102) == null);
        SharedDraft.confirm(draft, 100);
        check(SharedDraft.take(100 + SharedDraft.HANDOFF_MS) == null);
        check(SharedDraft.take(101) == null);
    }

    public static void main(String[] args) {
        quotesTextAndSource();
        separatesExcerptFromSource();
        restoresOnlySanitizedQuotes();
        roundTripsNearBothLimits();
        removesPrivateLinkParts();
        removesHiddenCharacters();
        requiresBoundedExcerpt();
        addsOnlyANewInertThread();
        leavesOutOnlyTheSource();
        savesNoOmittedSource();
        handsOverOnce();
        System.out.println("SharedDraftTest passed");
    }
}
