/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.shared.system;

import android.graphics.Insets;
import android.os.IBinder;
import android.view.InsetsFrameProvider;
import android.view.WindowInsets;
import android.view.WindowManager.LayoutParams;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Arrays;

/** The room for the chat line, with Android's own inset classes and without a device. */
public final class ChatLineTest {
    private static final Insets BAR = Insets.of(0, 0, 0, 63);

    public static void main(String[] args) throws Exception {
        room();
        newBar();
        lateDeath();
        overrides();
        changedInPlace();
        System.out.println("ChatLineTest passed");
    }

    private static void room() throws Exception {
        check(line(0).above(BAR, true, 2.625f).equals(BAR));
        // 42 dp and a gap of 8
        check(line(50).above(BAR, true, 2.625f).equals(Insets.of(0, 0, 0, 63 + 131)));
        // Gestures without the navigation hint
        check(line(50).above(Insets.NONE, true, 2.625f).equals(Insets.of(0, 0, 0, 131)));
        check(line(0).above(Insets.NONE, true, 2.625f).equals(Insets.NONE));
        // Three buttons at the side in landscape
        Insets side = Insets.of(0, 0, 126, 0);
        check(line(50).above(side, false, 2.625f).equals(side));
    }

    /** The launcher makes its taskbar again, for example for another theme. */
    private static void newBar() throws Exception {
        line(50);
        check(new ChatLine(null, null, null, null).heightDp() == 50);
        line(0);
        check(new ChatLine(null, null, null, null).heightDp() == 0);
    }

    /** The assistant dies and starts again, and the news of its death comes after the new line. */
    private static void lateDeath() throws Exception {
        ArrayDeque<Runnable> main = new ArrayDeque<>();
        int[] changes = {0};
        line(0);
        ChatLine line = new ChatLine(null, main::add, null, () -> changes[0]++);
        var started = ChatLine.class.getDeclaredField("mStarted");
        started.setAccessible(true);
        started.setBoolean(line, true);

        Token first = new Token(), second = new Token();
        set(line, 50, first);
        IBinder.DeathRecipient firstGone = first.recipient;
        check(line.heightDp() == 50 && firstGone != null);

        firstGone.binderDied();
        set(line, 40, second);
        // Unlinked with the same recipient. Android throws for any other
        check(first.recipient == null && second.recipient != null);
        main.remove().run();
        check(line.heightDp() == 40 && second.recipient != null && changes[0] == 2);

        second.recipient.binderDied();
        main.remove().run();
        check(line.heightDp() == 0 && second.recipient == null && changes[0] == 3);
        check(main.isEmpty());
    }

    /** A binder that only knows who wants to hear of its death. */
    private static final class Token {
        IBinder.DeathRecipient recipient;
        final IBinder binder =
                (IBinder)
                        Proxy.newProxyInstance(
                                ChatLineTest.class.getClassLoader(),
                                new Class<?>[] {IBinder.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "linkToDeath":
                                            check(recipient == null);
                                            recipient = (IBinder.DeathRecipient) args[0];
                                            return null;
                                        case "unlinkToDeath":
                                            check(recipient == args[0]);
                                            recipient = null;
                                            return true;
                                        default:
                                            throw new AssertionError(method);
                                    }
                                });
    }

    private static void set(ChatLine line, int height, Token token) throws Exception {
        var set = ChatLine.class.getDeclaredMethod("set", int.class, IBinder.class);
        set.setAccessible(true);
        set.invoke(line, height, token.binder);
    }

    /** WindowManager throws if the types change after the window was added. */
    private static void overrides() {
        int[] types = {
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.TYPE_INPUT_METHOD,
            LayoutParams.TYPE_NOTIFICATION_SHADE
        };
        for (Insets bar : new Insets[] {BAR, null}) {
            InsetsFrameProvider.InsetsSizeOverride[] overrides = ChatLine.without(bar);
            check(Arrays.equals(
                    types, Arrays.stream(overrides).mapToInt(o -> o.getWindowType()).toArray()));
            for (var override : overrides) check(override.getInsetsSize() == bar);
        }
    }

    /**
     * The taskbar changes its insets in place and updates its window only if copyFrom finds a
     * change. It finds none, so the launcher has to forget the last params for the chat line.
     */
    private static void changedInPlace() throws Exception {
        InsetsFrameProvider bar =
                new InsetsFrameProvider("bar", 0, WindowInsets.Type.navigationBars())
                        .setInsetsSize(line(0).above(BAR, true, 1))
                        .setInsetsSizeOverrides(ChatLine.without(BAR));
        LayoutParams now = new LayoutParams();
        now.providedInsets = new InsetsFrameProvider[] {bar};
        LayoutParams last = new LayoutParams();
        check(last.copyFrom(now) != 0);

        bar.setInsetsSize(line(50).above(BAR, true, 1));
        check(last.copyFrom(now) == 0);
        check(new LayoutParams().copyFrom(now) != 0);
    }

    /** What the assistant said last. */
    private static ChatLine line(int height) throws Exception {
        var last = ChatLine.class.getDeclaredField("sHeightDp");
        last.setAccessible(true);
        last.setInt(null, height);
        return new ChatLine(null, null, null, null);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
