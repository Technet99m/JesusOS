package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.List;
import org.jesusos.assistant.LiveReplyState.Command;
import org.jesusos.assistant.LiveReplyState.Offer;
import org.jesusos.assistant.LiveReplyState.Phase;

public final class LiveReplyStateTest {
    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static boolean snap(LiveReplyState s, long seq, String state, String text, String why) {
        return s.apply(seq, "phone", "t1", "r1", state, text, false, why, "", false);
    }

    private static LiveReplyState asked(String thread) {
        LiveReplyState s = new LiveReplyState(LiveReplyState.LOCAL, thread);
        s.sent(new Command("c1", "m1", "Question"));
        return s;
    }

    private static void promotion() {
        LiveReplyState s = asked("t1");
        check(s.apply(1, "phone", "t1", "r2", "queued", "", false, "", "", false, "m1"));
        for (String prompt : new String[] {"", "another"}) {
            check(!s.apply(2, "phone", "t1", "r1", "working", "bad", false, "", "", false, prompt));
        }
        check(!s.apply(2, "phone", "other", "r1", "complete", "bad", false, "", "", false, "m1"));
        check(!s.apply(2, "phone", "t1", "r1", "queued", "", false, "", "", false, "m1"));
        check(s.apply(2, "phone", "t1", "r1", "working", "", false, "", "", false, "m1"));
        check(!s.apply(3, "phone", "t1", "r2", "complete", "old", false, "", "", false, "m1"));
        check(s.apply(3, "phone", "t1", "r1", "complete", "after", false, "", "", false, "m1"));
        check(s.phase == Phase.DONE && s.turnId.equals("r1") && s.answer().equals("after"));
        s = asked("t1");
        check(snap(s, 1, "queued", "", ""));
        s.reconnect();
        check(s.apply(1, "phone", "t1", "r2", "complete", "fast", false, "", "", false, "m1"));
        check(s.phase == Phase.DONE && s.answer().equals("fast"));

        s = new LiveReplyState("studio", "");
        s.sent(new Command("c1", "m1", "Ж".repeat(9000)));
        check(s.apply(1, "", "", "", "failed", "", false, "other", "", true));
        check(s.editable() && !s.running() && s.question().length() == 9000);
    }

    private static LiveAsk ask(String id, String seen) {
        return new LiveAsk(
                id, seen, "command", "", "ls", List.of(), List.of(), true, true, false, false, false,
                "decline");
    }

    /** An answer that was lost with the connection may be given again, and only then. */
    private static void answers() {
        LiveReplyState s = asked("t1");
        LiveAsk ask = ask("a", "1");
        check(snap(s, 1, "waiting", "", ""));
        check(!s.detail(null, ask, true, "", ""));
        s.answer = "sending";
        // The service hasn't read it yet, or is still passing it on.
        check(snap(s, 2, "waiting", "", "") && !s.detail(null, ask, true, "", ""));
        check(snap(s, 3, "waiting", "", "") && !s.detail(null, ask, true, "a", "sending"));
        check(s.answer.equals("sending"));
        s.reconnect();
        // The new connection is there, but T3 isn't.
        check(snap(s, 1, "waiting", "", "offline") && !s.detail(null, ask, true, "", ""));
        check(s.answer.equals("sending") && s.reconnecting);
        check(snap(s, 2, "waiting", "", "") && s.detail(null, ask, true, "", ""));
        check(s.answer.isEmpty() && s.asks());
        // Once. A second answer waits for its own result.
        s.answer = "sending";
        check(snap(s, 3, "waiting", "", "") && !s.detail(null, ask, true, "", ""));
        check(s.answer.equals("sending"));
        check(snap(s, 4, "waiting", "", "") && s.detail(null, ask, true, "a", "failed"));
        check(snap(s, 5, "waiting", "", "") && !s.detail(null, ask, true, "a", "failed"));
        // The report that refuses it can also be the one that says the connection is gone.
        for (String refusal : new String[] {"failed", "stale"}) {
            long seq = refusal.equals("failed") ? 6 : 10;
            s.answer = "sending";
            check(snap(s, seq, "waiting", "", "offline"));
            check(!s.detail(null, ask, true, "a", refusal));
            check(snap(s, seq + 1, "waiting", "", "offline"));
            check(!s.detail(null, ask, true, "a", refusal));
            check(snap(s, seq + 2, "waiting", "", "") && s.detail(null, ask, true, "a", refusal));
            check(snap(s, seq + 3, "waiting", "", "") && !s.detail(null, ask, true, "a", refusal));
        }
        // By then the agent may ask for something else, which has its own pause.
        s.answer = "sending";
        check(snap(s, 14, "waiting", "", "offline") && !s.detail(null, ask, true, "a", "failed"));
        check(snap(s, 15, "waiting", "", "") && !s.detail(null, ask("b", "1"), true, "", ""));
        // It did get through, so nothing is open any more.
        s.answer = "sending";
        s.reconnect();
        check(snap(s, 1, "working", "", "") && !s.detail(null, null, false, "", ""));
        check(s.answer.isEmpty() && !s.asks());
    }

    private static LiveReplyState using(boolean local, String... calls) {
        LiveReplyState s = asked("t1");
        s.local = local;
        s.phoneCalls = List.of(calls);
        return s;
    }

    /** Stop on the Phone Use bar ends the chat whose call started the task, and no other. */
    private static void owner() {
        LiveReplyState one = using(true, "x", "y"), two = using(true, "z"), none = using(true);
        List<LiveReplyState> all = List.of(one, two, none, using(false, "y", "w"));
        check(LiveReplyState.owner(all, "y") == one && LiveReplyState.owner(all, "z") == two);
        for (String unknown : new String[] {"", "w", "other"})
            check(LiveReplyState.owner(all, unknown) == null);
        check(LiveReplyState.owner(List.of(one, using(true, "x")), "x") == null);
        check(LiveReplyState.owner(List.of(none), "x") == null);
        // Stop ends what it may still decide at once, long before anything confirms it. The call
        // stays its own, and the other chat goes on.
        check(LiveReplyState.asker(all, "y") == one && LiveReplyState.asker(all, "z") == two);
        check(LiveReplyState.asker(all, "other") == null);
        one.stop();
        check(one.live() && LiveReplyState.owner(all, "y") == one);
        check(LiveReplyState.asker(all, "y") == null && LiveReplyState.asker(all, "x") == null);
        check(LiveReplyState.asker(all, "z") == two);
        check(snap(one, 1, "waiting", "", "") && LiveReplyState.asker(all, "y") == null);
        one.stopLost();
        check(LiveReplyState.asker(all, "y") == null);
        check(snap(two, 1, "complete", "Done", "") && LiveReplyState.owner(all, "z") == null);
        // Another question in the same chat starts without one.
        one.sent(new Command("c2", "m2", "Next"));
        check(one.phoneCalls.isEmpty());
    }

    /** Phone Use may only start from the card of a chat that runs here and wasn't stopped. */
    private static void mayUsePhone() {
        LiveReplyState s = using(true);
        check(s.mayUsePhone());
        for (String state : new String[] {"queued", "working", "waiting"}) {
            s = using(true);
            check(snap(s, 1, state, "", "") && s.mayUsePhone());
        }
        s.reconnect();
        check(s.mayUsePhone());
        s.stop();
        check(s.live() && !s.mayUsePhone());
        // Nobody confirmed Stop, and the run still goes on.
        s.stopLost();
        check(s.checkStatus() && snap(s, 1, "working", "", ""));
        check(s.live() && !s.mayUsePhone());
        // An opened or restored chat may have ended long ago.
        s = new LiveReplyState(LiveReplyState.LOCAL, "t1");
        s.attached("");
        check(s.live() && !s.mayUsePhone());
        check(snap(s, 1, "working", "", "offline") && !s.mayUsePhone());
        check(snap(s, 2, "working", "", "") && s.mayUsePhone());
        for (String state : new String[] {"complete", "interrupted", "failed"}) {
            s = using(true);
            check(snap(s, 1, state, "", "other") && !s.mayUsePhone());
        }
        check(!using(false).mayUsePhone());
        check(!new LiveReplyState(LiveReplyState.LOCAL, "t1").mayUsePhone());
    }

    /** Replace turns the card away from its chat, which still has to take the text back. */
    private static void undo() {
        LiveUndo<String> undo = new LiveUndo<>();
        LiveReplyState done = asked("t1");
        check(snap(done, 1, "complete", "Done", ""));
        done.seen = true;
        check(undo.releases("a", done, false, false));
        check(undo.offer("a") == null && undo.held().equals("a"));
        check(!undo.releases("a", done, false, false) && undo.releases("b", done, false, false));
        // A second Replace ends the first Undo, and the same one doesn't end itself.
        check(undo.offer("a") == null && undo.offer("b").equals("a"));
        check(undo.releases("a", done, false, false) && undo.end().equals("b"));
        check(undo.held() == null && undo.end() == null);
        check(!undo.releases("b", done, true, false) && !undo.releases("b", done, false, true));
        check(!undo.releases("b", asked("t1"), false, false));
        done.seen = false;
        check(!undo.releases("b", done, false, false));
    }

    /** The keys stay free, and Undo stays in reach of whoever types on. */
    private static void place() {
        check(LivePlace.of(false, false) == LivePlace.BOTTOM);
        check(LivePlace.of(false, true) == LivePlace.BOTTOM);
        check(LivePlace.of(true, false) == LivePlace.AWAY);
        check(LivePlace.of(true, true) == LivePlace.TOP);
    }

    /** Replace with the keyboard open, until Undo is used, runs out or the keyboard closes. */
    private static void undoPlace() {
        LiveUndo<String> undo = new LiveUndo<>();
        check(!undo.tap() && LivePlace.of(true, undo.held() != null) == LivePlace.AWAY);
        undo.offer("a");
        LivePlace top = LivePlace.of(true, undo.held() != null);
        check(top == LivePlace.TOP);
        // The keyboard closes and opens again.
        check(top.uncovers(LivePlace.of(false, undo.held() != null)));
        check(LivePlace.of(true, undo.held() != null) == LivePlace.TOP);
        // The time is over. A tap that comes after it does nothing.
        check("a".equals(undo.end()) && !undo.tap() && !undo.tapped());
        check(top.uncovers(LivePlace.of(true, undo.held() != null)));
        // A tap keeps the line where it is, so that it also takes the second tap.
        undo.offer("b");
        check(undo.tap() && !undo.tap() && undo.tapped() && "b".equals(undo.held()));
        check(LivePlace.of(true, undo.held() != null) == LivePlace.TOP);
        check("b".equals(undo.end()) && !undo.tapped());
        // A tap on one Undo never counts for the next.
        undo.offer("c");
        check(undo.tap() && "c".equals(undo.offer("d")) && !undo.tapped() && undo.tap());
    }

    /** What may happen between the tap on Undo and the edit. */
    private static void pendingUndo() {
        LiveUndo<String> undo = new LiveUndo<>();
        check(!undo.starts(true));
        undo.offer("a");
        // Hiding the line before the tap, as for a rotation, doesn't spoil the next tap.
        undo.interrupt();
        check(!undo.starts(true) && undo.tap() && undo.starts(true));
        check(!undo.starts(false));
        // The keyboard may close meanwhile. The line stays, without a guard in Phone Use's way.
        LivePlace held = LivePlace.TOP.next(false, true, undo.tapped());
        check(held == LivePlace.TOP && !LivePlace.TOP.uncovers(held));
        // Another window came and went. The line is back, but the tap no longer counts.
        undo.interrupt();
        check(undo.tapped() && !undo.starts(true));
        undo.end();
        check(LivePlace.TOP.next(false, false, undo.tapped()) == LivePlace.BOTTOM);
        check(LivePlace.TOP.next(true, false, undo.tapped()) == LivePlace.AWAY);
        undo.offer("b");
        check(undo.tap() && undo.starts(true));
    }

    /** A tap on Undo that comes too late must not reach the app, also if the line is gone. */
    private static void expire() {
        check(expired(List.of("a"), true).equals("hidden, guard"));
        // The line stays for the other chat, and guards the place it leaves only once.
        check(expired(List.of("a", "b"), true).equals("guard, AWAY"));
        check(expired(List.of("a", "b"), false).equals("BOTTOM"));
    }

    /** What the line does when the time for Undo of chat "a", which was read, is over. */
    private static String expired(List<String> open, boolean keyboard) {
        List<String> chats = new ArrayList<>(open), did = new ArrayList<>();
        LiveUndo<String> undo = new LiveUndo<>();
        LiveReplyState done = asked("t1");
        check(snap(done, 1, "complete", "Done", ""));
        done.seen = true;
        undo.offer("a");
        LivePlace was = LivePlace.of(keyboard, true);
        LivePlace.expire(
                () -> {
                    String old = undo.end();
                    if (undo.releases(old, done, false, false)) chats.remove(old);
                    if (chats.isEmpty()) {
                        did.add("hidden");
                        return;
                    }
                    LivePlace next = LivePlace.of(keyboard, undo.held() != null);
                    if (was.uncovers(next)) did.add("guard");
                    did.add(next.toString());
                },
                () -> !chats.isEmpty(),
                () -> did.add("guard"));
        return String.join(", ", did);
    }

    /** One touch on the line is either the line's or the Undo button's. */
    private static void touch() {
        LiveTouch t = new LiveTouch(8);
        t.down(50, 20, false);
        check(t.tap() && t.swipe() && !t.takes(50, 0));
        t.down(50, 20, true);
        check(!t.takes(53, 15) && !t.tap() && !t.swipe());
        check(!t.takes(80, 5) && !t.takes(50, 60) && !t.swipe());
        // A swipe up that began on the button leaves it, and stays the line's.
        check(t.takes(50, 5) && t.takes(50, 20) && t.swipe() && !t.tap());
        t.down(50, 20, true);
        check(!t.swipe());
    }

    /** Steps, and a request that the card may answer. */
    private static void detail() {
        LiveReplyState s = asked("t1");
        check(snap(s, 1, "working", "", ""));
        s.detail(List.of(new LiveReplyState.Step("Read", "done")), null, false, "", "");
        check(s.steps().size() == 1 && s.steps().get(0).done() && !s.asks());
        check(snap(s, 2, "waiting", "", ""));
        check(s.offer() == Offer.OPEN_CHAT);
        LiveAsk first = ask("a", "1");
        s.detail(null, first, true, "", "");
        // No steps in a snapshot means no change, and the card now answers by itself.
        check(s.steps().size() == 1 && s.asks() && s.offer() == Offer.NONE);
        s.detail(null, first, true, "a", "stale");
        check(s.answer.equals("stale"));
        // A late word about the last request says nothing about the next one.
        s.detail(null, ask("b", "1"), true, "a", "stale");
        check(s.answer.isEmpty());
        s.detail(null, ask("b", "1"), false, "", "");
        check(!s.asks() && s.offer() == Offer.OPEN_CHAT);
        check(snap(s, 3, "working", "", ""));
        check(s.ask == null && !s.asks());
    }

    private static void recall() {
        LiveReplyState s = new LiveReplyState("phone", "t1");
        s.attached("r1");
        LiveReplyState.Turn old = new LiveReplyState.Turn("Before");
        old.answer = "Then";
        s.recall(List.of(old), "Now");
        check(s.turns.size() == 2 && s.turns.get(0).answer.equals("Then"));
        check(s.question().equals("Now"));
        // Once only, and never over a question that was asked here.
        s.recall(List.of(old), "Again");
        check(s.turns.size() == 2 && s.question().equals("Now"));
        s = asked("t1");
        s.recall(List.of(old), "Other");
        check(s.turns.size() == 1 && s.question().equals("Question"));
    }

    public static void main(String[] args) {
        promotion();
        detail();
        recall();
        mayUsePhone();
        // A new conversation takes its IDs from the first snapshot and then keeps them.
        LiveReplyState s = asked("");
        check(s.phase == Phase.SENDING && s.live() && !s.canReply() && s.messageId.equals("m1"));
        check(snap(s, 1, "queued", "", ""));
        check(s.threadId.equals("t1") && s.environmentId.equals("phone"));
        check(s.sameConversation("phone", "t1", true));
        check(s.sameConversation(LiveReplyState.LOCAL, "t1", true));
        check(!s.sameConversation("phone", "t2", true));
        check(!s.sameConversation("phone", "t1", false));
        LiveReplyState remote = new LiveReplyState("studio", "t1");
        check(remote.sameConversation("studio", "t1", false));
        check(!remote.sameConversation("other", "t1", false));
        check(snap(s, 2, "working", "Hel", ""));
        check(!snap(s, 2, "working", "old", "") && !snap(s, 1, "working", "old", ""));
        check(!s.apply(9, "other", "t1", "r1", "working", "x", false, "", "", false));
        check(!s.apply(9, "phone", "t2", "r1", "working", "x", false, "", "", false));
        check(!s.apply(9, "phone", "t1", "r2", "working", "x", false, "", "", false));
        check(!s.apply(9, "phone", "t1", "r1", "new", "x", false, "", "", false));
        // Reconnecting keeps the text.
        check(snap(s, 3, "working", "", "offline") && s.reconnecting && s.answer().equals("Hel"));
        check(snap(s, 4, "working", "Hello", "") && !s.reconnecting);
        s.reconnect();
        check(s.reconnecting && s.running() && s.answer().equals("Hello"));
        check(snap(s, 1, "complete", "Hello there", "") && s.phase == Phase.DONE);
        check(!s.seen && !s.live() && s.canReply() && s.offer() == Offer.NONE);
        check(!snap(s, 2, "working", "late", "") && s.answer().equals("Hello there"));

        // A follow-up stays in the conversation and forgets the previous run.
        s.sent(new Command("c2", "m2", "Shorter"));
        check(s.threadId.equals("t1") && s.turnId.isEmpty() && s.answer().isEmpty());
        check(s.apply(1, "phone", "t1", "r2", "working", "Hi", false, "", "", false));

        // Stop counts once the agent's machine confirms it. The ending may still bring text.
        s.stop();
        check(s.stopping() && s.live() && !s.canReply() && s.offer() == Offer.NONE);
        check(s.apply(2, "phone", "t1", "r2", "interrupted", "Hi a", false, "stopped", "", false));
        check(s.phase == Phase.STOPPED && !s.stopping() && !s.live() && s.answer().equals("Hi a"));
        check(!s.apply(3, "phone", "t1", "r2", "complete", "Hi all", false, "", "", false));

        // Without an answer to Stop, the card doesn't claim one. A late answer still counts.
        s = asked("t1");
        snap(s, 1, "working", "Half", "");
        s.stop();
        s.reconnect();
        check(s.stopping() && s.live());
        s.stopLost();
        check(s.stopUnclear() && !s.live() && s.offer() == Offer.CHECK_STATUS && !s.canReply());
        check(!s.reconnecting && !snap(s, 1, "failed", "", "stop_refused"));
        check(s.stopUnclear() && s.named() && !s.settled());
        check(!snap(s, 2, "working", "Half a", ""));
        check(snap(s, 3, "interrupted", "", "stopped") && s.phase == Phase.STOPPED);
        s.stop();
        check(s.phase == Phase.STOPPED && !s.stopping());

        // Reconnect to the same turn after pairing. Only a fresh Stop tap may interrupt it.
        s = asked("t1");
        snap(s, 1, "working", "Half", "");
        s.stop();
        s.stopLost();
        check(s.checkStatus() && !s.checkStatus() && !s.stopping() && !s.canReply());
        check(s.turnId.equals("r1") && s.messageId.equals("m1") && s.turns.size() == 1);
        check(snap(s, 1, "failed", "", "offline") && s.stopUnclear());
        check(!s.canReply() && s.checkStatus());
        check(!s.apply(1, "phone", "t1", "r2", "working", "", false, "", "", false));
        check(snap(s, 1, "working", "More", "") && s.live() && !s.stopping());
        s.stop();
        check(snap(s, 2, "interrupted", "", "stopped") && s.canReply());

        s = asked("");
        check(!s.named());
        check(s.apply(1, "phone", "proposed", "", "failed", "", false, "other", "", true));
        check(!s.named() && s.threadId.isEmpty() && s.editable());

        // A timed-out Stop doesn't throw away later proof of acceptance or of refusal.
        s = asked("");
        s.stop();
        s.stopLost();
        check(!s.named() && s.offer() == Offer.NONE);
        check(snap(s, 1, "queued", "", "") && s.named() && s.stopUnclear());
        check(s.offer() == Offer.CHECK_STATUS && !s.canReply() && s.checkStatus());
        check(snap(s, 1, "failed", "", "") && !s.stopUnclear() && s.canReply());
        for (boolean delayed : new boolean[] {false, true}) {
            s = asked("");
            s.stop();
            if (delayed) s.stopLost();
            check(s.apply(1, "phone", "", "", "failed", "", false, "other", "", true));
            check(s.editable() && s.canReply() && !s.stopUnclear() && !s.named());
        }

        // A restart observes the original turn without sending Stop again.
        s = new LiveReplyState("phone", "t1");
        s.attached("r1");
        s.restoreStop();
        check(!s.stopping() && s.stopRequested());
        check(snap(s, 1, "failed", "", "offline") && s.stopUnclear());
        check(snap(s, 2, "failed", "", "") && !s.stopUnclear() && s.canReply());

        // Stop before anything was sent needs no answer.
        s = asked("");
        s.stop();
        s.unsent();
        check(s.phase == Phase.STOPPED && !s.live());

        // A question that never left can be changed, and so can one refused without any ID.
        s = asked("");
        s.refuse();
        check(s.editable() && s.canReply() && !s.live());
        s = new LiveReplyState("studio", "t1");
        s.sent(new Command("c1", "m1", "Question"));
        check(!s.local && !s.apply(1, "", "", "", "working", "x", false, "", "", false));
        check(!s.apply(1, "local", "t1", "", "working", "x", false, "", "", false));
        check(s.apply(1, "", "", "", "failed", "", false, "other", "", true) && s.editable());
        check(s.environmentId.equals("studio") && s.threadId.equals("t1"));

        // Only the original submission can establish non-delivery. A retry that fails
        // before reaching the service must keep the original command and question.
        s = asked("");
        check(snap(s, 1, "failed", "", "offline"));
        check(s.offer() == Offer.SEND_AGAIN && !s.editable());
        check(s.retry().commandId.equals("c1") && s.phase == Phase.SENDING && s.turns.size() == 1);
        check(s.apply(1, "local", "", "", "failed", "", false, "other", "", true));
        check(!s.editable() && s.offer() == Offer.SEND_AGAIN);
        check(s.retry().messageId.equals("m1") && s.turns.size() == 1);
        check(snap(s, 1, "complete", "Reply", ""));
        s.sent(new Command("c3", "m3", "Follow-up"));
        check(s.apply(1, "phone", "t1", "", "failed", "", false, "other", "", true));
        check(s.editable() && s.offer() == Offer.NEW_CHAT);
        s = asked("");
        check(s.apply(1, "local", "", "", "failed", "", false, "other", "", true));
        check(s.editable() && s.canReply() && s.offer() == Offer.NEW_CHAT);
        s.sent(new Command("c2", "m2", "Better question"));
        check(s.turns.size() == 1 && s.question().equals("Better question") && !s.editable());

        // Nothing to send again once an answer began, at the limit, or without a question.
        snap(s, 1, "working", "Half", "");
        snap(s, 2, "failed", "", "other");
        check(s.offer() == Offer.CHECK_STATUS && s.answer().equals("Half") && !s.canReply());
        check(s.checkStatus() && s.question().equals("Better question"));
        check(snap(s, 1, "complete", "Full answer", "") && s.canReply());
        s = asked("t1");
        check(snap(s, 1, "failed", "", "offline"));
        check(!s.canReply() && s.offer() == Offer.SEND_AGAIN);
        s = asked("t1");
        snap(s, 1, "failed", "", "limit");
        // The watcher has a time limit. The provider may still be answering.
        check(!s.canReply() && !s.settled() && s.offer() == Offer.CHECK_STATUS);
        check(s.checkStatus() && !s.settled());
        check(snap(s, 1, "complete", "Done", "") && s.settled() && s.canReply());

        // Losing permission on a retry cannot settle the original message.
        s = asked("t1");
        check(snap(s, 1, "failed", "", "offline"));
        check(s.retry() != null);
        check(s.apply(1, "phone", "t1", "", "failed", "", false, "signed_out", "", true));
        check(s.offer() == Offer.SIGN_IN && !s.canReply() && !s.settled());
        s = asked("t1");
        check(s.apply(1, "phone", "t1", "", "failed", "", false, "signed_out", "", true));
        check(s.offer() == Offer.SIGN_IN && s.editable() && s.settled());

        // Approvals and questions are answered in the chat. A message sent from the card would only
        // wait behind them, so the card takes none until the run goes on and ends.
        s = asked("t1");
        check(s.apply(1, "phone", "t1", "r1", "waiting", "", false, "", "approval", false));
        check(s.offer() == Offer.OPEN_CHAT && s.live() && !s.running() && !s.seen);
        check(!s.canReply() && !s.editable());
        s.reconnect();
        check(s.offer() == Offer.OPEN_CHAT && !s.canReply());
        check(snap(s, 2, "working", "", "") && s.offer() == Offer.NONE && !s.canReply());
        check(snap(s, 3, "complete", "Done", "") && s.canReply());
        s = asked("t1");
        check(s.apply(1, "phone", "t1", "r1", "waiting", "", false, "", "user_step", false));
        check(s.offer() == Offer.OPEN_CHAT && !s.canReply());
        s.stop();
        check(s.stopping() && s.offer() == Offer.NONE);
        check(snap(s, 2, "interrupted", "", "stopped") && s.offer() == Offer.NONE);
        check(s.canReply());

        // After restart the message ID is still useful even if the run ID was lost.
        // A new question could duplicate the original. Only read its status.
        s = new LiveReplyState("studio", "t1");
        s.attached("");
        s.messageId = "m1";
        for (String why : new String[] {"other", "offline"}) {
            check(s.apply(1, "studio", "t1", "", "failed", "", false, why, "", false));
            check(s.observationLost() && s.offer() == Offer.CHECK_STATUS && !s.canReply());
            check(s.retry() == null && s.checkStatus() && !s.stopping());
            check(s.messageId.equals("m1") && s.turnId.isEmpty());
        }
        check(s.apply(1, "studio", "t1", "r1", "complete", "Answer", false, "", "", false));
        check(!s.observationLost() && s.canReply() && s.answer().equals("Answer"));

        // A real failed run is a final result even when it wrote no text.
        s = asked("t1");
        check(snap(s, 1, "failed", "", ""));
        check(!s.observationLost() && s.offer() == Offer.NONE && s.canReply());

        // Watching a run that began elsewhere.
        s = new LiveReplyState("phone", "t1");
        s.attached("r1");
        check(s.running() && s.question().isEmpty() && s.offer() == Offer.NONE);
        check(!s.apply(1, "phone", "t1", "r2", "working", "x", false, "", "", false));
        check(snap(s, 1, "complete", "Done", ""));
        for (int i = 0; i < 40; i++) s.sent(new Command("c", "m", "q" + i));
        check(s.turns.size() == 20 && s.question().equals("q39"));
        answers();
        owner();
        undo();
        touch();
        place();
        undoPlace();
        pendingUndo();
        expire();
        System.out.println("Live reply state checks passed");
    }
}
