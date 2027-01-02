package org.jesusos.assistant;

import org.jesusos.assistant.LiveReplySource.Subject;
import org.jesusos.assistant.LiveReplyState.Command;
import org.jesusos.assistant.LiveReplyState.Offer;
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

    private static void textOnlyAfterBack() {
        LiveReplySource editor = new LiveReplySource("chat", "Chat", "field", "selection", true);
        LiveReplySteps steps = new LiveReplySteps();
        steps.ask();
        check(steps.requestSheet(false));
        boolean dialog = steps.takeSheet();
        check(dialog && steps.back(true));
        at(steps, Place.CARD, false, false);
        steps.write();
        // Back dropped the empty prompt. A missing subject ordinarily means a follow-up.
        check(Subject.destination(editor, Subject.forSend(null, false)) == editor);
        Subject<String> plain = Subject.forSend(null, dialog);
        check(plain != null && plain.picture == null && !plain.rewrite && !plain.photo);
        LiveReplySource destination = Subject.destination(editor, plain);
        check(destination == LiveReplySource.NONE && destination.field == null);
        check(destination.prompt("Question", false).equals("Question"));

        // A prior selection cannot enter the dialog, even if supplied again. The picture taken for
        // this prompt can, without the editor behind it.
        Subject<String> rewrite = new Subject<>(editor, null, false);
        rewrite.rewrite = true;
        Subject<String> picture = new Subject<>(editor, "image", true);
        for (Subject<String> stale : java.util.List.of(rewrite, picture)) {
            plain = Subject.forSend(stale, dialog);
            // The dialog says that the text was left out, unless the user had removed it.
            check(stale.hasText() && !plain.hasText());
            check(plain.picture == stale.picture && !plain.rewrite);
            check((plain.from == LiveReplySource.NONE) == (stale.picture == null));
            check(plain.from.field == null && plain.from.excerpt == null && !plain.from.selection);
            check(stale.picture == null || plain.from.label.equals("Chat"));
            check(plain.photo == stale.photo); // The invocation still selects its model.
            check(Subject.forSend(stale, false) == stale);
            stale.declined = true;
            check(!stale.hasText());
        }
    }

    private static void lateRefusal() {
        LiveReplyState state = new LiveReplyState("phone", "");
        state.sent(new Command("old", "message", "Overlay question"));
        // Camera opened while the overlay request was waiting for the model catalog.
        state.refuse();
        check(state.restoreQuestion(true, "Describe this") == null);
        check(state.restoreQuestion(true, "") == null);
        check(state.restoreQuestion(false, "").equals("Overlay question"));
        check(state.restoreQuestion(false, "Detail").equals("Overlay question\n\nDetail"));
        state.discardRequest();
        check(state.restoreQuestion(false, "") == null);
    }

    private static void retiredInput() {
        LiveReplyState state = new LiveReplyState("phone", "thread");
        state.sent(new Command("old", "old-message", "Rewrite this"));
        state.discardRequest();
        // No delayed encoder result or refusal can restore the old input.
        check(!state.hasRequest() && state.running());
        check(state.apply(1, "phone", "thread", "", "failed", "", false, "other", "", true));
        check(state.editable() && !state.hasRequest() && state.retry() == null);
        check(state.threadId.equals("thread") && state.question().equals("Rewrite this"));

        // A fresh text-only command may retry exactly its own input.
        Command fresh = new Command("new", "new-message", "Question");
        state.sent(fresh);
        check(state.hasRequest() && state.turns.size() == 1);
        check(state.apply(1, "phone", "thread", "", "failed", "", false, "offline", "", false));
        check(state.retry() == fresh);
        // A later fallback retains observation of the same turn, without a replay.
        state.discardRequest();
        check(state.apply(1, "phone", "thread", "", "failed", "", false, "offline", "", false));
        check(state.offer() == Offer.CHECK_STATUS && state.retry() == null);
        check(state.checkStatus() && state.messageId.equals("new-message"));
        check(
                state.apply(
                        1, "phone", "thread", "turn", "complete", "Answer", false, "", "", false));
        check(state.canReply() && state.answer().equals("Answer"));
    }

    /** A phone in landscape, 411 dp high, with the keyboard of the app open. */
    private static void room() {
        float phone = 411, above = 138; // Between the status bar and the keyboard.
        float handle = 20, question = 48, buttons = 48, line = 21 + 12;
        check(handle + question + buttons + 22 >= above); // Nothing was left for the answer.
        check(LiveRoom.tight(phone, true, false, false));
        float room = Math.min(above, phone * LiveRoom.share(true, false, true, true, false));
        check(room - buttons - 8 >= 2 * line);
        // Only then. The user's own prompt, the whole log and portrait keep what they had.
        check(!LiveRoom.tight(phone, false, false, false));
        check(!LiveRoom.tight(phone, true, true, false));
        check(!LiveRoom.tight(phone, true, false, true));
        check(!LiveRoom.tight(891, true, false, false));
        check(LiveRoom.share(false, false, false, true, false) == .25f);
        check(LiveRoom.share(false, false, false, true, true) == .3f);
        check(LiveRoom.share(false, false, false, false, false) == .4f);
        check(LiveRoom.share(true, false, false, false, false) == .6f);
        check(LiveRoom.share(false, true, false, true, false) == .6f);
    }

    private static void claims() {
        LiveClaim claims = new LiveClaim();
        int rewrite = claims.take();
        check(claims.holds(rewrite));
        // Another prompt opened. The late answer and the timeout of the first one do nothing.
        int newer = claims.take();
        check(!claims.holds(rewrite) && claims.holds(newer));
        // Opening ends its own claim too, so its timeout can't open it twice.
        claims.take();
        check(!claims.holds(newer) && !claims.holds(rewrite));
    }

    public static void main(String[] args) {
        room();
        claims();
        textOnlyAfterBack();
        lateRefusal();
        retiredInput();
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
