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
        draft();
        picks();
        diff();
    }
}
