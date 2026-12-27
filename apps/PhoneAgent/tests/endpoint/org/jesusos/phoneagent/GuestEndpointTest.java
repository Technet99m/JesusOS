package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs the real GuestEndpoint and Decisions on the host, with the fakes in this directory. */
public final class GuestEndpointTest {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final AtomicInteger actions = new AtomicInteger();

    public static void main(String[] args) {
        try {
            GuestEndpoint endpoint = new GuestEndpoint(new Context());
            cancelsDuringAct();
            cancelRevokesQueuedAction();
            ignoredCancelKeepsAction();
            actsOnce();
            closes(endpoint);
        } catch (Throwable failed) {
            failed.printStackTrace();
            System.exit(1); // The workers would keep the process alive.
        }
        System.out.println("Guest endpoint checks passed");
    }

    private static void cancelsDuringAct() throws Exception {
        String id = begin("one", true);
        CompletableFuture<String> act = act("one", id);
        until(() -> actions.get() == 1); // The act now waits for a next screen that never comes.
        long began = System.nanoTime();
        check("stopped", get(send("{\"op\":\"cancel\",\"taskId\":\"one\"}")));
        check("stopped", get(act));
        check(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 3);
    }

    private static void cancelRevokesQueuedAction() throws Exception {
        String id = begin("two", true);
        CountDownLatch busy = block();
        CompletableFuture<String> act = act("two", id);
        until(() -> "working".equals(Decisions.status())); // Accepted, but still queued.
        CompletableFuture<String> cancel = send("{\"op\":\"cancel\",\"taskId\":\"two\"}");
        Thread.sleep(200);
        busy.countDown();
        check("stopped", get(cancel));
        check("stopped", get(act));
        drain();
        check(actions.get() == 0);
    }

    private static void ignoredCancelKeepsAction() throws Exception {
        String id = begin("three", false);
        CountDownLatch busy = block();
        CompletableFuture<String> act = act("three", id);
        until(() -> "working".equals(Decisions.status()));
        CompletableFuture<String> cancel = send("{\"op\":\"cancel\",\"taskId\":\"three\"}");
        Thread.sleep(200);
        busy.countDown();
        check("stale", get(cancel));
        until(() -> actions.get() == 1);
        main.post(() -> Decisions.clear("done"));
        check("done", get(act));
    }

    private static void actsOnce() throws Exception {
        String id = begin("four", true);
        List<CompletableFuture<String>> acts = new ArrayList<>();
        for (int i = 0; i < 8; i++) acts.add(act("four", id));
        // More clients than workers: every loser is refused while the winner still waits.
        until(() -> acts.stream().filter(CompletableFuture::isDone).count() == 7);
        until(() -> actions.get() == 1);
        check("working", get(send("{\"op\":\"status\",\"taskId\":\"four\"}")));
        main.post(() -> Decisions.clear("done"));
        int won = 0;
        for (CompletableFuture<String> act : acts) {
            String state = get(act);
            if ("done".equals(state)) won++;
            else check("stale", state);
        }
        drain();
        check(won == 1 && actions.get() == 1);
    }

    private static void closes(GuestEndpoint endpoint) throws Exception {
        String id = begin("five", true);
        CompletableFuture<String> act = act("five", id);
        until(() -> actions.get() == 1);
        endpoint.close();
        check("", get(act)); // Closed without a reply.
        until(() -> guests() == 0);
        GuestEndpoint again = new GuestEndpoint(new Context());
        check("working", get(send("{\"op\":\"status\",\"taskId\":\"five\"}")));
        again.close();
        until(() -> guests() == 0);
    }

    private static long guests() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("phone-guest"))
                .count();
    }

    /** Starts a task on the main thread, observes it as a client and returns the observation ID. */
    private static String begin(String task, boolean cancellable) throws Exception {
        InteractiveConsent.cancellable = cancellable ? task : null;
        actions.set(0);
        main.post(
                () -> {
                    Decisions.begin(task);
                    try {
                        Decisions.offer(new JSONObject(), action -> actions.incrementAndGet());
                    } catch (JSONException impossible) {
                        throw new AssertionError(impossible);
                    }
                });
        drain();
        String reply = get(raw("{\"op\":\"observe\",\"taskId\":\"" + task + "\"}"));
        return new JSONObject(reply).getString("id");
    }

    private static CompletableFuture<String> act(String task, String id) {
        return send(
                "{\"op\":\"act\",\"taskId\":\""
                        + task
                        + "\",\"id\":\""
                        + id
                        + "\",\"decision\":{\"action\":\"back\"}}");
    }

    private static CompletableFuture<String> send(String request) {
        return raw(request).thenApply(GuestEndpointTest::state);
    }

    private static String state(String reply) {
        try {
            return reply.isEmpty() ? "" : new JSONObject(reply).getString("state");
        } catch (JSONException invalid) {
            throw new AssertionError(invalid);
        }
    }

    private static CompletableFuture<String> raw(String request) {
        CompletableFuture<String> reply = new CompletableFuture<>();
        ByteArrayOutputStream output =
                new ByteArrayOutputStream() {
                    @Override
                    public void close() {
                        reply.complete(new String(toByteArray(), StandardCharsets.UTF_8));
                    }
                };
        LocalServerSocket.connect(
                new LocalSocket(
                        new ByteArrayInputStream((request + "\n").getBytes(StandardCharsets.UTF_8)),
                        output));
        return reply;
    }

    /** Keeps the main thread busy until the latch opens. */
    private static CountDownLatch block() {
        CountDownLatch busy = new CountDownLatch(1);
        main.post(
                () -> {
                    try {
                        busy.await();
                    } catch (InterruptedException ignored) {
                    }
                });
        return busy;
    }

    private static void drain() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        main.post(done::countDown);
        check(done.await(5, TimeUnit.SECONDS));
    }

    private static String get(CompletableFuture<String> reply) throws Exception {
        return reply.get(5, TimeUnit.SECONDS);
    }

    private static void until(BooleanSupplier ready) throws Exception {
        for (int i = 0; i < 500 && !ready.getAsBoolean(); i++) Thread.sleep(10);
        check(ready.getAsBoolean());
    }

    private static void check(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
