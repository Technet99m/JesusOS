package org.jesusos.assistant;

import org.jesusos.assistant.LiveReplySteps.Place;

public final class LiveReplyStepsTest {
    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static void at(LiveReplySteps s, Place place, boolean writing, boolean full) {
        check(s.place() == place && s.writing() == writing && s.full() == full);
    }

    /** A swipe away, then the shortcut. Back used to close the answer here. */
    private static void backKeepsTheAnswer() {
        LiveReplySteps s = new LiveReplySteps();
        s.raise();
        s.down(true);
        at(s, Place.TAB, false, false);
        s.fold();
        s.ask();
        at(s, Place.CARD, true, false);
        check(s.back(true));
        at(s, Place.CARD, false, false);
        check(s.back(true));
        at(s, Place.TAB, false, false);
        // Now it belongs to the app.
        check(!s.back(true));
        at(s, Place.TAB, false, false);
    }

    /** A card that nobody asked for must not take Back or the keyboard from the app. */
    private static void leavesTheAppAlone() {
        LiveReplySteps s = new LiveReplySteps();
        s.raise();
        check(!s.held() && !s.back(true));
        s.ask();
        check(s.held());
        s.sent();
        check(!s.held() && !s.back(true));
        s.restore();
        check(s.held());
        s.leave();
        check(!s.held() && !s.back(true));
        at(s, Place.CARD, false, false);
        s.up(true);
        check(s.held());
        s.minimize(true);
        check(!s.held());
    }

    private static void fullWhileWriting() {
        LiveReplySteps s = new LiveReplySteps();
        s.ask();
        check(s.up(true));
        at(s, Place.CARD, true, true);
        check(!s.up(true));
        check(s.back(true));
        at(s, Place.CARD, false, true);
        s.write();
        at(s, Place.CARD, true, true);
        s.sent();
        at(s, Place.CARD, false, true);
        check(s.back(true));
        at(s, Place.CARD, false, false);
    }

    private static void oneStepDownAtATime() {
        LiveReplySteps s = new LiveReplySteps();
        s.ask();
        s.up(true);
        s.down(true);
        at(s, Place.CARD, true, false);
        s.down(true);
        at(s, Place.TAB, false, false);
        s.restore();
        at(s, Place.CARD, false, false);
    }

    private static void returnsAsItWasLeft() {
        LiveReplySteps s = new LiveReplySteps();
        s.raise();
        s.up(true);
        s.minimize(true);
        // Nothing counts as shown while only the tab is.
        at(s, Place.TAB, false, false);
        check(!s.up(true) && !s.back(true));
        s.restore();
        at(s, Place.CARD, false, true);
        s.raise();
        at(s, Place.CARD, false, false);
    }

    private static void emptyPrompt() {
        LiveReplySteps s = new LiveReplySteps();
        s.ask();
        check(!s.up(false));
        check(s.back(false));
        at(s, Place.CHIP, false, false);
        s.ask();
        s.down(false);
        at(s, Place.CHIP, false, false);
    }

    private static void fold() {
        LiveReplySteps s = new LiveReplySteps();
        s.raise();
        s.up(true);
        s.fold();
        at(s, Place.CHIP, false, false);
        s.restore();
        at(s, Place.CARD, false, false);
    }

    private static void coveredPrompt() {
        LiveReplySteps s = new LiveReplySteps();
        s.ask();
        check(!s.requestSheet(true));
        check(!s.pendingSheet());
        check(s.requestSheet(false));
        check(!s.requestSheet(false));
        check(s.takeSheet() && !s.takeSheet());
        at(s, Place.CARD, true, false);
        s.sent();
        check(!s.requestSheet(false));
        s.write();
        check(s.requestSheet(false));
        s.fold();
        check(!s.takeSheet());
        s.ask();
        check(s.requestSheet(false));
        s.ask();
        check(!s.takeSheet());
    }

    public static void main(String[] args) {
        coveredPrompt();
        backKeepsTheAnswer();
        leavesTheAppAlone();
        fullWhileWriting();
        oneStepDownAtATime();
        returnsAsItWasLeft();
        emptyPrompt();
        fold();
        System.out.println("LiveReplySteps: ok");
    }
}
