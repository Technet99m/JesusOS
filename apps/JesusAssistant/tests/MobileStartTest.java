package org.jesusos.assistant;

public final class MobileStartTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(MobileStart.decide(null, false, false, 0) == MobileStart.WAIT);
        check(MobileStart.decide(null, false, false, 29_999) == MobileStart.WAIT);
        check(MobileStart.decide(false, false, false, 1_000) == MobileStart.OFFER);
        check(MobileStart.decide(true, false, false, 1_000) == MobileStart.OPEN);
        check(MobileStart.decide(null, false, false, 30_000) == MobileStart.OPEN);
        check(MobileStart.decide(false, false, false, 30_000) == MobileStart.OFFER);
        for (Boolean account : new Boolean[] {null, false, true}) {
            check(MobileStart.decide(account, true, false, 0) == MobileStart.OPEN);
            check(MobileStart.decide(account, false, true, 0) == MobileStart.OPEN);
        }
    }
}
