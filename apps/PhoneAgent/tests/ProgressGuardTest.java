package org.jesusos.phoneagent;

public final class ProgressGuardTest {
    public static void main(String[] args) {
        ProgressGuard guard = new ProgressGuard();
        check(!guard.exhausted("changed", true));
        check(!guard.exhausted("covered", false));
        check(guard.exhausted("changed", true));

        guard = new ProgressGuard();
        for (int i = 0; i < 4; i++) check(!guard.exhausted("wait", false));
        check(!guard.exhausted("wait", true));
        for (int i = 0; i < 4; i++) check(!guard.exhausted("tap", false));
        check(guard.exhausted("scrollDown", false));

        guard = new ProgressGuard();
        for (int i = 0; i < 10; i++) {
            check(!guard.exhausted("changed", true));
            check(!guard.exhausted("tap", true));
        }
    }

    private static void check(boolean expected) {
        if (!expected) throw new AssertionError();
    }
}
