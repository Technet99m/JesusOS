package org.jesusos.phoneuse;

import java.util.ArrayList;
import java.util.List;
import org.jesusos.phoneuse.Session.Observation;
import org.jesusos.phoneuse.Session.Phase;
import org.jesusos.phoneuse.Session.Reason;

public final class SessionTest implements Session.Target {
    private static final String TEXT = "Add larger buttons";

    private final List<String> calls = new ArrayList<>();
    private final Session session = new Session(TEXT, "request", this, 0);
    private long revision;
    private boolean locked;

    @Override
    public boolean isLocked() {
        return locked;
    }

    @Override
    public void observe() {
        calls.add("observe");
    }

    @Override
    public void fill(long revision, String text) {
        calls.add("fill " + revision + " " + text);
    }

    @Override
    public void askUser(long revision, String request) {
        calls.add("ask " + revision + " " + request);
    }

    @Override
    public void submit(long revision, String text) {
        calls.add("submit " + revision + " " + text);
    }

    @Override
    public void close() {
        calls.add("close");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private void see(int window, String draft, String status, int count) {
        session.observed(new Observation(++revision, window, draft, status, count), 1);
    }

    /** Runs the normal path until the session reaches a phase that waits for outside input. */
    private static SessionTest at(Phase phase) {
        SessionTest test = new SessionTest();
        Session session = test.session;
        session.start(1);
        if (phase == Phase.LOOKING) return test;
        test.see(1, "", "", 4);
        if (phase == Phase.FILLING) return test;
        session.acted(1);
        if (phase == Phase.CHECKING) return test;
        test.see(1, TEXT, "", 4);
        if (phase == Phase.ASKING) return test;
        check(session.show("request", 1));
        if (phase == Phase.CONFIRMING) return test;
        check(session.approve("request", 1));
        if (phase == Phase.RETURNING) return test;
        test.see(1, TEXT, "", 4);
        if (phase == Phase.SUBMITTING) return test;
        check(session.beginSubmit(1));
        session.acted(1);
        return test;
    }

    private void expectStopped(Reason reason) {
        check(session.phase() == Phase.STOPPED && session.reason() == reason);
        check(calls.get(calls.size() - 1).equals("close"));
        // Late messages after the end cannot produce another call.
        int count = calls.size();
        session.start(2);
        session.acted(2);
        see(1, TEXT, "", 4);
        check(!session.show("request", 2));
        check(!session.approve("request", 2));
        session.stop(Reason.USER);
        check(calls.size() == count && session.reason() == reason);
    }

    private static void completes() {
        SessionTest test = at(Phase.VERIFYING);
        test.see(1, "", "Simulated submission 5", 5);
        check(test.session.phase() == Phase.DONE);
        check(
                test.calls.equals(
                        List.of(
                                "observe",
                                "fill 1 " + TEXT,
                                "observe",
                                "ask 2 request",
                                "observe",
                                "submit 3 " + TEXT,
                                "observe",
                                "close")));
        check(test.session.result().startsWith("Done."));
    }

    private static void stopsEverywhere() {
        Session inFlight = at(Phase.SUBMITTING).session;
        check(inFlight.beginSubmit(1));
        check(!inFlight.beginSubmit(1));
        inFlight.stop(Reason.USER);
        check(inFlight.result().contains("may have gone through"));
        Session queued = at(Phase.SUBMITTING).session;
        queued.stop(Reason.USER);
        check(!queued.beginSubmit(1));
        check(queued.result().contains("Nothing was submitted"));
        SessionTest premature = at(Phase.SUBMITTING);
        premature.session.acted(1);
        premature.expectStopped(Reason.CHANGED);
        for (Phase phase : Phase.values()) {
            if (phase == Phase.DONE || phase == Phase.STOPPED) continue;
            SessionTest test = at(phase);
            check(test.session.phase() == phase);
            test.session.stop(Reason.USER);
            test.expectStopped(Reason.USER);
            boolean uncertain = phase == Phase.VERIFYING;
            check(test.session.result().contains("may have gone through") == uncertain);
            check(test.session.result().contains("Nothing was submitted") != uncertain);
        }
    }

    /** Nothing is issued once the phone is locked, whichever call notices it first. */
    private static void stopsWhenLocked() {
        for (Phase phase : Phase.values()) {
            if (phase == Phase.DONE || phase == Phase.STOPPED) continue;
            List<java.util.function.Consumer<SessionTest>> steps =
                    List.of(
                            test -> test.session.start(1),
                            test -> test.see(1, TEXT, "", 4),
                            test -> test.session.acted(1),
                            test -> check(!test.session.show("request", 1)),
                            test -> check(!test.session.approve("request", 1)),
                            test -> check(!test.session.live(1)));
            for (java.util.function.Consumer<SessionTest> step : steps) {
                SessionTest test = at(phase);
                int count = test.calls.size();
                test.locked = true;
                step.accept(test);
                check(test.calls.size() == count + 1); // Only the close.
                test.locked = false; // Unlocking does not revive the session.
                test.expectStopped(Reason.LOCKED);
            }
        }
    }

    /** A confirmation that opens late, twice or for another session cannot be answered. */
    private static void showsOnce() {
        SessionTest test = at(Phase.ASKING);
        check(!test.session.approve("request", 1));
        check(!test.session.show("other", 1) && !test.session.show(null, 1));
        check(test.session.show("request", 1) && !test.session.show("request", 1));
        check(test.session.phase() == Phase.CONFIRMING);

        for (Phase phase : new Phase[] {Phase.LOOKING, Phase.ASKING, Phase.RETURNING}) {
            test = at(phase);
            check(test.session.live(Session.HANDOFF_MS));
            check(!test.session.live(Session.HANDOFF_MS + 1));
            test.expectStopped(Reason.EXPIRED);
        }
    }

    private static void rejectsSurprises() {
        SessionTest test = at(Phase.LOOKING);
        test.see(1, "my draft", "", 0);
        test.expectStopped(Reason.DRAFT);

        for (Phase phase : new Phase[] {Phase.CHECKING, Phase.RETURNING}) {
            (test = at(phase)).see(2, TEXT, "", 4);
            test.expectStopped(Reason.CHANGED);
            (test = at(phase)).see(1, TEXT + "!", "", 4);
            test.expectStopped(Reason.CHANGED);
            (test = at(phase)).see(1, TEXT, "failed", 4);
            test.expectStopped(Reason.CHANGED);
            (test = at(phase)).see(1, TEXT, "", 5);
            test.expectStopped(Reason.CHANGED);
            // A replayed revision is stale even when its contents match.
            (test = at(phase)).revision = 0;
            test.see(1, TEXT, "", 4);
            test.expectStopped(Reason.CHANGED);
        }

        (test = at(Phase.VERIFYING)).see(1, "", "", 4);
        test.expectStopped(Reason.CHANGED);
        (test = at(Phase.VERIFYING)).see(1, "", "", 6);
        test.expectStopped(Reason.CHANGED);
        (test = at(Phase.VERIFYING)).see(1, TEXT, "", 5);
        test.expectStopped(Reason.CHANGED);

        // Messages that do not belong to the current step.
        (test = at(Phase.CONFIRMING)).see(1, TEXT, "", 4);
        test.expectStopped(Reason.CHANGED);
        (test = at(Phase.CONFIRMING)).session.acted(1);
        test.expectStopped(Reason.CHANGED);
        (test = at(Phase.LOOKING)).session.acted(1);
        test.expectStopped(Reason.CHANGED);
    }

    private static void needsExactApproval() {
        for (Phase phase : Phase.values()) {
            if (phase == Phase.CONFIRMING || phase == Phase.DONE || phase == Phase.STOPPED) {
                continue;
            }
            SessionTest early = at(phase);
            int count = early.calls.size();
            check(!early.session.approve("request", 1));
            check(early.session.phase() == phase && early.calls.size() == count);
        }
        SessionTest test = at(Phase.CONFIRMING);
        check(!test.session.approve("other", 1) && !test.session.approve(null, 1));
        check(test.session.phase() == Phase.CONFIRMING);
        check(test.session.approve("request", 1) && !test.session.approve("request", 1));
        check(test.calls.stream().noneMatch(call -> call.startsWith("submit")));
    }

    private static void expires() {
        SessionTest test = new SessionTest();
        check(!test.session.live(Session.STEP_MS));
        test.expectStopped(Reason.EXPIRED);

        test = at(Phase.CONFIRMING);
        check(test.session.live(Session.CONFIRM_MS));
        check(!test.session.approve("request", Session.CONFIRM_MS + 1));
        test.expectStopped(Reason.EXPIRED);

        // Staying within each step does not extend the whole session.
        test = new SessionTest();
        long now = Session.STEP_MS - 1;
        test.session.start(now);
        test.session.observed(new Observation(1, 1, "", "", 0), now);
        now += Session.STEP_MS - 1;
        test.session.acted(now);
        now += Session.STEP_MS - 1;
        test.session.observed(new Observation(2, 1, TEXT, "", 0), now);
        check(test.session.show("request", now));
        now += Session.CONFIRM_MS - 1;
        check(test.session.approve("request", now));
        now += Session.HANDOFF_MS - 1;
        test.session.observed(new Observation(3, 1, TEXT, "", 0), now);
        check(test.session.phase() == Phase.SUBMITTING && test.session.live(now));
        test.session.acted(Session.LIMIT_MS);
        test.expectStopped(Reason.EXPIRED);
    }

    private static void validatesText() {
        check(Session.isValidText("Größere Tasten 👍"));
        check(Session.isValidText("a".repeat(240)) && !Session.isValidText("a".repeat(241)));
        for (String bad :
                new String[] {
                    null, "", "  ", "a\nb", "a\u0000b", "a\u202eb", "a\u200bb", "a\u2028b", "\ud800"
                }) {
            check(!Session.isValidText(bad));
        }
        check(Reason.parse("USER") == Reason.USER && Reason.parse(null) == Reason.LOST);
    }

    public static void main(String[] args) {
        completes();
        stopsEverywhere();
        stopsWhenLocked();
        showsOnce();
        rejectsSurprises();
        needsExactApproval();
        expires();
        validatesText();
        System.out.println("Session tests passed");
    }
}
