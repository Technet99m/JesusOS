package org.jesusos.assistant;

import java.util.List;
import java.util.Map;
import org.jesusos.assistant.LiveAsk.Choice;
import org.jesusos.assistant.LiveAsk.Guard;
import org.jesusos.assistant.LiveAsk.Picks;
import org.jesusos.assistant.LiveAsk.Question;

public final class LiveAskTest {
    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static LiveAsk ask(String id, String seen, List<Question> questions) {
        return new LiveAsk(
                id, seen, "message", "", "Hi", List.of(), questions, true, true, true, false, true,
                "decline");
    }

    private static void guard() {
        LiveAsk first = ask("a", "1", List.of()), changed = ask("a", "2", List.of());
        Guard g = new Guard();
        g.shown(first, false, 1000);
        // A finger that was already on its way.
        check(!g.takes(first, false, 1100));
        // Something lies over the button.
        check(!g.takes(first, true, 5000));
        // Not what is on the screen.
        check(!g.takes(changed, false, 5000) && !g.takes(null, false, 5000));
        check(g.takes(first, false, 5000) && !g.takes(first, false, 5001));
        // The same request with other content starts over.
        g.shown(changed, false, 6000);
        check(!g.takes(changed, false, 6100) && g.takes(changed, false, 6000 + Guard.SETTLE_MS));
        // Redrawing it, or moving its buttons, doesn't allow a second answer.
        g.shown(changed, false, 9000);
        g.shown(changed, true, 9000);
        check(!g.takes(changed, false, 20_000));
        g.again(20_000);
        check(!g.takes(changed, false, 20_100) && g.takes(changed, false, 21_000));
    }

    private static LiveAsk approval(String kind, String title, boolean canAllow) {
        return new LiveAsk(
                "a", "1", kind, title, "Hi", List.of("Test Parcel"), List.of(), canAllow, true,
                true, false, true, "decline");
    }

    /** Nothing is allowed from a card that hides a part of the request, whatever it is for. */
    private static void approvals() {
        for (String kind :
                List.of(
                        "command", "file-change", "message", "calendar", "settings", "call", "buy",
                        "delete", "final", "app", "access", "account", "pair", "unclear", "new"))
            for (String title : List.of("", "Exclude this app from Phone Use?")) {
                LiveAsk ask = approval(kind, title, true), cut = approval(kind, title, false);
                check(ask.main(true) == LiveAsk.Main.ALLOW);
                check(ask.main(false) == LiveAsk.Main.SHOW_ALL);
                check(cut.main(true) == LiveAsk.Main.OPEN_CHAT);
                check(cut.main(false) == LiveAsk.Main.OPEN_CHAT);
                check(ask.canRefuse && cut.canRefuse);
                // The app is below "this app", unless the request is the command itself.
                check(!ask.notesFirst(true) && ask.notesFirst(false) != title.isEmpty());
            }
        // The button that replaces another one isn't for a tap on its way.
        LiveAsk ask = approval("access", "Exclude this app from Phone Use?", true);
        Guard g = new Guard();
        g.shown(ask, false, 1000);
        g.shown(ask, true, 9000);
        check(!g.takes(ask, false, 9100) && g.takes(ask, false, 9000 + Guard.SETTLE_MS));
    }

    /** The finger has to go down on a button that has settled. When it goes up doesn't matter. */
    private static void touches() {
        LiveAsk ask = approval("access", "Exclude this app from Phone Use?", true);
        LiveAsk.Touch touch = new LiveAsk.Touch();
        Guard g = new Guard();
        g.shown(ask, false, 0);
        // Show all became Allow at 1000. Down 620 ms later, up after 740 ms, or much later still.
        g.shown(ask, true, 1000);
        touch.begin(1620, false);
        check(!g.takes(ask, touch.obscured(), touch.began(1740)));
        check(!g.takes(ask, touch.obscured(), touch.began(9000)));
        // Down before the button was there at all.
        touch.end(1620);
        touch.begin(900, false);
        check(!g.takes(ask, touch.obscured(), touch.began(9000)));
        // That touch is over. A screen reader or a keyboard clicks without one.
        touch.end(900);
        check(touch.began(1690) == 1690 && !g.takes(ask, touch.obscured(), touch.began(1690)));
        check(g.takes(ask, touch.obscured(), touch.began(1700)));

        g.again(2000);
        touch.begin(2700, true);
        check(touch.obscured() && !g.takes(ask, touch.obscured(), touch.began(2800)));
        // The end of one touch leaves the next one alone.
        touch.begin(2750, true);
        check(touch.began(2900) == 2700 && touch.last() == 2750);
        touch.end(2700);
        check(touch.obscured() && touch.began(2900) == 2750);
        touch.end(2750);
        check(!touch.obscured() && touch.began(2900) == 2900);
        touch.begin(2950, false);
        check(g.takes(ask, touch.obscured(), touch.began(3000)));
        check(!g.takes(ask, touch.obscured(), touch.began(3100)));
    }

    /** Only a new request moves the text to its start. */
    private static void arrivals() {
        Question color =
                new Question("c", "Which?", List.of(new Choice("Red", "", "red")), false, true);
        LiveAsk first = ask("a", "1", List.of(color)), again = ask("a", "1", List.of(color));
        // After a run of steps, and after another request or a change of this one.
        check(LiveAsk.arrived(null, first));
        check(LiveAsk.arrived(first, ask("b", "1", List.of())));
        check(LiveAsk.arrived(first, ask("a", "12", List.of(color))));
        check(LiveAsk.arrived(ask("a", "12", List.of(color)), first));
        // Not when it is drawn again, as after a tap on a choice, or when it is gone.
        check(!LiveAsk.arrived(first, first) && !LiveAsk.arrived(first, again));
        check(!LiveAsk.arrived(first, null) && !LiveAsk.arrived(null, null));
    }

    /** Android may deliver the next touch before the click of the last one has run. */
    private static void queuedTouches() {
        LiveAsk ask = approval("access", "Exclude this app from Phone Use?", true);
        LiveAsk.Touch touch = new LiveAsk.Touch();
        Guard g = new Guard();
        g.shown(ask, false, 1000);
        // Too early, and up at 1740. Then a finger goes down anywhere on the card.
        touch.begin(1620, false);
        touch.begin(1850, false);
        check(!g.takes(ask, touch.obscured(), touch.began(1900)));
        touch.end(1620);
        // The second touch counts for its own click.
        check(g.takes(ask, touch.obscured(), touch.began(1910)));
        touch.end(1850);

        // Nor does a clear touch uncover the one before it, or the other way round.
        g.again(2000);
        touch.begin(3000, true);
        touch.begin(3100, false);
        check(!g.takes(ask, touch.obscured(), touch.began(3200)));
        touch.end(3000);
        touch.begin(3300, true);
        check(g.takes(ask, touch.obscured(), touch.began(3400)));
        // The window is gone, and every touch in it.
        touch.end(touch.last());
        check(touch.began(3500) == 3500 && !touch.obscured() && touch.last() == 0);
    }

    /** The text in the field only goes to the request it was written for. */
    private static void draft() {
        Question why = new Question("why", "Why?", List.of(), false, true);
        LiveAsk plain = ask("a", "1", List.of()), asked = ask("q", "1", List.of(why));
        LiveAsk.Draft change = LiveAsk.Draft.change(plain);
        check(change.changes() && change.question() == null && change.fits(ask("a", "1", List.of())));
        check(!change.fits(ask("a", "2", List.of())) && !change.fits(ask("b", "1", List.of())));
        check(!change.fits(null));
        // A question may have any ID without becoming another kind of answer.
        LiveAsk.Draft answer = LiveAsk.Draft.answer(asked, "why");
        check(!answer.changes() && answer.question() == why && answer.fits(asked));
        check(!answer.fits(ask("q", "2", List.of(why))) && !answer.fits(null));
        check(!LiveAsk.Draft.answer(asked, "gone").fits(asked));
        // Some requests can only be allowed or refused.
        LiveAsk fixed =
                new LiveAsk(
                        "a", "1", "command", "", "ls", List.of(), List.of(), true, true, false,
                        false, false, "decline");
        check(!LiveAsk.Draft.change(fixed).fits(fixed));
        Guard g = new Guard();
        g.shown(plain, false, 1000);
        g.spend();
        check(!g.takes(plain, false, 5000));
    }

    private static void picks() {
        List<Choice> choices = List.of(new Choice("A", "", "a"), new Choice("B", "", "b"));
        Question one = new Question("1", "One?", choices, false, true);
        Question many = new Question("2", "Many?", choices, true, false);
        LiveAsk ask = ask("q", "1", List.of(one, many));
        Picks p = new Picks();
        check(p.complete(ask) == null);
        p.toggle(one, "a");
        p.toggle(one, "b");
        check(!p.on(one, "a") && p.on(one, "b") && p.complete(ask) == null);
        p.toggle(many, "a");
        p.toggle(many, "b");
        check(p.complete(ask).equals(Map.of("1", List.of("b"), "2", List.of("a", "b"))));
        p.write(one, " mine ");
        check(p.other(one).equals("mine") && !p.on(one, "b"));
        p.toggle(one, "a");
        check(p.other(one).isEmpty() && p.on(one, "a"));
        p.write(one, "x");
        p.write(one, " ");
        check(p.complete(ask) == null);
        p.toggle(many, "a");
        check(!p.on(many, "a") && p.on(many, "b"));
    }

    private static void diff() {
        StringBuilder out = new StringBuilder();
        for (LiveDiff.Line line : LiveDiff.of("Hi\nold\nBye", "Hi\nnew\nmore\nBye"))
            out.append(line.sign).append(line.text).append('|');
        check(out.toString().equals(" Hi|-old|+new|+more| Bye|"));
        check(LiveDiff.of("a", "a").get(0).sign == ' ');
    }

    public static void main(String[] args) {
        guard();
        approvals();
        arrivals();
        queuedTouches();
        touches();
        draft();
        picks();
        diff();
    }
}
