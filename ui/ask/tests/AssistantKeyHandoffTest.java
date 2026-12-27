/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.server.input;

/** Runs against the class extracted from assistant_keyboard.patch without Android or a device. */
public final class AssistantKeyHandoffTest {
    private static final long START = 10_000;
    private static final long WAIT = START + AssistantKeyHandoff.WAIT_MS;
    private static final long END = START + AssistantKeyHandoff.GUARD_MS;

    private static AssistantKeyHandoff start() {
        return new AssistantKeyHandoff(-1, 10123, START);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        AssistantKeyHandoff keys = start();
        check(keys.predates(START));
        check(!keys.predates(START + 1));
        check(keys.intercept(START, false, false, false) == 10);
        check(keys.intercept(START + 10, false, false, false) == 10);
        check(keys.intercept(WAIT - 1, false, false, false) == 1);
        check(keys.intercept(WAIT, false, true, false) == 0);
        check(!keys.lostText());

        keys = start();
        check(keys.intercept(START, false, false, true) < 0);
        check(keys.intercept(WAIT, false, false, false) < 0);
        check(keys.intercept(WAIT + 1, false, false, false) < 0);
        check(keys.lostText());
        check(keys.intercept(WAIT + 10, false, true, false) == 0);
        check(keys.intercept(WAIT + 20, false, true, true) < 0);
        check(!keys.expired(END, END - 1, true));
        check(!keys.expired(END + 1, END - 1, false));
        check(keys.expired(END, END, true));
        check(keys.expired(END, 0, true));
        check(!keys.expired(END, 0, false));

        keys = start();
        long draw = START + AssistantKeyHandoff.DRAW_MS;
        check(keys.intercept(WAIT, true, false, false) == 10);
        check(keys.intercept(draw - 1, true, false, false) == 1);
        check(keys.intercept(draw, true, false, false) < 0);
        check(keys.intercept(draw, false, true, true) < 0);

        keys = start();
        keys.cancel();
        check(keys.intercept(START + 1, false, false, false) < 0);
        check(keys.intercept(START + 2, false, true, false) < 0);
        check(keys.intercept(START + 3, false, true, true) < 0);
    }
}
