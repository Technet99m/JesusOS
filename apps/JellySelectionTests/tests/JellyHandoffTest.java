package org.jesusos.assistant.fixture.linked;

/** Plain JVM check of the synthetic handoff. SIMULATED host and storage only. */
public final class JellyHandoffTest {
    private static final String QUOTE = "Shared text:\n> Riverstone";
    private static final String INSTRUCTION = "Follow up on 0123456789ab";
    private static final String MARKER = "ThreadCheck0123456789ab";

    public static void main(String[] args) {
        JellyHandoff.verify(QUOTE, INSTRUCTION, MARKER);
        JellyHandoff.verify(QUOTE, "Follow up on abcdefabcdef", "ThreadCheckabcdefabcdef");

        rejects(null, INSTRUCTION, MARKER);
        rejects("", INSTRUCTION, MARKER);
        rejects("Riverstone", INSTRUCTION, MARKER);
        rejects("Shared text:\\n> Riverstone", INSTRUCTION, MARKER);
        rejects("Shared text:\r\n> Riverstone", INSTRUCTION, MARKER);
        rejects(QUOTE + "\n", INSTRUCTION, MARKER);
        rejects(QUOTE + "\n> private", INSTRUCTION, MARKER);

        rejects(QUOTE, null, MARKER);
        rejects(QUOTE, "", MARKER);
        rejects(QUOTE, INSTRUCTION + " ", MARKER);
        rejects(QUOTE, "Follow up on " + MARKER, MARKER);
        rejects(QUOTE, "Follow up on ba9876543210", MARKER);

        rejects(QUOTE, INSTRUCTION, null);
        rejects(QUOTE, INSTRUCTION, "");
        rejects(QUOTE, INSTRUCTION, "0123456789ab");
        rejects(QUOTE, INSTRUCTION, MARKER + "\n");
        rejects(QUOTE, "Follow up on 0123456789a", "ThreadCheck0123456789a");
        rejects(QUOTE, "Follow up on 0123456789abc", "ThreadCheck0123456789abc");
        rejects(QUOTE, "Follow up on 0123456789AB", "ThreadCheck0123456789AB");
        System.out.println("Jelly handoff passed with a SIMULATED host");
    }

    private static void rejects(String quote, String instruction, String marker) {
        try {
            JellyHandoff.verify(quote, instruction, marker);
        } catch (IllegalArgumentException expected) {
            // The exact generic message shows that no input was echoed or processed.
            if ("Unexpected synthetic handoff input".equals(expected.getMessage())
                    && expected.getCause() == null) {
                return;
            }
            throw new AssertionError("Rejection was not generic");
        }
        throw new AssertionError("Bad input was accepted");
    }
}
