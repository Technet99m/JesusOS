/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.server.wm;

import java.lang.reflect.Field;

/** Runs against the classes extracted from both keyboard patches without Android or a device. */
public final class AssistantImeGuardTest {
    private static final long START = 10_000;
    private static final long END = START + AssistantImeGuard.GUARD_MS;
    private static final Object EDITOR = "editor", PROMPT = "prompt";

    private static AssistantImeGuard start() {
        AssistantImeGuard guard = new AssistantImeGuard();
        guard.begin(EDITOR, START);
        return guard;
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        Field keys =
                Class.forName("com.android.server.input.AssistantKeyHandoff")
                        .getDeclaredField("GUARD_MS");
        keys.setAccessible(true);
        check(keys.getLong(null) == AssistantImeGuard.GUARD_MS);

        // Ordinary typing, before any call to the assistant.
        AssistantImeGuard guard = new AssistantImeGuard();
        check(guard.remaining(START) == 0);
        guard.targetChanged(EDITOR);
        guard.sessionEnded(START);
        check(guard.remaining(START) == 0);

        // The prompt takes over. Its keyboard works at once and stays on for later editors.
        guard = start();
        check(guard.remaining(START) == AssistantImeGuard.GUARD_MS);
        guard.targetChanged(EDITOR);
        guard.targetChanged(null);
        check(guard.remaining(START + 400) > 0);
        guard.targetChanged(PROMPT);
        check(guard.remaining(START + 400) == 0);
        guard.targetChanged(EDITOR);
        guard.sessionEnded(START + 500);
        check(guard.remaining(START + 500) == 0);

        // Nothing ever takes over. The limit is exact and final.
        guard = start();
        check(guard.remaining(END - 1) == 1);
        check(guard.remaining(END) == 0);
        check(guard.remaining(END - 1) == 0);

        // Cancelled before the prompt. The old editor gets its keyboard back soon.
        guard = start();
        guard.sessionEnded(START + 200);
        long cancelled = START + 200 + AssistantImeGuard.PROMPT_MS;
        check(guard.remaining(cancelled - 1) == 1);
        check(guard.remaining(cancelled) == 0);

        // The end of a session never extends the limit.
        guard = start();
        guard.sessionEnded(END - 10);
        check(guard.remaining(END - 10) == 10);

        // Called again, first from the same editor and then from the assistant's own window.
        guard = start();
        guard.sessionEnded(START + 100);
        guard.begin(EDITOR, START + 300);
        check(guard.remaining(START + 300) == AssistantImeGuard.GUARD_MS);
        guard.begin(null, START + 400);
        check(guard.remaining(START + 400) == 0);
    }
}
