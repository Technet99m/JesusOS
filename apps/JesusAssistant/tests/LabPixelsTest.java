package org.jesusos.assistant;

import java.util.Arrays;

public final class LabPixelsTest {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int PRIVATE = 0xFF123456;
    private static final int[] COLORS = {
        0xFFFF0000, 0xFF0000FF, 0xFF00FF00, 0xFFFFFF00, 0xFFFF00FF
    };

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static final class Image {
        final int width;
        final int height;
        final int[] pixels;

        Image(int width, int height) {
            this.width = width;
            this.height = height;
            pixels = new int[width * height];
            Arrays.fill(pixels, WHITE);
        }

        Image fill(int left, int top, int right, int bottom, int color) {
            for (int y = top; y < Math.min(bottom, height); y++) {
                Arrays.fill(pixels, y * width + left, y * width + right, color);
            }
            return this;
        }

        /** Draws the panel as a browser does, rounding each edge to a device pixel. */
        Image panel(double left, double top, double scale, int[] colors) {
            for (int i = 0; i < colors.length; i++) {
                fill(
                        (int) Math.round(left + 60 * i * scale),
                        (int) Math.round(top),
                        (int) Math.round(left + 60 * (i + 1) * scale),
                        (int) Math.round(top + 120 * scale),
                        colors[i]);
            }
            return this;
        }

        int[] crop() {
            return LabPixels.crop(
                    (x, y, count, out) -> System.arraycopy(pixels, y * width + x, out, 0, count),
                    width,
                    height);
        }
    }

    private static Image screen() {
        return new Image(400, 300).panel(20, 30, 1, COLORS);
    }

    private static void matches(int[] pixels, int[] colors) {
        check(pixels != null && pixels.length == 9_000);
        for (int i = 0; i < pixels.length; i++) check(pixels[i] == colors[i % 150 / 30]);
        byte[] bytes = LabPixels.rgb(pixels);
        check(bytes != null && bytes.length == 27_000);
        for (int i = 0; i < bytes.length; i++) {
            check(bytes[i] == (byte) (pixels[i / 3] >> (16 - 8 * (i % 3))));
        }
    }

    private static void acceptsEveryOrder(int[] colors, int from) {
        if (from == colors.length) {
            matches(new Image(340, 160).panel(20, 20, 1, colors).crop(), colors);
            return;
        }
        for (int i = from; i < colors.length; i++) {
            int[] next = colors.clone();
            next[from] = colors[i];
            next[i] = colors[from];
            acceptsEveryOrder(next, from + 1);
        }
    }

    private static void acceptsScalesAndPositions() {
        for (double scale : new double[] {0.5, 0.75, 1, 1.1, 1.5, 2, 2.625, 2.75, 3, 3.5}) {
            for (double offset = 0; offset < 3; offset += 0.37) {
                int width = (int) (300 * scale) + 10;
                int height = (int) (120 * scale) + 10;
                int[] crop = new Image(width, height).panel(offset, offset, scale, COLORS).crop();
                // Rounding down can leave half scale a pixel short of the output size.
                if (scale > 0.5 || offset == 0) matches(crop, COLORS);
            }
            int width = (int) Math.round(300 * scale);
            int height = (int) Math.round(120 * scale);
            matches(new Image(width, height).panel(0, 0, scale, COLORS).crop(), COLORS);
        }
        // Other content is allowed, but never reaches the result.
        matches(screen().fill(0, 0, 400, 20, PRIVATE).crop(), COLORS);
        matches(screen().fill(0, 200, 400, 300, COLORS[0]).crop(), COLORS);
        // The output is itself a panel.
        Image again = new Image(150, 60);
        System.arraycopy(screen().crop(), 0, again.pixels, 0, again.pixels.length);
        matches(again.crop(), COLORS);
    }

    private static void rejectsAnythingElse() {
        check(LabPixels.crop(null, 300, 120) == null);
        check(new Image(400, 300).crop() == null);
        check(new Image(400, 300).fill(0, 0, 400, 300, 0).crop() == null);
        check(new Image(400, 300).fill(0, 0, 400, 300, PRIVATE).crop() == null);
        // One wrong pixel inside, at a corner, on a seam or in the border.
        int[][] places = {{150, 90}, {20, 30}, {319, 149}, {80, 100}, {19, 60}, {60, 150}};
        for (int[] at : places) {
            check(screen().fill(at[0], at[1], at[0] + 1, at[1] + 1, PRIVATE).crop() == null);
            check(screen().fill(at[0], at[1], at[0] + 1, at[1] + 1, 0xFFFE0000).crop() == null);
            check(screen().fill(at[0], at[1], at[0] + 1, at[1] + 1, 0x7FFF0000).crop() == null);
        }
        int[] repeated = COLORS.clone();
        repeated[4] = COLORS[0];
        check(new Image(400, 300).panel(20, 30, 1, repeated).crop() == null);
        check(new Image(400, 300).panel(20, 30, 1, Arrays.copyOf(COLORS, 4)).crop() == null);
        // Clipped, stretched, gapped, unevenly split and too small.
        check(new Image(400, 100).panel(20, 0, 1, COLORS).crop() == null);
        check(screen().fill(20, 146, 320, 150, WHITE).crop() == null);
        check(screen().fill(20, 30, 23, 150, WHITE).crop() == null);
        check(screen().fill(79, 30, 81, 150, WHITE).crop() == null);
        check(screen().fill(80, 30, 82, 150, COLORS[0]).crop() == null);
        check(new Image(400, 300).panel(20, 30, 0.4, COLORS).crop() == null);
        // Two panels are ambiguous.
        Image two = new Image(400, 300).panel(20, 10, 1, COLORS).panel(20, 150, 1, COLORS);
        check(two.crop() == null);
    }

    private static void rejectsUnsupportedSizesUnread() {
        LabPixels.Source unread =
                (x, y, count, out) -> {
                    throw new AssertionError();
                };
        int[][] sizes = {
            {0, 0}, {-1, 60}, {149, 60}, {150, 59}, {8_193, 60}, {150, 8_193}, {4_097, 4_096}
        };
        for (int[] size : sizes) check(LabPixels.crop(unread, size[0], size[1]) == null);
        check(LabPixels.supported(4_096, 4_096) && LabPixels.supported(8_192, 2_048));
    }

    private static void rejectsASourceThatChanges() {
        Image image = screen();
        int[] reads = {0};
        int[] crop =
                LabPixels.crop(
                        (x, y, count, out) -> {
                            // The scan and the measurement finish before sampling starts.
                            if (++reads[0] > 300 + 120) Arrays.fill(out, 0, count, PRIVATE);
                            else System.arraycopy(image.pixels, y * 400 + x, out, 0, count);
                        },
                        400,
                        300);
        check(reads[0] == 300 + 120 + 60 && crop == null);
    }

    private static void packsOnlyThePanel() {
        check(LabPixels.rgb(null) == null);
        check(LabPixels.rgb(new int[0]) == null);
        check(LabPixels.rgb(new int[8_999]) == null);
        check(LabPixels.rgb(new int[9_000]) == null);
        int[] panel = screen().crop();
        for (int i = 0; i < panel.length; i++) {
            int saved = panel[i];
            for (int bad : new int[] {PRIVATE, WHITE, saved ^ 1, saved & 0xFEFFFFFF}) {
                panel[i] = bad;
                check(LabPixels.rgb(panel) == null);
            }
            panel[i] = saved;
        }
        matches(panel, COLORS);
        for (int i = 0; i < panel.length; i++) panel[i] = COLORS[i % 150 / 30 % 4];
        check(LabPixels.rgb(panel) == null);
    }

    private static void normalizesOnlyDisplayRounding() {
        Image image = screen().fill(20, 30, 80, 150, 0xfff70801).fill(19, 30, 20, 150, 0xfff7faff);
        LabPixels.Source display =
                LabPixels.display(
                        (x, y, n, out) ->
                                System.arraycopy(image.pixels, y * image.width + x, out, 0, n));
        check(image.crop() == null);
        matches(LabPixels.crop(display, image.width, image.height), COLORS);
        for (int bad : new int[] {0xfff60000, 0xffff0900, 0xffff0009, 0xfeff0000, PRIVATE}) {
            image.fill(40, 50, 41, 51, bad);
            check(LabPixels.crop(display, image.width, image.height) == null);
        }
    }

    public static void main(String[] args) {
        normalizesOnlyDisplayRounding();
        acceptsEveryOrder(COLORS, 0);
        acceptsScalesAndPositions();
        rejectsAnythingElse();
        rejectsUnsupportedSizesUnread();
        rejectsASourceThatChanges();
        packsOnlyThePanel();
        System.out.println("LabPixelsTest passed");
    }
}
