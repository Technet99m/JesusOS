package org.jesusos.assistant.demo;

import android.graphics.Bitmap;

/** Recreates the approved panel from its reported order. No screenshot or photo is loaded. */
final class VisualOutbox {
    private static final int[] BARS = {0xffff0000, 0xffffff00, 0xffff00ff, 0xff00ff00, 0xff0000ff};

    private VisualOutbox() {}

    static Bitmap sample() {
        int[] rgb = new int[150 * 60];
        for (int i = 0; i < rgb.length; i++) rgb[i] = BARS[i % 150 / 30];
        return Bitmap.createBitmap(rgb, 150, 60, Bitmap.Config.ARGB_8888);
    }

    static String submit(Bitmap image, String source) {
        return source.isEmpty() ? "hidden" : "browser";
    }

    static String status(String id) {
        return "completed";
    }

    static String reply(String id) {
        String origin = "browser".equals(id) ? "Browser (org.lineageos.jelly): " : "";
        return origin + "red,yellow,magenta,green,blue";
    }

    static String link(String id) {
        return "";
    }
}
