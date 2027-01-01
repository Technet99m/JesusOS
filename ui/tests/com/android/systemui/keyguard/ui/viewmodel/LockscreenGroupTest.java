/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.keyguard.ui.viewmodel;

import static com.android.systemui.keyguard.ui.viewmodel.LockscreenGroup.group;
import static com.android.systemui.keyguard.ui.viewmodel.LockscreenGroup.single;

import java.util.ArrayList;
import java.util.List;

/** Which notifications and groups may be on the lock screen. Names with "secret" may not. */
public class LockscreenGroupTest {
    public static void main(String[] args) {
        same("all allowed", List.of(single("a"), group("sum", List.of("b", "c"))),
                single("a"), group("sum", List.of("b", "c")));
        same("secret notification", List.of(single("a secret"), single("b")), single("b"));
        same("group with only secret children",
                List.of(group("sum", List.of("b secret", "c secret")), single("d")), single("d"));
        same("one child left", List.of(group("sum", List.of("b secret", "c"))),
                group("sum", List.of("c")));
        same("secret summary", List.of(group("sum secret", List.of("b", "c secret", "d"))),
                single("b"), single("d"));
        same("secret group", List.of(group("sum secret", List.of("b secret"))));
        same("group that lost its children", List.of(group("sum", List.of())));
        // Checked a second time, a group is still a group
        List<LockscreenGroup<String>> once =
                LockscreenGroup.filter(List.of(group("sum", List.of("b"))), s -> true);
        check(LockscreenGroup.filter(once, s -> s.equals("sum")).isEmpty(), "filtered twice");

        List<String> reused = new ArrayList<>(List.of("b"));
        LockscreenGroup<String> kept = group("sum", reused);
        reused.clear();
        check(kept.children().equals(List.of("b")), "a copy of the children");
        System.out.println("lock screen groups: ok");
    }

    @SafeVarargs
    private static void same(
            String what, List<LockscreenGroup<String>> all, LockscreenGroup<String>... expected) {
        List<LockscreenGroup<String>> shown =
                LockscreenGroup.filter(all, s -> !s.endsWith("secret"));
        check(shown.equals(List.of(expected)), what + ": " + shown);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
