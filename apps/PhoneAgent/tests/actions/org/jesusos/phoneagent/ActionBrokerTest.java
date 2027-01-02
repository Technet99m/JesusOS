package org.jesusos.phoneagent;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Runs the real broker with made-up actions. Needs only the JSON library. */
public final class ActionBrokerTest {
    private static final String CALL = "ab".repeat(32);

    /** An app message: one target that the test can change at any time. */
    private static final class Send implements DeviceAction {
        String to = "Anna", version = "1", stop;
        boolean access = true, fails, silent;
        final List<String> sent = new ArrayList<>(), dropped = new ArrayList<>();
        int plans;

        @Override
        public String about() {
            return "Send a text. Arguments: text.";
        }

        @Override
        public List<Consent> needs() {
            return List.of(new Consent("inbox", "Turn on Inbox.", () -> access, () -> {}));
        }

        @Override
        public Plan plan(JSONObject args) throws Refusal {
            plans++;
            if (stop != null) throw new Refusal(stop);
            Object text = args.remove("text"); // The next plan still has to get it.
            if (!(text instanceof String)) throw new Refusal("invalid");
            if (silent) return Plan.free(gone -> new JSONObject());
            return Plan.ask(
                            AskFirst.MESSAGE,
                            "Send this?",
                            "To " + to + "\n" + text,
                            "Chat · org.chat",
                            gone -> {
                                sent.add(to + ": " + text);
                                if (fails) throw new IllegalStateException("private " + text);
                                return new JSONObject().put("state", "sent");
                            })
                    .bind(version);
        }

        @Override
        public void dropped(JSONObject args) {
            dropped.add(args.optString("text"));
            throw new IllegalStateException();
        }
    }

    /** A free read, which asks for one special target. */
    private static final class Open implements DeviceAction {
        boolean special, screen;
        CountDownLatch hold;
        final CountDownLatch began = new CountDownLatch(1);

        @Override
        public String about() {
            return "Open";
        }

        @Override
        public Plan plan(JSONObject args) {
            Plan.Commit commit =
                    gone -> {
                        began.countDown();
                        try {
                            if (hold != null) hold.await();
                        } catch (InterruptedException stopped) {
                            throw new IllegalStateException(stopped);
                        }
                        return new JSONObject().put("big", "x".repeat(args.optInt("size")));
                    };
            return special
                    ? Plan.ask(AskFirst.ACCESS, "Open?", "All", "", commit)
                    : screen ? Plan.show(commit) : Plan.free(commit);
        }
    }

    private interface User {
        String decide(AskFirst.Ask ask, String call, BooleanSupplier gone);
    }

    private static Send send;
    private static Open open;
    private static List<AskFirst.Ask> asked;
    private static User user;
    private static int account;
    private static boolean active, present;
    private static long now;
    private static ActionBroker broker;

    private static void reset() {
        send = new Send();
        open = new Open();
        asked = new ArrayList<>();
        user = (ask, call, gone) -> null;
        account = 0;
        active = present = true;
        now = 0;
        Map<String, DeviceAction> actions =
                new TreeMap<>(Map.of("chat.send", send, "consent.open", open));
        broker =
                new ActionBroker(
                        actions,
                        Map.of("inbox", send.needs().get(0)),
                        (ask, call, gone) -> {
                            asked.add(ask);
                            return user.decide(ask, call, gone);
                        },
                        new ActionBroker.Owner() {
                            @Override
                            public int user() {
                                return account;
                            }

                            @Override
                            public boolean active() {
                                return active;
                            }

                            @Override
                            public boolean present() {
                                return active && present;
                            }
                        },
                        () -> now);
    }

    public static void main(String[] args) throws Exception {
        approves();
        shapes();
        policy();
        refusals();
        targetChanges();
        ownerChanges();
        outcomes();
        consent();
        shown();
        concurrent();
        discovery();
        System.out.println("Action broker checks passed");
    }

    private static void approves() throws Exception {
        reset();
        user =
                (ask, call, gone) -> {
                    same(CALL, call);
                    same(
                            "Send this?|To Anna\nhi|Chat · org.chat",
                            ask.title + "|" + ask.text + "|" + ask.app);
                    same(0, send.sent.size());
                    return null;
                };
        same("{\"state\":\"sent\"}", ok(request("hi")));
        same(List.of("Anna: hi"), send.sent);
        same(List.of(), send.dropped);
        // Each call needs its own approval, even for the same action.
        user = (ask, call, gone) -> "refused";
        error("refused", request("hi"));
        same(1, send.sent.size());
        same(2, asked.size());
        same(asked.get(0).seen, asked.get(1).seen);
    }

    private static void shapes() throws Exception {
        reset();
        for (String bad :
                new String[] {
                    "{}",
                    "{\"op\":\"list\",\"x\":1}",
                    "{\"op\":\"request\",\"action\":\"chat.send\",\"args\":{\"text\":\"a\"}}",
                    "{\"op\":\"request\",\"action\":\"chat.send\",\"args\":{\"text\":\"a\"},\"call\":\"me\"}",
                    "{\"op\":\"request\",\"action\":\"chat.send\",\"args\":{\"text\":\"a\"},\"call\":\"\",\"approved\":true}",
                    "{\"op\":\"request\",\"action\":\"chat.send\",\"args\":\"text\",\"call\":\"\"}",
                    "{\"op\":\"run\",\"action\":\"chat.send\",\"args\":{\"text\":\"a\"},\"call\":\"\"}",
                    "{\"op\":\"run\",\"action\":[\"consent.open\"],\"args\":{}}",
                    "{\"op\":\"approve\",\"action\":\"chat.send\",\"args\":{\"text\":\"a\"}}",
                }) error("invalid", new JSONObject(bad));
        error("unknown", run("chat.shell", "{}"));
        error("invalid", new JSONObject(request("hi").toString().replace("\"hi\"", "7")));
        same(0, asked.size());
        same(0, send.sent.size());
    }

    private static void policy() throws Exception {
        reset();
        error("approval_required", run("chat.send", "{\"text\":\"hi\"}"));
        same(0, send.plans);
        ok(run("consent.open", "{}"));
        same(0, asked.size());
        // A free action doesn't ask, even through the tool for approvals.
        ok(new JSONObject(request("x").toString().replace("chat.send", "consent.open")));
        same(0, asked.size());
        // It can ask for a special target, and then only that tool can do it.
        open.special = true;
        error("approval_required", run("consent.open", "{}"));
        user = (ask, call, gone) -> "refused";
        error(
                "refused",
                new JSONObject(request("x").toString().replace("chat.send", "consent.open")));
        // An action that isn't listed as free can't run without a question.
        send.silent = true;
        error("unavailable", request("hi"));
        same(1, asked.size());
        for (String name : List.of("chat.send", "packages.install", "", "consent.open "))
            same(false, ActionPolicy.free(name));
        try {
            Plan.ask("harmless", "a", "b", "", gone -> null);
            throw new AssertionError("unknown kind");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static void refusals() throws Exception {
        for (String no : List.of("refused", "unanswered", "locked")) {
            reset();
            user = (ask, call, gone) -> no;
            error(no, request("hi"));
            same(0, send.sent.size());
            same(List.of("hi"), send.dropped);
        }
        reset();
        user = (ask, call, gone) -> "";
        error("unavailable", request("hi"));
        // Nobody saw these, so what was prepared for them stays.
        send.dropped.clear();
        for (String unseen : List.of("busy", "hidden")) {
            user = (ask, call, gone) -> unseen;
            error(unseen, request("hi"));
        }
        same(List.of(), send.dropped);
        same(0, send.sent.size());

        reset();
        boolean[] hungUp = new boolean[1];
        user =
                (ask, call, gone) -> {
                    same(false, gone.getAsBoolean());
                    hungUp[0] = true;
                    return null;
                };
        same(
                "cancelled",
                new JSONObject(broker.answer(request("hi"), () -> hungUp[0])).getString("error"));
        same(0, send.sent.size());
        same(
                "cancelled",
                new JSONObject(broker.answer(run("consent.open", "{}"), () -> true))
                        .getString("error"));
    }

    private static void targetChanges() throws Exception {
        List<Runnable> changes =
                List.of(
                        () -> send.to = "Boris",
                        () -> send.version = "2",
                        () -> send.silent = true,
                        () -> account = 10);
        for (Runnable change : changes) {
            reset();
            user = (ask, call, gone) -> run(change);
            error("changed", request("hi"));
            same(0, send.sent.size());
            same(List.of("hi"), send.dropped);
        }
        reset();
        user = (ask, call, gone) -> run(() -> send.stop = "stale");
        error("stale", request("hi"));
        same(0, send.sent.size());
        // Later changes to the caller's own object don't count either.
        reset();
        JSONObject request = request("hi");
        user = (ask, call, gone) -> run(() -> put(request.optJSONObject("args"), "text", "bye"));
        ok(request);
        same(List.of("Anna: hi"), send.sent);
    }

    private static void ownerChanges() throws Exception {
        List<Runnable> changes =
                List.of(() -> active = false, () -> present = false, () -> send.access = false);
        for (Runnable change : changes) {
            reset();
            user = (ask, call, gone) -> run(change);
            same(false, answer(request("hi")).getBoolean("ok"));
            same(0, send.sent.size());
        }
        reset();
        active = false;
        error("locked", request("hi"));
        error("locked", run("consent.open", "{}"));
        same(0, asked.size());
        // With the screen off, a read still works, but nothing opens where nobody sees it.
        reset();
        present = false;
        ok(run("consent.open", "{}"));
        reset();
        present = false;
        open.screen = true;
        error("locked", run("consent.open", "{}"));
        same(1L, open.began.getCount());
        present = true;
        ok(run("consent.open", "{}"));
    }

    private static void outcomes() throws Exception {
        reset();
        send.fails = true;
        String reply = broker.answer(request("secret"), () -> false);
        same("{\"ok\":false,\"error\":\"unverified\"}", order(reply));
        same(1, send.sent.size());
        same(List.of(), send.dropped); // It may have happened.
        reset();
        ok(run("consent.open", "{\"size\":60000}"));
        error("too_large", run("consent.open", "{\"size\":70000}"));
        try {
            new Refusal("Anna said no");
            throw new AssertionError("free text in a code");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static void consent() throws Exception {
        reset();
        send.access = false;
        JSONObject reply = answer(request("hi"));
        same("needs_consent", reply.getString("error"));
        same("Turn on Inbox.", reply.getJSONArray("consents").getJSONObject(0).getString("how"));
        same(0, send.plans);
        same(0, asked.size());
    }

    private static void shown() throws Exception {
        same(
                "a<U+202E>b<U+0000>\n\u200d<U+2066><U+E0041><U+D800>",
                ActionBroker.visible("a\u202eb\0\n\u200d\u2066\udb40\udc41\ud800", true));
        same("a<U+000A>b", ActionBroker.visible("a\nb", false));
        same("Привіт 👨‍👩‍👧 é", ActionBroker.visible("Привіт 👨‍👩‍👧 é", false));
        // Typing the mark isn't the same as sending the character.
        reset();
        ok(request("\u202e"));
        ok(request("<U+202E>"));
        same(asked.get(0).text, asked.get(1).text);
        same(false, asked.get(0).seen.equals(asked.get(1).seen));
        // All of it or nothing.
        error("too_long", request("x".repeat(4000)));
        error("too_long", request("\u202e".repeat(600)));
        same(2, asked.size());
        for (AskFirst.Ask ask : asked) same(false, ask.cut);
        same(
                "{\"a\":[1,{\"b\":\"x\",\"c\":null}],\"z\":1.5}",
                ActionBroker.canonical(
                        new JSONObject("{\"z\":1.5,\"a\":[1,{\"c\":null,\"b\":\"x\"}]}")));
        // Arguments the action ignores are still part of what was approved.
        reset();
        ok(request("hi"));
        JSONObject more = request("hi");
        more.getJSONObject("args").put("extra", 1);
        ok(more);
        same(false, asked.get(0).seen.equals(asked.get(1).seen));
    }

    private static void concurrent() throws Exception {
        // A question holds up neither reads nor, once it's answered late, acts on old approval.
        reset();
        CountDownLatch deciding = new CountDownLatch(1), decided = new CountDownLatch(1);
        user =
                (ask, call, gone) -> {
                    deciding.countDown();
                    return await(decided);
                };
        CompletableFuture<JSONObject> waiting =
                CompletableFuture.supplyAsync(() -> answer(request("hi")));
        same(true, deciding.await(5, TimeUnit.SECONDS));
        ok(run("consent.open", "{}"));
        decided.countDown();
        same(true, waiting.get(5, TimeUnit.SECONDS).getBoolean("ok"));

        // An approval that had to wait for another action is too old.
        reset();
        open.special = true;
        open.hold = new CountDownLatch(1);
        JSONObject slow =
                new JSONObject(request("x").toString().replace("chat.send", "consent.open"));
        CompletableFuture<JSONObject> first = CompletableFuture.supplyAsync(() -> answer(slow));
        same(true, open.began.await(5, TimeUnit.SECONDS));
        CountDownLatch agreed = new CountDownLatch(1);
        user =
                (ask, call, gone) -> {
                    agreed.countDown();
                    return null;
                };
        CompletableFuture<JSONObject> second =
                CompletableFuture.supplyAsync(() -> answer(request("hi")));
        same(true, agreed.await(5, TimeUnit.SECONDS));
        Thread.sleep(200); // Until it waits for the first one.
        same(0, send.sent.size());
        now = 60_000;
        open.hold.countDown();
        same(true, first.get(5, TimeUnit.SECONDS).getBoolean("ok"));
        same("unanswered", second.get(5, TimeUnit.SECONDS).getString("error"));
        same(0, send.sent.size());
    }

    private static void discovery() throws Exception {
        reset();
        send.access = false;
        JSONObject list = answer(new JSONObject().put("op", "list")).getJSONObject("result");
        JSONObject chat = list.getJSONArray("actions").getJSONObject(0);
        same("chat.send", chat.getString("action"));
        same(true, chat.getBoolean("asks_user"));
        same("[\"inbox\"]", chat.getJSONArray("needs_consent").toString());
        same(false, list.getJSONArray("actions").getJSONObject(1).getBoolean("asks_user"));
        same(false, list.getJSONArray("consents").getJSONObject(0).getBoolean("granted"));
        same(0, asked.size());
    }

    // Helpers

    private static String run(Runnable change) {
        change.run();
        return null;
    }

    private static String await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS) ? null : "unanswered";
        } catch (InterruptedException stopped) {
            return "unanswered";
        }
    }

    private static void put(JSONObject object, String name, Object value) {
        try {
            object.put(name, value);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static JSONObject request(String text) {
        JSONObject args = new JSONObject(), request = new JSONObject();
        put(args, "text", text);
        put(request, "op", "request");
        put(request, "action", "chat.send");
        put(request, "args", args);
        put(request, "call", CALL);
        return request;
    }

    private static JSONObject run(String action, String args) throws JSONException {
        return new JSONObject()
                .put("op", "run")
                .put("action", action)
                .put("args", new JSONObject(args));
    }

    private static JSONObject answer(JSONObject request) {
        try {
            return new JSONObject(broker.answer(request, () -> false));
        } catch (JSONException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private static String ok(JSONObject request) throws JSONException {
        JSONObject reply = answer(request);
        same(true, reply.getBoolean("ok"));
        return reply.getJSONObject("result").toString();
    }

    private static void error(String code, JSONObject request) throws JSONException {
        JSONObject reply = answer(request);
        same(false, reply.getBoolean("ok"));
        same(code, reply.getString("error"));
    }

    private static String order(String json) throws JSONException {
        JSONObject object = new JSONObject(json);
        return "{\"ok\":" + object.get("ok") + ",\"error\":\"" + object.get("error") + "\"}";
    }

    private static void same(Object expected, Object actual) {
        if (!expected.equals(actual))
            throw new AssertionError(
                    "expected "
                            + expected
                            + ", got "
                            + actual
                            + " "
                            + Arrays.toString(new Throwable().getStackTrace())
                                    .replaceAll(", java.*", ""));
    }
}
