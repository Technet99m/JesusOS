package org.jesusos.assistant.fixture;

import java.util.Map;
import org.jesusos.assistant.fixture.DemoThreads.Chat;
import org.jesusos.assistant.fixture.DemoThreads.Destination;
import org.jesusos.assistant.fixture.DemoThreads.State;

public final class DemoThreadsTest {
    private static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError();
        }
    }

    private static DemoThreads start() {
        DemoThreads book = DemoThreads.restore(Map.of());
        check(book.current == null);
        book.create(Destination.PHONE);
        return book;
    }

    private static void stopAndRetry() {
        DemoThreads book = start();
        book.edit("  ");
        check(book.send() == null);
        book.edit("first draft");
        Object stopped = book.send();
        check(stopped != null && book.send() == null);
        book.stop();
        check(book.current.state == State.STOPPED);
        check(book.current.draft.equals("first draft"));
        book.edit("second draft");
        Object retry = book.send();
        check(!book.complete(stopped, "late reply"));
        check(book.complete(retry, "done"));
        check(!book.complete(retry, "duplicate"));
        check(book.current.turns.size() == 1);
        check(book.current.turns.get(0).prompt.equals("second draft"));
        check(book.current.draft.isEmpty());
    }

    private static void isolateAndRestore() {
        DemoThreads book = start();
        Chat first = book.current;
        book.edit("one");
        Object pending = book.send();
        book.create(Destination.PHONE);
        check(first.state == State.PAUSED);
        book.edit("two");
        Object second = book.send();
        check(!book.complete(pending, "wrong thread"));
        check(book.complete(second, "reply"));
        book.edit("follow-up");
        book.create(Destination.SIMULATED_FARM);
        book.edit("three\n💬");
        Object interrupted = book.send();

        DemoThreads restored = DemoThreads.restore(book.snapshot());
        check(restored.current.destination == Destination.SIMULATED_FARM);
        check(restored.current.draft.equals("three\n💬"));
        check(restored.current.state == State.PAUSED);
        check(!restored.complete(interrupted, "stale"));
        check(restored.current.turns.isEmpty());
        restored.select(restored.chats.get(0));
        check(restored.current.draft.equals("one"));
        check(restored.current.turns.isEmpty());
        restored.select(restored.chats.get(1));
        check(restored.current.draft.equals("follow-up"));
        check(restored.current.turns.size() == 1);
        check(restored.current.turns.get(0).reply.equals("reply"));
        check(restored.current.destination == Destination.PHONE);
    }

    private static void offlineAndDelete() {
        DemoThreads book = start();
        book.edit("preserved");
        Object pending = book.send();
        book.setOffline(true);
        check(!book.complete(pending, "late"));
        check(book.send() == null);
        DemoThreads restored = DemoThreads.restore(book.snapshot());
        check(restored.offline && restored.current.state == State.OFFLINE);
        restored.setOffline(false);
        check(restored.current.draft.equals("preserved"));
        check(restored.current.turns.isEmpty());
        Object retry = restored.send();
        check(retry != null);
        restored.deleteCurrent();
        check(restored.current == null && restored.chats.isEmpty());
        restored.create(Destination.SIMULATED_FARM);
        check(!restored.complete(retry, "deleted"));
        check(restored.current.id == 2 && restored.current.draft.isEmpty());
    }

    private static void boundaries() {
        DemoThreads book = start();
        try {
            book.edit("a".repeat(DemoThreads.MAX_DRAFT + 1));
            throw new AssertionError("Oversized draft accepted");
        } catch (IllegalStateException expected) {
            check(book.current.draft.isEmpty());
        }
        for (int i = 0; i < DemoThreads.MAX_TURNS; i++) {
            book.edit("a".repeat(DemoThreads.MAX_DRAFT));
            check(book.complete(book.send(), "done"));
        }
        check(book.send() == null && book.current.turns.size() == DemoThreads.MAX_TURNS);
        for (int i = 1; i < DemoThreads.MAX_CHATS; i++) {
            book.create(Destination.PHONE);
        }
        try {
            book.create(Destination.PHONE);
            throw new AssertionError("Thread limit ignored");
        } catch (IllegalStateException expected) {
            check(book.chats.size() == DemoThreads.MAX_CHATS);
        }
        Map<String, String> corrupted = book.snapshot();
        corrupted.put("0.destination", "other");
        try {
            DemoThreads.restore(corrupted);
            throw new AssertionError("Invalid destination accepted");
        } catch (IllegalArgumentException expected) {
            // Never silently choose another destination.
        }
    }

    public static void main(String[] args) {
        stopAndRetry();
        isolateAndRestore();
        offlineAndDelete();
        boundaries();
    }
}
