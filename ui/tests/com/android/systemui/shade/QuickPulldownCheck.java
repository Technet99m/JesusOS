/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shade;

/** Exercise the policy from the SystemUI patch without a running Android framework. */
public final class QuickPulldownCheck {
    public static void main(String[] args) {
        for (int width : new int[] {720, 1280, 1081, 1440, 3168}) {
            float middle = width / 2f;
            check(width, 0, 2);
            check(width, Math.nextDown(middle), 2);
            check(width, middle, 1);
            check(width, Math.nextUp(middle), 1);
            check(width, width - 1, 1);
            check(width, width, 0);
            check(width, -1, 0);
            check(width, Float.NaN, 0);
        }
        check(0, 0, 0);
        System.out.println("Quick pulldown halves and overrides passed");
    }

    private static void check(int width, float x, int expected) {
        for (int side : new int[] {0, 1, 2, 3, -1}) {
            if (QuickPulldown.matches(side, x, width) != (side != 0 && side == expected)) {
                throw new AssertionError("side=" + side + " x=" + x + " width=" + width);
            }
        }
    }
}
