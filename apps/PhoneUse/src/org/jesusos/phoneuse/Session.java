package org.jesusos.phoneuse;

import java.util.Objects;

/**
 * One temporary session: observe, fill, verify, ask the user, recheck, submit, verify.
 *
 * <p>Each input happens at most once and there are no retries. Any surprise is terminal. Contains
 * no Android types and must be used from one thread.
 */
final class Session {
    static final int MAX_TEXT = 240;
    static final long LIMIT_MS = 120_000;
    static final long STEP_MS = 15_000;

    /** Moving between the two apps must be quick, or the user may have gone elsewhere. */
    static final long HANDOFF_MS = 6_000;

    static final long CONFIRM_MS = 60_000;

    enum Phase {
        LOOKING,
        FILLING,
        CHECKING,
        ASKING,
        CONFIRMING,
        RETURNING,
        SUBMITTING,
        VERIFYING,
        DONE,
        STOPPED
    }

    /** The names also travel over the bridge. */
    enum Reason {
        USER("You stopped Phone Use."),
        DENIED("You did not approve the submission."),
        LEFT("Feedback Lab was no longer in front."),
        LOCKED("The phone was locked."),
        STALE("The screen changed before the next action."),
        CHANGED("The form did not match what Phone Use expected."),
        DRAFT("Feedback Lab already had a draft, so Phone Use left it alone."),
        UNSUPPORTED("This screen does not allow Phone Use."),
        EXPIRED("The session ran out of time."),
        LOST("The connection to Feedback Lab was lost."),
        UNAVAILABLE("Install Feedback Lab, signed with the same test key, before Phone Use.");

        final String text;

        Reason(String text) {
            this.text = text;
        }

        static Reason parse(String name) {
            for (Reason reason : values()) {
                if (reason.name().equals(name)) return reason;
            }
            return LOST;
        }
    }

    static final class Observation {
        final long revision;
        final int window;
        final String draft;
        final String status;
        final int submissions;

        Observation(long revision, int window, String draft, String status, int submissions) {
            this.revision = revision;
            this.window = window;
            this.draft = Objects.requireNonNull(draft);
            this.status = Objects.requireNonNull(status);
            this.submissions = submissions;
        }

        /** Same window and contents as an earlier look, apart from the draft. */
        boolean follows(Observation before, String expectedDraft) {
            return revision > before.revision
                    && window == before.window
                    && submissions == before.submissions
                    && status.equals(before.status)
                    && draft.equals(expectedDraft);
        }
    }

    /** The complete set of things a session can do. Every call is asynchronous. */
    interface Target {
        /** Whether the phone is locked or its screen is off. Checked before every step. */
        boolean isLocked();

        void observe();

        void fill(long revision, String text);

        void askUser(long revision, String request);

        void submit(long revision, String text);

        void close();
    }

    final String text;
    private final Target target;
    private final String request;
    private final long expires;
    private long stepExpires;
    private Phase phase = Phase.LOOKING;
    private Reason reason;
    private boolean submitting;
    private Observation last;

    /** The request must be an unguessable value, used for this session only. */
    Session(String text, String request, Target target, long now) {
        if (!isValidText(text)) throw new IllegalArgumentException();
        this.text = text;
        this.request = Objects.requireNonNull(request);
        this.target = target;
        expires = now + LIMIT_MS;
        stepExpires = now + STEP_MS;
    }

    /** Rejects anything that could make the confirmation look different from the actual input. */
    static boolean isValidText(String text) {
        if (text == null || text.trim().isEmpty() || text.length() > MAX_TEXT) return false;
        return text.codePoints()
                .noneMatch(
                        c -> {
                            switch (Character.getType(c)) {
                                case Character.CONTROL:
                                case Character.FORMAT:
                                case Character.LINE_SEPARATOR:
                                case Character.PARAGRAPH_SEPARATOR:
                                case Character.PRIVATE_USE:
                                case Character.SURROGATE:
                                case Character.UNASSIGNED:
                                    return true;
                                default:
                                    return false;
                            }
                        });
    }

    void start(long now) {
        if (!live(now) || phase != Phase.LOOKING || last != null) return;
        enter(Phase.LOOKING, now, HANDOFF_MS);
        target.observe();
    }

    void observed(Observation seen, long now) {
        if (!live(now)) return;
        Observation before = last;
        last = seen;
        switch (phase) {
            case LOOKING:
                if (!seen.draft.isEmpty()) {
                    stop(Reason.DRAFT);
                    return;
                }
                enter(Phase.FILLING, now, STEP_MS);
                target.fill(seen.revision, text);
                return;
            case CHECKING:
                if (!seen.follows(before, text)) break;
                enter(Phase.ASKING, now, HANDOFF_MS);
                target.askUser(seen.revision, request);
                return;
            case RETURNING:
                if (!seen.follows(before, text)) break;
                enter(Phase.SUBMITTING, now, STEP_MS);
                target.submit(seen.revision, text);
                return;
            case VERIFYING:
                if (seen.revision <= before.revision
                        || seen.window != before.window
                        || seen.submissions != before.submissions + 1
                        || !seen.draft.isEmpty()) {
                    break;
                }
                phase = Phase.DONE;
                target.close();
                return;
            default:
                break;
        }
        stop(Reason.CHANGED);
    }

    /** Called once immediately before sending the submission to the other process. */
    boolean beginSubmit(long now) {
        if (!live(now) || phase != Phase.SUBMITTING || submitting) return false;
        submitting = true;
        return true;
    }

    /** The target performed the requested input. Its effect is still unverified. */
    void acted(long now) {
        if (!live(now)) return;
        if (phase == Phase.FILLING) {
            enter(Phase.CHECKING, now, STEP_MS);
        } else if (phase == Phase.SUBMITTING && submitting) {
            enter(Phase.VERIFYING, now, STEP_MS);
        } else {
            stop(Reason.CHANGED);
            return;
        }
        target.observe();
    }

    /** The confirmation screen opened. Works once, and only shortly after the request. */
    boolean show(String candidate, long now) {
        if (!live(now) || phase != Phase.ASKING || !request.equals(candidate)) return false;
        enter(Phase.CONFIRMING, now, CONFIRM_MS);
        return true;
    }

    /** Called only by the confirmation screen. Valid once, for the text on that screen. */
    boolean approve(String candidate, long now) {
        if (!live(now) || phase != Phase.CONFIRMING || !request.equals(candidate)) return false;
        enter(Phase.RETURNING, now, HANDOFF_MS);
        target.observe();
        return true;
    }

    void stop(Reason why) {
        if (isOver()) return;
        phase = Phase.STOPPED;
        reason = why;
        target.close();
    }

    /** Applies the lock and time limits. Returns whether the session can continue. */
    boolean live(long now) {
        if (!isOver() && target.isLocked()) stop(Reason.LOCKED);
        if (!isOver() && (now >= expires || now >= stepExpires)) stop(Reason.EXPIRED);
        return !isOver();
    }

    boolean isOver() {
        return phase == Phase.DONE || phase == Phase.STOPPED;
    }

    Phase phase() {
        return phase;
    }

    Reason reason() {
        return reason;
    }

    String result() {
        if (phase == Phase.DONE) {
            return "Done. Feedback Lab recorded one simulated submission. Nothing was sent.";
        }
        if (phase != Phase.STOPPED) return "";
        return reason.text
                + (submitting
                        ? " The simulated submission may have gone through. Check Feedback Lab."
                        : " Nothing was submitted.");
    }

    private void enter(Phase next, long now, long limit) {
        phase = next;
        stepExpires = now + limit;
    }
}
