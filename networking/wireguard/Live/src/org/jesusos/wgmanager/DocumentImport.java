package org.jesusos.wgmanager;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.CancellationSignal;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

final class DocumentImport {
    private DocumentImport() {}

    static String read(
            ContentResolver resolver, Uri uri, boolean image, CancellationSignal cancel) {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return null;
        try (AssetFileDescriptor file = resolver.openAssetFileDescriptor(uri, "r", cancel)) {
            if (file == null
                    || file.getLength()
                            > (image ? ImportSource.IMAGE_LIMIT : ImportSource.FILE_LIMIT))
                return null;
            InputStream input = file.createInputStream();
            // A provider may be streaming from a pipe. Close it when the activity leaves.
            cancel.setOnCancelListener(
                    () -> {
                        try {
                            input.close();
                        } catch (IOException ignored) {
                        }
                    });
            try {
                cancel.throwIfCanceled();
                return image ? image(input) : ImportSource.file(input);
            } finally {
                cancel.setOnCancelListener(null);
                input.close();
            }
        } catch (IOException | RuntimeException failure) {
            // Do not log URIs, provider errors, or parser input.
            return null;
        }
    }

    private static String image(InputStream input) throws IOException {
        byte[] bytes = new byte[ImportSource.IMAGE_LIMIT];
        try {
            int n = ImportSource.read(input, bytes);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, n, options);
            int size = Math.max(options.outWidth, options.outHeight);
            if (Math.min(options.outWidth, options.outHeight) < 21 || size > 16384) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (size / options.inSampleSize > 1600) options.inSampleSize *= 2;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, n, options);
            if (bitmap == null) return null;
            try {
                int width = bitmap.getWidth(), height = bitmap.getHeight();
                if (width > 1601 || height > 1601) return null;
                int[] pixels = new int[width * height];
                try {
                    bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
                    return ImportSource.image(pixels, width, height);
                } finally {
                    Arrays.fill(pixels, 0);
                }
            } finally {
                bitmap.recycle();
            }
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
