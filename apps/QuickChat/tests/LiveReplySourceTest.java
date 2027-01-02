package org.jesusos.assistant;

import org.jesusos.assistant.LiveReplySource.Edit;

public final class LiveReplySourceTest {
    private static final String APP = "org.example.chat";

    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static LiveReplySource chat(String field) {
        return new LiveReplySource(APP, "Chat", field);
    }

    private static LiveReplyState reply(String phase, String text, boolean cut) {
        LiveReplyState state = new LiveReplyState("studio", "thread");
        state.sent(new LiveReplyState.Command("c", "m", "Make it shorter"));
        check(state.apply(1, "studio", "thread", "turn", phase, text, cut, "", "", false));
        return state;
    }

    private static void copyAfterRestart() {
        LiveReplySource occupied = chat(null).next(null);
        LiveReplySource editable = chat("field");
        String shortText = "Thanks, Maya! Thursday works.";
        LiveReplyState done =
                reply("complete", "Here you go\n```text\n" + shortText + "\n```", false);
        check(shortText.equals(occupied.copyText(done, false)));
        check(occupied.field == null && done.turns.size() == 1);
        check(editable.copyText(done, false) == null);
        check(shortText.equals(editable.insertText(done)));
        check(occupied.insertText(done) == null);
        check(editable.insertText(reply("complete", shortText, true)) == null);
        done.reconnect();
        check(editable.insertText(done) == null);
        done.reconnecting = false;
        check(shortText.equals(editable.copyText(done, true)));
        check(LiveReplySource.NONE.copyText(done, false) == null);

        for (String phase :
                new String[] {"queued", "working", "waiting", "failed", "interrupted"}) {
            LiveReplyState partial = reply(phase, shortText, false);
            check(occupied.copyText(partial, false) == null);
            check(editable.insertText(partial) == null);
            check(editable.copyText(partial, true) == null);
        }
        check(occupied.copyText(reply("complete", shortText, true), false) == null);
        LiveReplyState preview = reply("working", "Preview", false);
        check(preview.apply(2, "studio", "thread", "turn", "complete", "", false, "", "", false));
        check(occupied.copyText(preview, false) == null);
        check(editable.insertText(preview) == null);
        LiveReplyState stopped = reply("working", "Preview", false);
        stopped.stop();
        check(
                stopped.apply(
                        2,
                        "studio",
                        "thread",
                        "turn",
                        "complete",
                        shortText,
                        false,
                        "",
                        "",
                        false));
        check(occupied.copyText(stopped, false) == null);
        check(editable.insertText(stopped) == null);

        for (String text :
                new String[] {
                    "",
                    "  ",
                    "\u00a0\u200d",
                    "a\u202eb",
                    "a\u0000b",
                    "a\ud800",
                    "a\ue000",
                    "a\u2028b",
                    "x".repeat(2001)
                }) {
            check(occupied.copyText(reply("complete", text, false), false) == null);
            check(editable.insertText(reply("complete", text, false)) == null);
        }
        for (String text : new String[] {"x".repeat(2000), "Yes\nThursday", "👩‍💻"}) {
            check(text.equals(occupied.copyText(reply("complete", text, false), false)));
        }
    }

    private static void undoAfterRefusal() {
        for (boolean selection : new boolean[] {false, true}) {
            LiveReplySource target = new LiveReplySource(APP, "Chat", "one", "old", selection);
            LiveReplySource other = new LiveReplySource(APP, "Chat", "two", "old", selection);
            Edit undo = Edit.INSERT.completed(target, "applied");
            check(undo.canUndo(target, "one"));
            check(!undo.canUndo(other, "one") && !undo.canUndo(chat("one"), "one"));
            check(!Edit.INSERT.canUndo(target, "one")); // A new reply in the same editor.
            for (String refusal : new String[] {"stopped", "busy", "unavailable", "protected"}) {
                undo = undo.prepared(refusal);
                check(undo == Edit.UNDO && undo.canUndo(target, "one"));
            }
            for (String reason : new String[] {"stale", "invalid", "disabled", "duplicate", ""}) {
                check(undo.prepared(reason) == Edit.CLOSED);
            }
            check(Edit.INSERT.prepared("protected") == Edit.INSERT);
            check(Edit.CLOSED.prepared("protected") == Edit.CLOSED);
            Edit dispatched = undo.prepared("ready");
            check(dispatched == Edit.CLOSED && dispatched.prepared("stopped") == Edit.CLOSED);
            for (String result : new String[] {"stale", "unverified", "stopped", "unavailable"}) {
                check(undo.completed(target, result) == Edit.CLOSED);
                check(Edit.INSERT.completed(target, result) == Edit.CLOSED);
            }
            check(undo.completed(target, "applied") == Edit.CLOSED);
            check(Edit.INSERT.completed(chat("one"), "applied") == Edit.CLOSED);
        }
    }

    private static void rewrite() {
        String text = "  Будь ласка 🌍\nДякую!  ";
        LiveReplySource range = new LiveReplySource(APP, "Chat", "handle", text, true);
        LiveReplySource normal = range.forQuestion(false);
        check(normal.field == null && normal.excerpt == null);
        check(normal.prompt("Why?", false).equals("Why?"));
        check(normal.insertText(reply("complete", "Yes", false)) == null);
        check("Yes".equals(normal.copyText(reply("complete", "Yes", false), false)));
        check(range.forQuestion(true) == range && range.selection);
        check(range.prompt("Nicer", false).endsWith("\n" + text));
        check(!range.prompt("Shorter", true).contains(text));
        String block = "```text\n" + text + "\n```";
        LiveReplyState answer = reply("complete", block, false);
        check(text.equals(range.insertText(answer)));
        check(range.copyText(answer, false) == null);
        check(range.copyText(answer, true) != null);
        check(range.insertText(reply("working", block, false)) == null);
        check(range.insertText(reply("complete", block, true)) == null);
        for (String bad :
                new String[] {
                    "Sure!",
                    "Here it is:\n" + block,
                    block + "\ncomment",
                    block + block,
                    "```text\nnever closed",
                    "```text\n\n```",
                    "```text\nwrong\u202e\n```"
                }) {
            check(range.insertText(reply("complete", bad, false)) == null);
        }
        check("Plain".equals(range.copyText(reply("complete", "Plain", false), false)));
        check(range.withoutReplacement("handle").excerpt == null);
        // The log shows only what the user typed, also after T3 gives the whole prompt back.
        check(LiveReplySource.instruction(range.prompt("Nicer", false)).equals("Nicer"));
        check(LiveReplySource.instruction(range.prompt("Shorter", true)).equals("Shorter"));
        check(LiveReplySource.instruction("Rewrite it").equals("Rewrite it"));
        check(text.equals(range.rewritten(answer)) && normal.rewritten(answer) == null);
    }

    /** Without Replace, the new text can still be copied, and only then. */
    private static void copyInstead() {
        LiveReplyState done = reply("complete", "```text\nUpdated draft\n```", false);
        LiveReplySource found = new LiveReplySource(APP, "Chat", "handle", "Test draft", true);
        LiveReplySource unbound = new LiveReplySource("text", "", null, "Test draft", true);
        check(unbound.insertText(done) == null);
        check("Updated draft".equals(unbound.fallbackText(done)));
        check("Updated draft".equals(found.insertText(done)));
        check(found.fallbackText(done) == null);
        // Phone Use refused the field later, and the handle is gone.
        LiveReplySource retired = found.withoutReplacement("handle");
        check(retired.insertText(done) == null);
        check("Updated draft".equals(retired.fallbackText(done)));
        // Spaces at the ends belong to the new text, as with Replace.
        LiveReplyState spaced = reply("complete", "```text\n tomorrow \n```", false);
        check(" tomorrow ".equals(found.insertText(spaced)));
        check(" tomorrow ".equals(unbound.fallbackText(spaced)));
        check(" tomorrow ".equals(retired.fallbackText(spaced)));
        check(" tomorrow ".equals(LiveBlocks.of(spaced.answer()).get(0).text));
        check("Plain".equals(unbound.fallbackText(reply("complete", "Plain", false))));
        // Phone Use starting retires the fields of every chat. That makes no other answer new text.
        LiveReplyState other = reply("complete", "Dark mode is on", false);
        check(chat("field").withoutReplacement("field").fallbackText(other) == null);
        check(retired.withoutReplacement(retired.field).fallbackText(done) != null);
        check(retired.next(null).fallbackText(other) == null);
        // An ordinary question over an app never meant its answer for a field.
        check(chat(null).fallbackText(done) == null);
        for (String phase : new String[] {"working", "failed", "interrupted"})
            check(unbound.fallbackText(reply(phase, "Updated draft", false)) == null);
        check(unbound.fallbackText(reply("complete", "Updated", true)) == null);
    }

    private static void rewriteField() {
        LiveReplySource found = new LiveReplySource(APP, "Chat", "handle", "Test draft", true);
        LiveReplySource none = new LiveReplySource(APP, "Chat", null);
        String text = "Test draft";
        check(RewriteField.next(found, "rewrite", text, 1, 200) == RewriteField.Next.REPLACE);
        check(RewriteField.next(found, "rewrite", text, 3, 2_400) == RewriteField.Next.REPLACE);
        // Another selection is never taken for this one, and looking again can't change that.
        check(RewriteField.next(found, "rewrite", "draft", 1, 200) == RewriteField.Next.COPY);
        LiveReplySource unbound = new LiveReplySource(APP, "Chat", null, text, true);
        check(RewriteField.next(unbound, "rewrite", text, 1, 200) == RewriteField.Next.COPY);
        // The keyboard of the app was still on its way back.
        for (String moving : new String[] {"protected", "busy"}) {
            check(RewriteField.next(none, moving, text, 1, 200) == RewriteField.Next.AGAIN);
            check(RewriteField.next(none, moving, text, 2, 1_250) == RewriteField.Next.AGAIN);
            check(RewriteField.next(none, moving, text, 2, 1_251) == RewriteField.Next.COPY);
            check(RewriteField.next(none, moving, text, 3, 200) == RewriteField.Next.COPY);
        }
        // The main thread can be late for a look, or for its result.
        check(RewriteField.mayLook(0) && RewriteField.mayLook(1_500));
        check(!RewriteField.mayLook(1_501));
        check(RewriteField.next(found, "rewrite", text, 1, 2_501) == RewriteField.Next.COPY);
        // "ambiguous": Messages in landscape hides the recipient while the keyboard is open.
        for (String refused :
                new String[] {"ambiguous", "occupied", "remembered", "disabled", "stale", ""})
            check(RewriteField.next(none, refused, text, 1, 200) == RewriteField.Next.COPY);
    }

    public static void main(String[] args) {
        copyAfterRestart();
        copyInstead();
        rewriteField();
        rewrite();
        undoAfterRefusal();
        check(!LiveReplySource.sameDisclosure(true, false, true));
        check(!LiveReplySource.sameDisclosure(true, true, false));
        check(LiveReplySource.sameDisclosure(true, false, false));
        check(LiveReplySource.sameDisclosure(true, true, true));
        check(LiveReplySource.sameDisclosure(false, false, true));
        // An expanded card covers up to 82% of the screen. Never send it with the next ask.
        check(LiveReplySource.uncoveredHeight(1000, 2000, 360) == 0);
        check(LiveReplySource.uncoveredHeight(1000, 2000, 499) == 0);
        check(LiveReplySource.uncoveredHeight(1000, 2000, 500) == 250);
        check(LiveReplySource.uncoveredHeight(1000, 2000, 1301) == 650);
        check(LiveReplySource.uncoveredHeight(1000, 2000, 2000) == 0);
        check(LiveReplySource.uncoveredHeight(1000, 0, 0) == 0);
        LiveReplySource a = LiveReplySource.NONE.next(chat("field-a"));
        check("field-a".equals(a.field));
        // A gesture over the same draft may cross an expiry, unlink or New chat.
        LiveReplySource expired = a.withoutReplacement("field-a");
        check(expired.field == null && APP.equals(expired.name) && "Chat".equals(expired.label));
        check(a.withoutReplacement("another-field") == a);
        check(a.withoutReplacement(null) == a);
        check(expired.withoutReplacement("field-a") == expired);

        // "Make it shorter", typed in the card, still belongs to the first chat.
        check(a.next(null) == a);
        check(a.next(null).next(null) == a);

        // Another chat in the same app, whose field is in use or can't be read.
        LiveReplySource b = a.next(chat(null));
        check(b.field == null && APP.equals(b.name));
        // Nor does the first field come back with a reply typed in the card after that.
        check(b.next(null).field == null);

        // Another chat in the same app with an empty field.
        check("field-b".equals(a.next(chat("field-b")).field));
        check("field-b".equals(b.next(chat("field-b")).field));

        // An unknown app, and the camera, which has no app at all.
        check(a.next(new LiveReplySource("", "", null)).field == null);
        check(a.next(new LiveReplySource("org.example.mail", "Mail", null)).field == null);

        // A refused question goes back into the prompt with its own place, and is sent again.
        LiveReplySource refused = chat("field-b");
        check("field-b".equals(a.next(refused).next(refused).field));

        check(LiveReplySource.NONE.next(null).field == null);
        System.out.println("Live reply source checks passed");
    }
}
