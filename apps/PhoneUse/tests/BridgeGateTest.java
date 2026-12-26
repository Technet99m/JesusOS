package org.jesusos.testtarget;

import java.util.List;

public final class BridgeGateTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        PhoneUseBridge.Gate gate = new PhoneUseBridge.Gate();
        check(!gate.claim(0, List.of()));
        long first = gate.issue(List.of("a"));
        check(gate.claim(first, List.of("a")));
        check(!gate.claim(first, List.of("a"))); // One input per look.

        long stale = gate.issue(List.of("a"));
        long current = gate.issue(List.of("a"));
        check(first < stale && stale < current);
        check(!gate.claim(stale, List.of("a")));
        check(!gate.claim(current, List.of("a"))); // A failed claim also needs a new look.

        long changed = gate.issue(List.of("a"));
        check(!gate.claim(changed, List.of("b")));

        // The bridge does not rely on Phone Use to validate the text.
        check(PhoneUseBridge.Gate.isFillable("Größere Tasten 👍"));
        check(PhoneUseBridge.Gate.isFillable("a".repeat(240)));
        for (String bad :
                new String[] {
                    null,
                    "",
                    "  ",
                    "a".repeat(241),
                    "a\nb",
                    "a\u0000b",
                    "a\u202eb",
                    "a\u200bb",
                    "a\u2028b",
                    "\ud800"
                }) {
            check(!PhoneUseBridge.Gate.isFillable(bad));
        }
        System.out.println("Bridge gate tests passed");
    }
}
