package org.jesusos.phoneagent;

public final class GestureFrameTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        int[] pixels = new int[200 * 100];
        GestureFrame before = new GestureFrame(200, 100, pixels.clone());
        pixels[50 * 200 + 100] = 1;
        GestureFrame after = new GestureFrame(200, 100, pixels.clone());
        check(before.matches(after, 0, 500, 0, 500));
        check(!before.matches(after, 500, 500, 500, 500));
        check(!before.matches(after, 1000, 1000, 0, 0));
        check(!before.matches(after, 0, 0, 1000, 1000));
        check(!before.matches(after, -1, 0, 0, 0));
        check(!before.matches(new GestureFrame(100, 200, pixels), 0, 0, 0, 0));
        pixels[pixels.length - 1] = 2;
        check(!after.matches(new GestureFrame(200, 100, pixels), 1000, 1000, 1000, 1000));
        System.out.println("Gesture frame checks passed");
    }
}
