package org.jesusos.assistant.demo;

import java.util.Map;
import java.util.UUID;
import org.json.JSONObject;

/** Run with the platform implementation of org.json before the SDK stubs. No device required. */
public final class ReplayTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        SharedDraft.confirm(SharedDraft.from("Riverstone"), 10L);
        LocalThreads book = LocalThreads.restore(Map.of());
        check(book.createDraft(SharedDraft.take(20L)));
        check(SharedDraft.take(21L) == null);
        for (int i = 0; i < 64; i++) check(book.createDraft(SharedDraft.from("Riverstone")));
        check(book.ids().size() == 1);
        book.edit(LinkedOutbox.LAB_INSTRUCTION);
        String quote = book.context().excerpt;
        String question = "What was the selected word?";
        String thread = "demo-riverstone";
        UUID first = UUID.randomUUID();
        check(LinkedOutbox.latest(null) == null);
        check(!LinkedOutbox.submit(null, first, "", question, thread));
        check(!LinkedOutbox.submit(null, first, "Other", book.draft(), ""));
        check(!LinkedOutbox.submit(null, first, quote, "Other", ""));
        check(LinkedOutbox.latest(null) == null);
        check(LinkedOutbox.submit(null, first, quote, "follow up on this comment", ""));
        JSONObject turn = LinkedOutbox.latest(null);
        check(turn.getString("id").equals(first.toString()));
        check(turn.getString("threadId").equals(thread));
        check(turn.getString("reply").equals("What inspired you to choose Riverstone?"));
        java.lang.reflect.Field memory = LinkedOutbox.class.getDeclaredField("latest");
        memory.setAccessible(true);
        memory.set(null, null);
        LinkedOutbox.resume(new JSONObject(turn.toString()));
        check(LinkedOutbox.latest(null).getString("id").equals(first.toString()));
        UUID next = UUID.randomUUID();
        check(!LinkedOutbox.submit(null, next, quote, question, thread));
        check(!LinkedOutbox.submit(null, next, "", question, "different"));
        check(LinkedOutbox.latest(null).getString("id").equals(first.toString()));
        check(LinkedOutbox.submit(null, next, "", question, thread));
        JSONObject reply = LinkedOutbox.latest(null);
        check(reply.getString("threadId").equals(thread));
        check(reply.getString("id").equals(next.toString()));
        check(reply.getString("reply").equals("The selected word was Riverstone."));
        check(!LinkedOutbox.submit(null, UUID.randomUUID(), "", question, thread));
        String bars = "red,yellow,magenta,green,blue";
        check(
                VisualOutbox.reply(VisualOutbox.submit(null, "org.lineageos.jelly"))
                        .equals("Browser (org.lineageos.jelly): " + bars));
        check(VisualOutbox.reply(VisualOutbox.submit(null, "")).equals(bars));
        System.out.println("Offline replay passed");
    }
}
