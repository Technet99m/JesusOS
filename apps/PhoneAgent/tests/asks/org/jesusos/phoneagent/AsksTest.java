package org.jesusos.phoneagent;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class AsksTest {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Context context = new Context();

    public static void main(String[] args) throws Exception {
        answers();
        replay();
        edits();
        expiry();
        cancelled();
        locked();
        runs();
        bar();
        cut();
        System.out.println("Approval checks passed");
    }

    private static void answers() throws Exception {
        for (String[] each : new String[][] {{"accept", null}, {"decline", "refused"}}) {
            CompletableFuture<String> result = approve(ask("Install Notes 2.1"), "call-a");
            Bundle shown = shown();
            same("app", shown.getString("kind"));
            same("Install Notes 2.1", shown.getString("text"));
            same("call-a", shown.getString("call"));
            check(!shown.getBoolean("editable") && !shown.getBoolean("cut"));
            same("shown", on(() -> Asks.claim(shown.getString("id"))));
            check(!result.isDone());
            same("answered", answer(shown, each[0], ""));
            same(each[1], result.get(5, TimeUnit.SECONDS));
            none();
        }
        // Nothing else counts as a yes, and a wrong answer leaves the question open.
        CompletableFuture<String> result = approve(ask("Install Notes 2.1"), "call-a");
        Bundle shown = shown();
        for (String wrong : new String[] {"", "yes", "ACCEPT", "none", "hidden", "edit"})
            same("invalid", answer(shown, wrong, "Install something else"));
        same("stale", on(() -> Asks.answer(shown.getString("id"), null)));
        check(!result.isDone());
        answer(shown, "decline", "");
        same("refused", result.get(5, TimeUnit.SECONDS));
    }

    /** The same request again is a new question, which an old answer doesn't fit. */
    private static void replay() throws Exception {
        CompletableFuture<String> first = approve(ask("Remove Maps"), "call-a");
        Bundle old = shown();
        answer(old, "accept", "");
        same(null, first.get(5, TimeUnit.SECONDS));
        same("stale", answer(old, "accept", ""));

        CompletableFuture<String> second = approve(ask("Remove Maps"), "call-a");
        Bundle fresh = shown();
        same(old.getString("seen"), fresh.getString("seen"));
        check(!old.getString("id").equals(fresh.getString("id")));
        same("stale", on(() -> Asks.claim(old.getString("id"))));
        same("stale", answer(old, "accept", ""));
        check(!second.isDone());

        // The right question, but other content than the user saw.
        Bundle other = copy(fresh, "0000");
        same("stale", answer(other, "accept", ""));
        check(!second.isDone());

        // One question at a time, whatever chat it comes from.
        same("busy", approve(ask("Remove Maps"), "call-b").get(5, TimeUnit.SECONDS));
        same(fresh.getString("id"), shown().getString("id"));
        same("call-a", shown().getString("call"));
        answer(fresh, "decline", "");
        same("refused", second.get(5, TimeUnit.SECONDS));
    }

    private static void edits() throws Exception {
        CompletableFuture<String> got = new CompletableFuture<>();
        AskFirst.Ask message = new AskFirst.Ask("message", "", "Hi", "Chat", "Send", 2, false);
        check(
                on(
                        () ->
                                Asks.open(
                                        context,
                                        message,
                                        true,
                                        "call-a",
                                        (how, text) -> got.complete(how + ":" + text))));
        check(on(Asks::waiting));
        Bundle shown = shown();
        check(shown.getBoolean("editable"));
        same("invalid", answer(shown, "edit", " "));
        same("answered", answer(shown, "edit", "Hello"));
        same("edit:Hello", got.get(5, TimeUnit.SECONDS));
        check(!on(Asks::waiting));
    }

    private static void expiry() throws Exception {
        CompletableFuture<String> result = approve(ask("Pair Headset"), "call-a");
        Bundle old = shown();
        on(() -> Asks.claim(old.getString("id")));
        SystemClock.advance(240_001);
        same("unanswered", result.get(5, TimeUnit.SECONDS));
        none();
        same("stale", answer(old, "accept", ""));
        // The caller can wait for less time, not for more.
        result = approve(ask("Pair Headset"), "call-a", 10_000, () -> false);
        Bundle brief = shown();
        on(() -> Asks.claim(brief.getString("id")));
        SystemClock.advance(10_001);
        same("unanswered", result.get(5, TimeUnit.SECONDS));
        none();
    }

    private static void cancelled() throws Exception {
        AtomicBoolean gone = new AtomicBoolean();
        CompletableFuture<String> result =
                approve(ask("Pair Headset"), "call-a", 240_000, gone::get);
        Bundle old = shown();
        gone.set(true);
        same("unanswered", result.get(5, TimeUnit.SECONDS));
        none();
        same("stale", answer(old, "accept", ""));
        // Nobody waits any more by the time the tap arrives.
        gone.set(false);
        AtomicBoolean late = new AtomicBoolean();
        result = approve(ask("Pair Headset"), "call-a", 240_000, late::get);
        Bundle shown = shown();
        on(
                () -> {
                    late.set(true);
                    return Asks.answer(shown.getString("id"), reply(shown, "accept", ""));
                });
        same("unanswered", result.get(5, TimeUnit.SECONDS));
        result = approve(ask("Pair Headset"), "call-a", 240_000, () -> true);
        same("unanswered", result.get(5, TimeUnit.SECONDS));
        none();
    }

    private static void locked() throws Exception {
        Runnable[][] states = {
            {() -> context.guard.locked = true, () -> context.guard.locked = false},
            {() -> context.power.on = false, () -> context.power.on = true},
            {() -> context.users.system = false, () -> context.users.system = true},
            {() -> context.users.foreground = false, () -> context.users.foreground = true},
            {() -> context.users.unlocked = false, () -> context.users.unlocked = true},
        };
        for (Runnable[] state : states) {
            state[0].run();
            same("locked", approve(ask("Remove Maps"), "call-a").get(5, TimeUnit.SECONDS));
            none();
            state[1].run();
            // Locked while the question was open. Later the same tap is worth nothing.
            CompletableFuture<String> result = approve(ask("Remove Maps"), "call-a");
            Bundle shown = shown();
            String early =
                    on(
                            () -> {
                                state[0].run();
                                same("locked", Asks.claim(shown.getString("id")));
                                return Asks.answer(shown.getString("id"), reply(shown, "accept", ""));
                            });
            same("locked", early);
            same("locked", result.get(5, TimeUnit.SECONDS));
            none();
            state[1].run();
            same("stale", answer(shown, "accept", ""));
        }
    }

    /** Phone Use could tap the answer itself. */
    private static void runs() throws Exception {
        AgentService.running = true;
        same("busy", approve(ask("Remove Maps"), "call-a").get(5, TimeUnit.SECONDS));
        none();
        AgentService.running = false;
    }

    private static void bar() throws Exception {
        // No bar, but a card that needs longer to find its chat.
        CompletableFuture<String> result = approve(ask("Remove Maps"), "call-a");
        Bundle slow = shown();
        SystemClock.advance(5_000);
        same("shown", on(() -> Asks.claim(slow.getString("id"))));
        SystemClock.advance(20_000);
        same("answered", answer(slow, "accept", ""));
        same(null, result.get(5, TimeUnit.SECONDS));
        // No card and no bar.
        result = approve(ask("Remove Maps"), "call-a");
        shown();
        SystemClock.advance(12_001);
        same("hidden", result.get(5, TimeUnit.SECONDS));
        none();
        // The bar asks if no card has claimed the question in time.
        AgentService.connected = true;
        for (String[] each : new String[][] {{"accept", null}, {"decline", "refused"}}) {
            result = approve(ask("Remove Maps"), "call-a");
            shown();
            SystemClock.advance(1_501);
            until(() -> AgentService.bar != null);
            java.util.function.Consumer<String> tap = AgentService.bar;
            main.post(() -> tap.accept(each[0]));
            same(each[1], result.get(5, TimeUnit.SECONDS));
            none();
            // The button of a question that is gone.
            CompletableFuture<String> next = approve(ask("Remove Maps"), "call-a");
            Bundle fresh = shown();
            on(
                    () -> {
                        tap.accept("accept");
                        return null;
                    });
            check(!next.isDone());
            answer(fresh, "decline", "");
            same("refused", next.get(5, TimeUnit.SECONDS));
        }
        // A card that comes late takes it over.
        result = approve(ask("Remove Maps"), "call-a");
        Bundle shown = shown();
        on(() -> Asks.claim(shown.getString("id")));
        SystemClock.advance(1_501);
        on(() -> null);
        check(AgentService.bar == null);
        answer(shown, "decline", "");
        same("refused", result.get(5, TimeUnit.SECONDS));

        // Phone Use disconnects while only its bar asks.
        result = approve(ask("Remove Maps"), "call-a");
        shown();
        SystemClock.advance(1_501);
        until(() -> AgentService.bar != null);
        on(
                () -> {
                    Asks.barGone();
                    return null;
                });
        same("hidden", result.get(5, TimeUnit.SECONDS));
        none();
        // A card has taken over from the bar by then, or still can.
        for (boolean barred : new boolean[] {true, false}) {
            result = approve(ask("Remove Maps"), "call-a");
            Bundle card = shown();
            if (barred) {
                SystemClock.advance(1_501);
                until(() -> AgentService.bar != null);
                same("shown", on(() -> Asks.claim(card.getString("id"))));
            }
            on(
                    () -> {
                        Asks.barGone();
                        return null;
                    });
            same("answered", answer(card, "accept", ""));
            same(null, result.get(5, TimeUnit.SECONDS));
        }
        AgentService.connected = false;
    }

    /** What doesn't fit on the card can't be allowed. */
    private static void cut() throws Exception {
        AskFirst.Ask cut = new AskFirst.Ask("app", "", "Remove …", "", "", -1, true);
        same("unanswered", approve(cut, "call-a").get(5, TimeUnit.SECONDS));
        same("unanswered", approve(null, "call-a").get(5, TimeUnit.SECONDS));
        same("unanswered", approve(ask("Remove Maps"), null).get(5, TimeUnit.SECONDS));
        CompletableFuture<String> got = new CompletableFuture<>();
        on(() -> Asks.open(context, cut, true, "", (how, text) -> got.complete(how)));
        Bundle shown = shown();
        check(!shown.getBoolean("editable"));
        same("invalid", answer(shown, "accept", ""));
        same("invalid", answer(shown, "edit", "Remove Maps"));
        same("answered", answer(shown, "decline", ""));
        same("decline", got.get(5, TimeUnit.SECONDS));
    }

    private static AskFirst.Ask ask(String text) {
        return new AskFirst.Ask("app", "Change apps?", text, "", "", -1, false);
    }

    private static CompletableFuture<String> approve(AskFirst.Ask ask, String call) {
        return approve(ask, call, Long.MAX_VALUE / 2, () -> false);
    }

    private static CompletableFuture<String> approve(
            AskFirst.Ask ask, String call, long wait, BooleanSupplier gone) {
        CompletableFuture<String> result = new CompletableFuture<>();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                result.complete(Asks.approve(context, ask, call, wait, gone));
                            } catch (RuntimeException failed) {
                                result.completeExceptionally(failed);
                            }
                        });
        worker.setDaemon(true);
        worker.start();
        return result;
    }

    /** What the assistant reads. */
    private static Bundle describe() {
        return on(
                () -> {
                    Bundle reply = new Bundle();
                    Asks.describe(reply);
                    return reply.getBundle("ask");
                });
    }

    private static Bundle shown() throws Exception {
        until(() -> describe() != null);
        return describe();
    }

    private static void none() throws Exception {
        until(() -> describe() == null);
        check(AgentService.bar == null);
    }

    private static String answer(Bundle shown, String how, String text) {
        return on(() -> Asks.answer(shown.getString("id"), reply(shown, how, text)));
    }

    private static Bundle reply(Bundle shown, String how, String text) {
        Bundle out = new Bundle();
        out.putString("seen", shown.getString("seen"));
        out.putString("answer", how);
        out.putString("text", text);
        return out;
    }

    private static Bundle copy(Bundle shown, String seen) {
        Bundle out = new Bundle();
        out.putString("id", shown.getString("id"));
        out.putString("seen", seen);
        return out;
    }

    private static <T> T on(Supplier<T> work) {
        CompletableFuture<T> done = new CompletableFuture<>();
        main.post(
                () -> {
                    try {
                        done.complete(work.get());
                    } catch (RuntimeException | AssertionError failed) {
                        done.completeExceptionally(failed);
                    }
                });
        return done.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static void until(BooleanSupplier ready) throws InterruptedException {
        long end = System.nanoTime() + 5_000_000_000L;
        while (!ready.getAsBoolean()) {
            check(System.nanoTime() < end);
            Thread.sleep(2);
        }
    }

    private static void same(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
