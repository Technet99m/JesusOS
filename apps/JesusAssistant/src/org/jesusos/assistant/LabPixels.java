package org.jesusos.assistant;

/**
 * Finds the lab's synthetic five-color panel in opaque ARGB pixels. Every comparison is exact, so
 * the only thing a result can carry is the order of five fixed colors.
 */
final class LabPixels {
    static final int WIDTH = 150;
    static final int HEIGHT = 60;
    static final int COLUMNS = 5;
    static final int RGB_BYTES = WIDTH * HEIGHT * 3;

    static final int MAX_SIDE = 8_192;
    static final int MAX_PIXELS = 1 << 24;

    private static final int COLUMN = WIDTH / COLUMNS;
    private static final int WHITE = 0xFFFFFFFF;

    /** Copies {@code count} ARGB pixels of row {@code y}, starting at {@code x}, to index 0. */
    interface Source {
        void read(int x, int y, int count, int[] out);
    }

    private LabPixels() {}

    // The display compositor can dither even solid WebView fills. Snap endpoint channels
    // before testing the screenshot. Never relax alpha, picker input or the outgoing RGB check.
    static Source display(Source source) {
        return (x, y, count, out) -> {
            source.read(x, y, count, out);
            for (int i = 0; i < count; i++) {
                int pixel = out[i];
                out[i] =
                        (pixel & 0xff000000)
                                | endpoint(pixel >> 16) << 16
                                | endpoint(pixel >> 8) << 8
                                | endpoint(pixel);
            }
        };
    }

    private static int endpoint(int channel) {
        channel &= 255;
        return channel <= 8 ? 0 : channel >= 247 ? 255 : channel;
    }

    static boolean supported(int width, int height) {
        return width >= WIDTH
                && height >= HEIGHT
                && width <= MAX_SIDE
                && height <= MAX_SIDE
                && (long) width * height <= MAX_PIXELS;
    }

    /**
     * Samples the only panel in the image down to {@link #WIDTH} by {@link #HEIGHT}. Returns null
     * if there is no exact panel, or more than one.
     */
    static int[] crop(Source source, int width, int height) {
        if (source == null || !supported(width, height)) return null;
        int[] above = new int[width];
        int[] row = new int[width];
        int[] scratch = new int[width];
        int[] edges = new int[COLUMNS + 1];
        int[] found = null;
        int top = 0;
        int rows = 0;
        for (int y = 0; y < height; y++) {
            source.read(0, y, width, row);
            for (int x = 0; x < width; ) {
                if (color(row[x]) < 0) {
                    x++;
                    continue;
                }
                int end = columns(row, x, width, edges);
                if (end > 0
                        && bordered(row, x, end, width)
                        && (y == 0 || white(above, Math.max(0, x - 1), Math.min(width, end + 1)))) {
                    int tall = measure(source, row, scratch, x, end, y, width, height);
                    if (tall > 0) {
                        if (found != null) return null;
                        found = edges.clone();
                        top = y;
                        rows = tall;
                    }
                }
                // Skip the whole colored run, so each row is scanned once.
                while (x < width && color(row[x]) >= 0) x++;
            }
            int[] swap = above;
            above = row;
            row = swap;
        }
        return found == null ? null : sample(source, found, top, rows);
    }

    /** Packs a validated panel as row-major RGB, or returns null if any pixel is unexpected. */
    static byte[] rgb(int[] pixels) {
        if (!valid(pixels)) return null;
        byte[] bytes = new byte[RGB_BYTES];
        int at = 0;
        for (int pixel : pixels) {
            bytes[at++] = (byte) (pixel >> 16);
            bytes[at++] = (byte) (pixel >> 8);
            bytes[at++] = (byte) pixel;
        }
        return bytes;
    }

    /** Whether these are exactly five solid, opaque columns, each a different panel color. */
    static boolean valid(int[] pixels) {
        if (pixels == null || pixels.length != WIDTH * HEIGHT) return false;
        int seen = 0;
        for (int column = 0; column < COLUMNS; column++) {
            int color = color(pixels[column * COLUMN]);
            if (color < 0) return false;
            seen |= 1 << color;
        }
        if (seen != (1 << COLUMNS) - 1) return false;
        for (int i = 0; i < pixels.length; i++) {
            if (pixels[i] != pixels[i % WIDTH / COLUMN * COLUMN]) return false;
        }
        return true;
    }

    private static int color(int pixel) {
        switch (pixel) {
            case 0xFFFF0000:
                return 0;
            case 0xFF0000FF:
                return 1;
            case 0xFF00FF00:
                return 2;
            case 0xFFFFFF00:
                return 3;
            case 0xFFFF00FF:
                return 4;
            default:
                return -1;
        }
    }

    /**
     * Fills in the edges of five adjacent colors starting at {@code start}. Returns the end, or -1
     * unless each color appears once and each edge is within a pixel of an equal split.
     */
    private static int columns(int[] row, int start, int width, int[] edges) {
        int seen = 0;
        int x = start;
        for (int column = 0; column < COLUMNS; column++) {
            int color = x < width ? color(row[x]) : -1;
            if (color < 0 || (seen & 1 << color) != 0) return -1;
            seen |= 1 << color;
            edges[column] = x;
            int pixel = row[x];
            while (x < width && row[x] == pixel) x++;
        }
        edges[COLUMNS] = x;
        int wide = x - start;
        if (wide < WIDTH) return -1;
        for (int column = 1; column < COLUMNS; column++) {
            if (Math.abs(COLUMNS * (edges[column] - start) - column * wide) > COLUMNS) return -1;
        }
        return x;
    }

    /** Returns the panel's height, or -1 unless it is solid, 5:2 and ends at white or the image. */
    private static int measure(
            Source source,
            int[] first,
            int[] scratch,
            int start,
            int end,
            int top,
            int width,
            int height) {
        int wide = end - start;
        int left = Math.max(0, start - 1);
        int right = Math.min(width, end + 1);
        int tall = 1;
        for (int y = top + 1; y < height; y++) {
            source.read(left, y, right - left, scratch);
            boolean same = true;
            for (int x = left; same && x < right; x++) same = scratch[x - left] == first[x];
            if (!same) {
                if (!white(scratch, 0, right - left)) return -1;
                break;
            }
            tall++;
            if (5 * tall - 2 * wide > 6) return -1;
        }
        // Rounding moves each side by less than a pixel, so 5 * tall - 2 * wide stays below 7.
        return tall >= HEIGHT && Math.abs(5 * tall - 2 * wide) <= 6 ? tall : -1;
    }

    private static int[] sample(Source source, int[] edges, int top, int rows) {
        int start = edges[0];
        int wide = edges[COLUMNS] - start;
        int[] row = new int[wide];
        int[] pixels = new int[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            source.read(start, top + (2 * y + 1) * rows / (2 * HEIGHT), wide, row);
            for (int x = 0; x < WIDTH; x++) {
                // Sample within each measured column, so a rounded edge can't shift a color.
                int from = edges[x / COLUMN] - start;
                int size = edges[x / COLUMN + 1] - start - from;
                pixels[y * WIDTH + x] = row[from + (2 * (x % COLUMN) + 1) * size / (2 * COLUMN)];
            }
        }
        // The source may have changed since it was measured.
        return valid(pixels) ? pixels : null;
    }

    private static boolean bordered(int[] row, int start, int end, int width) {
        return (start == 0 || row[start - 1] == WHITE) && (end == width || row[end] == WHITE);
    }

    private static boolean white(int[] row, int from, int to) {
        for (int x = from; x < to; x++) {
            if (row[x] != WHITE) return false;
        }
        return true;
    }
}
