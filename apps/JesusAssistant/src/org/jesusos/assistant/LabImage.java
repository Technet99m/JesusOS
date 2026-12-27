package org.jesusos.assistant;

import android.graphics.Bitmap;

/**
 * Reduces a screenshot or selected photo to the lab's synthetic panel. Anything else in the image
 * is dropped, and an image without exactly one panel gives null. Nothing here logs or saves.
 */
final class LabImage {
    private LabImage() {}

    /** Returns a new 150 by 60 bitmap sampled from the panel in {@code raw}, or null. */
    static Bitmap crop(Bitmap raw, boolean screenshot) {
        Bitmap readable = null;
        try {
            if (raw == null || !LabPixels.supported(raw.getWidth(), raw.getHeight())) return null;
            readable = readable(raw);
            if (readable == null) return null;
            Bitmap image = readable;
            LabPixels.Source rows =
                    (x, y, count, out) -> image.getPixels(out, 0, count, x, y, count, 1);
            int[] pixels =
                    LabPixels.crop(
                            screenshot ? LabPixels.display(rows) : rows,
                            image.getWidth(),
                            image.getHeight());
            if (pixels == null) return null;
            // Built from pixels alone, so no gain map, color space or density is carried over.
            Bitmap panel =
                    Bitmap.createBitmap(
                            pixels, LabPixels.WIDTH, LabPixels.HEIGHT, Bitmap.Config.ARGB_8888);
            panel.setDensity(Bitmap.DENSITY_NONE);
            panel.setHasAlpha(false);
            return panel;
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        } finally {
            if (readable != null && readable != raw) readable.recycle();
        }
    }

    /** Checks a cropped panel again and returns its 27,000 RGB bytes, or null. */
    static byte[] rgb(Bitmap image) {
        Bitmap readable = null;
        try {
            if (image == null
                    || image.getWidth() != LabPixels.WIDTH
                    || image.getHeight() != LabPixels.HEIGHT) {
                return null;
            }
            readable = readable(image);
            if (readable == null) return null;
            // Check and pack the same copy, so a later change to the bitmap can't get through.
            int[] pixels = new int[LabPixels.WIDTH * LabPixels.HEIGHT];
            readable.getPixels(pixels, 0, LabPixels.WIDTH, 0, 0, LabPixels.WIDTH, LabPixels.HEIGHT);
            return LabPixels.rgb(pixels);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        } finally {
            if (readable != null && readable != image) readable.recycle();
        }
    }

    /** Screenshots are often hardware bitmaps, whose pixels can only be read from a copy. */
    private static Bitmap readable(Bitmap image) {
        if (image.isRecycled()) return null;
        Bitmap.Config config = image.getConfig();
        if (config == Bitmap.Config.ARGB_8888) return image;
        return config == Bitmap.Config.HARDWARE ? image.copy(Bitmap.Config.ARGB_8888, false) : null;
    }
}
