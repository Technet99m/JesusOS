package org.jesusos.assistant;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the agent needs from the user, exactly as the card shows it. {@code seen} names this content
 * to the service, which refuses an answer to anything else. No Android code.
 */
final class LiveAsk {
    static final class Choice {
        final String label, note, value;

        Choice(String label, String note, String value) {
            this.label = label;
            this.note = note;
            this.value = value;
        }
    }

    static final class Question {
        final String id, text;
        final List<Choice> choices;
        final boolean many, custom;

        Question(String id, String text, List<Choice> choices, boolean many, boolean custom) {
            this.id = id;
            this.text = text;
            this.choices = choices;
            this.many = many;
            this.custom = custom;
        }
    }

    final String id, seen;

    /** "question", or what would happen: "command", "message", "calendar" and so on. */
    final String kind;

    /** The heading, such as "Message Anna?". Empty if only the kind is known. */
    final String title;

    /** The command or the message itself. */
    final String text;

    /** Why, the app, or a warning, one below the other. */
    final List<String> notes;

    final List<Question> questions;
    final boolean canAllow, canRefuse, canExplain, cut;

    /** Whether the text can be changed before it is allowed. */
    final boolean editable;

    /** What the service calls a refusal: "decline", or "cancel" if that is all T3 offers. */
    final String refusal;

    LiveAsk(
            String id,
            String seen,
            String kind,
            String title,
            String text,
            List<String> notes,
            List<Question> questions,
            boolean canAllow,
            boolean canRefuse,
            boolean canExplain,
            boolean cut,
            boolean editable,
            String refusal) {
        this.refusal = refusal;
        this.id = id;
        this.seen = seen;
        this.kind = kind;
        this.title = title;
        this.text = text;
        this.notes = notes;
        this.questions = questions;
        this.canAllow = canAllow;
        this.canRefuse = canRefuse;
        this.canExplain = canExplain;
        this.cut = cut;
        this.editable = editable;
    }

    boolean question() {
        return !questions.isEmpty();
    }

    /** What the main button does for an approval. */
    enum Main {
        ALLOW,
        /** Opens the whole log, where the button to allow it is below the request. */
        SHOW_ALL,
        /** Only T3 Code can allow it. */
        OPEN_CHAT
    }

    /** Nothing is allowed from a card that hides a part of it. Refusing is always possible. */
    Main main(boolean whole) {
        if (!canAllow) return Main.OPEN_CHAT;
        return whole ? Main.ALLOW : Main.SHOW_ALL;
    }

    /**
     * Whether the app comes before the text when not all of it is visible. Phone Use gives a heading
     * and the app. A command from the agent has neither, and is itself what matters most.
     */
    boolean notesFirst(boolean whole) {
        return !whole && !title.isEmpty();
    }

    boolean same(LiveAsk other) {
        return other != null && id.equals(other.id) && seen.equals(other.seen);
    }

    /** Whether {@code now} is another request than the one shown before. */
    static boolean arrived(LiveAsk before, LiveAsk now) {
        return now != null && !now.same(before);
    }

    /**
     * Whether the whole log goes to the heading of {@code now}. {@code kept} is the place to stay
     * at, or -1. Someone who reads further up when the first request comes is left alone. One that
     * replaces another has to be read from its heading, wherever the user was in the old one.
     */
    static boolean toStart(LiveAsk before, LiveAsk now, boolean fresh, boolean atEnd, int kept) {
        if (now == null) return false;
        if (arrived(before, now)) return fresh || atEnd || before != null;
        return fresh && kept < 0;
    }

    /** Where the user was in the whole log while a keyboard takes its place on a short screen. */
    static final class Place {
        private Object chat;
        private LiveAsk ask;
        private int at;

        void hide(Object chat, LiveAsk ask, int at) {
            this.chat = chat;
            this.ask = ask;
            this.at = at;
        }

        /** The place, or -1 if this isn't the same request in the same chat. Forgets it. */
        int back(Object chat, LiveAsk ask) {
            boolean same = this.ask != null && this.chat == chat && this.ask.same(ask);
            this.chat = null;
            this.ask = null;
            return same ? at : -1;
        }
    }

    /**
     * The touch that a click comes from. Clicks of a keyboard or a screen reader have none. A click
     * runs some time after its touch, when the next one may have begun already. Clicks and ends both
     * run in the order of the touches, so the oldest touch that hasn't ended is the click's own.
     */
    static final class Touch {
        /** One touch. Two can begin in the same millisecond, so it is the object that counts. */
        static final class Down {
            private final long time;
            private boolean covered;

            private Down(long time) {
                this.time = time;
            }

            /** Call for each event of the touch. Once covered, it stays so. */
            void cover(boolean obscured) {
                covered |= obscured;
            }
        }

        private final ArrayDeque<Down> open = new ArrayDeque<>();

        /** {@code time} is when the finger went down. */
        Down begin(long time) {
            Down down = new Down(time);
            open.add(down);
            return down;
        }

        /** Call after the click of this touch. Later touches stay. */
        void end(Down down) {
            if (!open.contains(down)) return;
            while (open.remove() != down) {}
        }

        /** The newest touch, or null. */
        Down last() {
            return open.peekLast();
        }

        /** When a click that arrives {@code now} began. */
        long began(long now) {
            return open.isEmpty() ? now : open.peek().time;
        }

        boolean obscured() {
            return !open.isEmpty() && open.peek().covered;
        }
    }

    /**
     * Guards one shown request against a tap that wasn't meant for it: too soon after it appeared or
     * changed, while something covers it, or a second time.
     */
    static final class Guard {
        /** Long enough to notice that the button below the finger is a different one. */
        static final long SETTLE_MS = 700;

        private String id = "", seen = "";
        private long since;
        private boolean used;

        /** Call on every draw. {@code moved} is true if the buttons are in another place now. */
        void shown(LiveAsk ask, boolean moved, long now) {
            boolean other = ask == null || !id.equals(ask.id) || !seen.equals(ask.seen);
            if (!other && !moved) return;
            if (other) used = false;
            id = ask == null ? "" : ask.id;
            seen = ask == null ? "" : ask.seen;
            since = now;
        }

        /** {@code began} is when the finger went down, however late the tap arrives. */
        boolean takes(LiveAsk ask, boolean obscured, long began) {
            if (ask == null || used || obscured || began - since < SETTLE_MS) return false;
            if (!Objects.equals(ask.id, id) || !Objects.equals(ask.seen, seen)) return false;
            used = true;
            return true;
        }

        /** An answer was given in another way than by a button. */
        void spend() {
            used = true;
        }

        /** The service didn't take the answer, so the user may try again. */
        void again(long now) {
            used = false;
            since = now;
        }
    }

    /**
     * What the message field is open for while a request waits. It belongs to the request the user
     * saw then, and the text never goes to another one.
     */
    static final class Draft {
        private enum Mode {
            /** A new text, or what to change. */
            CHANGE,
            /** The user's own answer to one of the questions. */
            ANSWER
        }

        private final Mode mode;
        private final LiveAsk to;
        private final String question;

        private Draft(Mode mode, LiveAsk to, String question) {
            this.mode = mode;
            this.to = to;
            this.question = question;
        }

        static Draft change(LiveAsk to) {
            return new Draft(Mode.CHANGE, to, "");
        }

        static Draft answer(LiveAsk to, String question) {
            return new Draft(Mode.ANSWER, to, question);
        }

        boolean changes() {
            return mode == Mode.CHANGE;
        }

        /** The question it answers, or null. */
        Question question() {
            if (!changes()) for (Question q : to.questions) if (q.id.equals(question)) return q;
            return null;
        }

        /** Whether the open request is still the one the user saw, and takes this. */
        boolean fits(LiveAsk now) {
            if (!to.same(now)) return false;
            return changes() ? now.editable || now.canExplain : question() != null;
        }
    }

    /** The answers the user has picked so far. */
    static final class Picks {
        private final Map<String, List<String>> picked = new LinkedHashMap<>();

        boolean on(Question q, String value) {
            return picked.getOrDefault(q.id, List.of()).contains(value);
        }

        void toggle(Question q, String value) {
            List<String> now = picked.computeIfAbsent(q.id, k -> new ArrayList<>());
            if (now.remove(value)) return;
            if (!q.many) now.clear();
            now.add(value);
        }

        /** The user's own answer, or empty. */
        String other(Question q) {
            for (String value : picked.getOrDefault(q.id, List.of()))
                if (q.choices.stream().noneMatch(c -> c.value.equals(value))) return value;
            return "";
        }

        /** An own answer replaces the listed ones. Blank text gives them back. */
        void write(Question q, String text) {
            if (text.isBlank()) {
                picked.getOrDefault(q.id, new ArrayList<>())
                        .removeIf(v -> q.choices.stream().noneMatch(c -> c.value.equals(v)));
                return;
            }
            List<String> only = new ArrayList<>();
            only.add(text.strip());
            picked.put(q.id, only);
        }

        /** All answers, or null while one is missing. */
        Map<String, List<String>> complete(LiveAsk ask) {
            Map<String, List<String>> out = new LinkedHashMap<>();
            for (Question q : ask.questions) {
                List<String> values = picked.getOrDefault(q.id, List.of());
                if (values.isEmpty()) return null;
                out.put(q.id, values);
            }
            return out;
        }
    }
}
