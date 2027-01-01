/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.imageio.ImageIO;

/**
 * Draws the default wallpaper and the boot animation from code, so neither is a binary nobody can
 * change. Usage: java ui/tools/Art.java ui/vendor
 */
final class Art {
    // Rosé Pine
    static final Color BASE = new Color(0x191724), ROSE = new Color(0xEBBCBA),
            IRIS = new Color(0xC4A7E7), TEXT = new Color(0xE0DEF4);

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        Path vendor = Path.of(args[0]);
        if (args.length == 2) {
            recovery(vendor, Path.of(args[1]));
            return;
        }
        // Phones get their own aspect ratio: a square would be panned with the home screen pages,
        // and with a single page that pushes the sun off to one side. Tablets keep the square.
        Path res = vendor.resolve("overlay/frameworks/base/core/res/res");
        Map<String, int[]> sizes = Map.of("nodpi", new int[] {720, 1600},
                "hdpi", new int[] {720, 1600}, "xhdpi", new int[] {900, 2000},
                "xxhdpi", new int[] {1080, 2400}, "xxxhdpi", new int[] {1440, 3200},
                "sw600dp-nodpi", new int[] {1920, 1920}, "sw720dp-nodpi", new int[] {1920, 1920});
        for (var entry : sizes.entrySet()) {
            Path file = res.resolve("drawable-" + entry.getKey()).resolve("default_wallpaper.png");
            Files.createDirectories(file.getParent());
            int[] size = entry.getValue();
            ImageIO.write(wallpaper(size[0], size[1]), "png", file.toFile());
        }
        bootAnimation(vendor);
    }

    // Recovery loads RGB bitmaps by name and uses their size for touch hit testing.
    static void recovery(Path vendor, Path output) throws Exception {
        Font font =
                Font.createFont(
                        Font.TRUETYPE_FONT, vendor.resolve("fonts/JetBrainsMono.ttf").toFile());
        var widths = Map.of("mdpi", 256, "hdpi", 384, "xhdpi", 512, "xxhdpi", 768, "xxxhdpi", 1024);
        for (var density : widths.entrySet()) {
            int width = density.getValue();
            Path dir =
                    Files.createDirectories(output.resolve("res-" + density.getKey() + "/images"));
            for (String name : new String[] {"logo_image", "logo_image_switch", "fastbootd"}) {
                boolean fastboot = name.equals("fastbootd");
                Color accent = fastboot ? new Color(0xFFB454) : IRIS;
                var image = new BufferedImage(width, width * 5 / 8, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = canvas(image);
                g.scale(width / 256.0, width / 256.0);
                g.setStroke(new BasicStroke(2));
                g.setColor(accent);
                g.drawRoundRect(1, 44, 254, 72, 18, 18);
                if (!name.equals("logo_image")) {
                    for (int x : new int[] {37, 219}) {
                        boolean active = (x == 219) == fastboot;
                        g.setColor(active ? accent : TEXT);
                        g.drawRoundRect(x - 14, 66, 28, 28, 8, 8);
                        if (active) g.fillOval(x - 2, 101, 4, 4);
                        centered(g, font.deriveFont(15f), x == 37 ? "R" : "F", x, 86);
                    }
                }
                g.setColor(TEXT);
                centered(g, font.deriveFont(24f), "JesusOS", 128, 88);
                g.setColor(accent);
                centered(g, font.deriveFont(15f), fastboot ? "FASTBOOTD" : "RECOVERY", 128, 142);
                g.dispose();
                ImageIO.write(image, "png", dir.resolve(name + ".png").toFile());
            }
        }
    }

    static void centered(Graphics2D g, Font font, String value, int x, int y) {
        g.setFont(font);
        g.drawString(value, x - g.getFontMetrics().stringWidth(value) / 2, y);
    }

    static Graphics2D canvas(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        return g;
    }

    static Color mix(Color a, Color b, double t) {
        return new Color((int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }

    /**
     * A low sun behind pine ridges in flat colour. The scene is a square and narrower images show
     * its middle, so the sun stays centred, under the home screen summary and above the dock.
     */
    static BufferedImage wallpaper(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        g.translate((width - height) / 2.0, 0);
        g.scale(height, height);
        g.setColor(BASE);
        g.fill(new Rectangle2D.Double(0, 0, 1, 1));
        double x = .5, y = .605;
        for (int ring = 3; ring >= 1; ring--) {
            g.setColor(mix(BASE, ROSE, .015 + .028 * (3 - ring)));
            double r = .085 + ring * .05;
            g.fill(new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r));
        }
        g.setColor(ROSE);
        g.fill(new Ellipse2D.Double(x - .085, y - .085, .17, .17));

        Color[] ridge = {new Color(0x4A4163), new Color(0x393353), new Color(0x2A2740),
                new Color(0x1D1B2B), new Color(0x13111C)};
        double[] level = {.665, .712, .765, .83, .905};
        double[] rise = {.030, .034, .034, .030, .022};
        for (int i = 0; i < ridge.length; i++) {
            Random random = new Random(41 + i * 7L);
            double[] phase = random.doubles(4, 0, 2 * Math.PI).toArray();
            g.setColor(ridge[i]);
            Path2D.Double line = new Path2D.Double();
            line.moveTo(0, 1);
            for (int step = 0; step <= 400; step++) {
                double at = step / 400.0;
                line.lineTo(at, top(at, level[i], rise[i], phase));
            }
            line.lineTo(1, 1);
            line.closePath();
            g.fill(line);
            if (i == 0) continue;
            double scale = .010 + i * .0085;
            for (double at = -.02; at < 1.02; at += scale * (.28 + random.nextDouble() * .75)) {
                double tall = scale * (.95 + random.nextDouble() * 1.15);
                pine(g, at, top(at, level[i], rise[i], phase) + scale * .25, tall);
            }
        }
        g.dispose();
        return image;
    }

    static double top(double at, double level, double height, double[] phase) {
        return level - height * (.55 * Math.sin(5.1 * at + phase[0])
                + .28 * Math.sin(11.7 * at + phase[1]) + .12 * Math.sin(27 * at + phase[2])
                + .05 * Math.sin(61 * at + phase[3]));
    }

    static void pine(Graphics2D g, double x, double ground, double tall) {
        Path2D.Double tree = new Path2D.Double();
        for (int tier = 0; tier < 4; tier++) {
            double tip = ground - tall * (1 - tier * .2);
            double foot = tip + tall * (.3 + tier * .035);
            double half = tall * (.085 + tier * .05);
            tree.moveTo(x, tip);
            tree.lineTo(x + half, foot);
            tree.lineTo(x - half, foot);
            tree.closePath();
        }
        tree.setWindingRule(Path2D.WIND_NON_ZERO);
        g.fill(tree);
        g.fill(new Rectangle2D.Double(x - tall * .02, ground - tall * .2, tall * .04, tall * .3));
    }

    // Android centres the frames without scaling them, so these are pixels of a 1080 wide screen.
    static final int WIDTH = 1080, HEIGHT = 1000, TOP = 24, PITCH = 66, COLUMNS = 8, ROWS = 12;

    /**
     * The cross fills from the bottom, one square a frame, then stays full. It is decoration and
     * says nothing about progress. Both parts are of type p, so they stop as soon as Android is up.
     */
    static void bootAnimation(Path vendor) throws Exception {
        Font font = Font.createFont(Font.TRUETYPE_FONT,
                vendor.resolve("fonts/JetBrainsMono.ttf").toFile()).deriveFont(79f);
        java.util.List<int[]> cross = cross();
        try (ZipOutputStream zip = new ZipOutputStream(
                Files.newOutputStream(vendor.resolve("bootanimation.zip")))) {
            // The bootanimation service maps frames directly and needs them uncompressed.
            zip.setMethod(ZipOutputStream.STORED);
            // Only whole frame rates work. 9 a second is 111 ms a square.
            entry(zip, "desc.txt", (WIDTH + " " + HEIGHT + " 9\np 1 0 part0 #191724\n"
                    + "p 0 0 part1 #191724\n").getBytes(StandardCharsets.US_ASCII));
            for (int filled = 0; filled < cross.size(); filled++) {
                entry(zip, String.format("part0/%03d.png", filled), frame(font, cross, filled));
            }
            entry(zip, "part1/000.png", frame(font, cross, cross.size()));
        }
    }

    /** Column and row of each square in the order they fill: bottom row first, left to right. */
    static java.util.List<int[]> cross() {
        java.util.List<int[]> out = new ArrayList<>();
        for (int y = ROWS - 1; y >= 0; y--) {
            for (int x = 0; x < COLUMNS; x++) {
                if (x == 3 || x == 4 || y == 3 || y == 4) out.add(new int[] {x, y});
            }
        }
        return out;
    }

    static byte[] frame(Font font, java.util.List<int[]> cross, int filled) throws Exception {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        g.setColor(BASE);
        g.fillRect(0, 0, WIDTH, HEIGHT);
        // The same square, gap and outline as CrossView in ui/design.
        int side = 54, left = (WIDTH - (COLUMNS - 1) * PITCH - side) / 2, n = 0;
        float stroke = side / 12f;
        g.setColor(IRIS);
        g.setStroke(new BasicStroke(stroke, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        for (int[] at : cross) {
            int x = left + at[0] * PITCH, y = TOP + at[1] * PITCH;
            if (n++ < filled) {
                g.fillRect(x, y, side, side);
            } else {
                g.draw(new Rectangle2D.Double(x + stroke / 2, y + stroke / 2,
                        side - stroke, side - stroke));
            }
        }
        // Java cannot pick the bold weight of a variable font, and its own bold is too wide. This
        // outline gives the strokes their bold width and keeps the spacing.
        Shape name = font.createGlyphVector(g.getFontRenderContext(), "jesus os").getOutline();
        Rectangle2D bounds = name.getBounds2D();
        g.translate(WIDTH / 2.0 - bounds.getCenterX(), TOP + ROWS * PITCH + 144);
        g.setColor(TEXT);
        g.setStroke(new BasicStroke(font.getSize2D() * .028f, BasicStroke.CAP_BUTT,
                BasicStroke.JOIN_MITER));
        g.fill(name);
        g.draw(name);
        g.dispose();
        var bytes = new java.io.ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    static void entry(ZipOutputStream zip, String name, byte[] data) throws Exception {
        ZipEntry entry = new ZipEntry(name);
        CRC32 crc = new CRC32();
        crc.update(data);
        entry.setSize(data.length);
        entry.setCompressedSize(data.length);
        entry.setCrc(crc.getValue());
        entry.setTimeLocal(java.time.LocalDateTime.of(2009, 1, 1, 0, 0));
        zip.putNextEntry(entry);
        zip.write(data);
        zip.closeEntry();
    }
}
