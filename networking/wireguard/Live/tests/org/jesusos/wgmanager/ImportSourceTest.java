package org.jesusos.wgmanager;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

public final class ImportSourceTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected import result");
    }

    private static void reject(byte[] bytes) throws IOException {
        try {
            ImportSource.file(new ByteArrayInputStream(bytes));
            throw new AssertionError("Accepted malformed file");
        } catch (IOException expected) {
            check(expected.getMessage() == null || !expected.getMessage().contains("PrivateKey"));
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        String text =
                "[Interface]\nPrivateKey = "
                        + Base64.getEncoder().encodeToString(secret)
                        + "\nAddress = 10.1.1.1/32\n";
        byte[] bytes = ("\ufeff" + text).getBytes(StandardCharsets.UTF_8);
        check(
                text.equals(
                        ImportSource.file(
                                new ByteArrayInputStream(bytes) {
                                    @Override
                                    public int read(byte[] data, int start, int length) {
                                        return super.read(data, start, Math.min(3, length));
                                    }
                                })));
        check(
                ImportSource.file(new ByteArrayInputStream(new byte[ImportSource.FILE_LIMIT]))
                                .length()
                        == ImportSource.FILE_LIMIT);
        reject(new byte[0]);
        reject(new byte[] {(byte) 0xff});
        reject(new byte[ImportSource.FILE_LIMIT + 1]);

        int width = 512;
        BitMatrix qr = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, width);
        int[] rgb = new int[width * width];
        byte[] y = new byte[rgb.length];
        check(ImportSource.image(rgb, width, width) == null);
        check(ImportSource.camera(y, width, width) == null);
        for (int row = 0; row < width; row++)
            for (int col = 0; col < width; col++) {
                boolean black = qr.get(col, row);
                rgb[row * width + col] = black ? 0xff000000 : 0xffffffff;
                // Sensor data can arrive rotated.
                y[col * width + width - 1 - row] = (byte) (black ? 16 : 235);
            }
        check(text.equals(ImportSource.image(rgb, width, width)));
        check(text.equals(ImportSource.camera(y, width, width)));
        System.out.println("Bounded file and offline QR imports passed");
    }
}
