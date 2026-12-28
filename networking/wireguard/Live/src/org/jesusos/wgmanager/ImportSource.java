package org.jesusos.wgmanager;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.ResultMetadataType;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

/** Untrusted input. Only ManagerSession can validate and stage a review. */
final class ImportSource {
    static final int FILE_LIMIT = 64 * 1024;
    static final int IMAGE_LIMIT = 8 * 1024 * 1024;

    private ImportSource() {}

    // A provider need not report a size or return a full buffer. Read to EOF
    // and reject extra bytes rather than validating a truncated configuration.
    static int read(InputStream input, byte[] buffer) throws IOException {
        int n = 0;
        while (n < buffer.length) {
            int count = input.read(buffer, n, buffer.length - n);
            if (count < 0) break;
            if (count == 0) throw new IOException();
            n += count;
        }
        if (n == 0 || (n == buffer.length && input.read() != -1)) throw new IOException();
        return n;
    }

    static String file(InputStream input) throws IOException {
        byte[] data = new byte[FILE_LIMIT];
        try {
            int n = read(input, data);
            int offset =
                    n >= 3
                                    && data[0] == (byte) 0xef
                                    && data[1] == (byte) 0xbb
                                    && data[2] == (byte) 0xbf
                            ? 3
                            : 0;
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(data, offset, n - offset))
                    .toString();
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    static String image(int[] pixels, int width, int height) {
        return decode(new RGBLuminanceSource(width, height, pixels));
    }

    static String camera(byte[] y, int width, int height) {
        return decode(new PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false));
    }

    private static String decode(LuminanceSource source) {
        try {
            Result result =
                    new QRCodeReader()
                            .decode(
                                    new BinaryBitmap(new HybridBinarizer(source)),
                                    Collections.singletonMap(
                                            DecodeHintType.TRY_HARDER, Boolean.TRUE));
            // A single fragment is not a complete profile.
            if (result.getResultMetadata() != null
                    && result.getResultMetadata()
                            .containsKey(ResultMetadataType.STRUCTURED_APPEND_SEQUENCE))
                return null;
            return result.getText();
        } catch (ReaderException | RuntimeException unreadable) {
            return null;
        }
    }
}
