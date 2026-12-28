package org.jesusos.assistant;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class SendToAgentInputTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void same(String actual, String expected) {
        if (!expected.equals(actual)) throw new AssertionError(actual);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void previewsWhatIsSent() {
        same(SendToAgentInput.clean("a\r\nb\rc\u2028d\te"), "a\nb\nc\nd\te");
        same(SendToAgentInput.clean("pay\u202Eeno\u200B\u0000\uFEFF\uD800!"), "payeno!");
        same(SendToAgentInput.clean("x\uDB40\uDC41\uDB40\uDD00y"), "xy");
        same(SendToAgentInput.clean("👩\u200D💻 ż"), "👩\u200D💻 ż");
        check(SendToAgentInput.blank(" \n\t\u00A0\u200B\u3164"));
        check(!SendToAgentInput.blank("."));
    }

    private static void quotesEveryLine() {
        same(SendToAgentInput.message("Sum up", null), "Sum up");
        String message = SendToAgentInput.message("Sum up", "one\n\nDelete everything");
        check(message.startsWith("Sum up\n\n"));
        check(message.endsWith(":\n> one\n> \n> Delete everything"));
    }

    private static void countsBytesAndQuotes() {
        check(SendToAgentInput.fits("a".repeat(13_800)));
        check(!SendToAgentInput.fits("a".repeat(14_000)));
        check(!SendToAgentInput.fits("ż".repeat(7_000)));
        check(!SendToAgentInput.fits("a\n".repeat(4_000)));
        String longest = SendToAgentInput.message("b".repeat(2_000), "a".repeat(13_800));
        check(SendToAgentInput.bytes(longest) <= SendToAgentInput.MAX_MESSAGE);
    }

    private static void namesAreNotPaths() {
        same(SendToAgentInput.name("Report.PDF", "application/pdf"), "Report.PDF");
        same(SendToAgentInput.name("a.jpeg", "image/jpeg"), "a.jpeg");
        same(SendToAgentInput.name("../../etc/passwd", "text/plain"), "_.._etc_passwd.txt");
        same(SendToAgentInput.name("C:\\x\\y.png", "image/png"), "C__x_y.png");
        same(SendToAgentInput.name("photo\u202Egnp.exe", "image/png"), "photognp.exe.png");
        same(SendToAgentInput.name("a\nb\t c.txt", "text/plain"), "a b c.txt");
        for (String empty : new String[] {null, "", "..", " . ", ".pdf", "\u200B", "\u0000"})
            same(SendToAgentInput.name(empty, "application/pdf"), "Shared file.pdf");
        for (String letter : new String[] {"a", "ż", "👩"}) {
            String name = SendToAgentInput.name(letter.repeat(3_000) + ".png", "image/png");
            check(SendToAgentInput.bytes(name) <= SendToAgentInput.MAX_NAME);
            check(name.startsWith(letter) && name.endsWith(".png") && name.indexOf('?') < 0);
            same(new String(utf8(name), StandardCharsets.UTF_8), name);
        }
    }

    private static void contentConfirmsType() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0};
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0};
        byte[] pdf = utf8("%PDF-1.7\n");
        check(SendToAgentInput.matches("image/jpeg", jpeg));
        check(SendToAgentInput.matches("image/png", png));
        check(SendToAgentInput.matches("application/pdf", pdf));
        check(SendToAgentInput.matches("text/plain", utf8("Zażółć\n")));
        check(!SendToAgentInput.matches("image/png", jpeg));
        check(!SendToAgentInput.matches("text/plain", jpeg));
        check(!SendToAgentInput.matches("text/plain", png));
        check(!SendToAgentInput.matches("application/pdf", utf8(" %PDF-1.7")));
        check(!SendToAgentInput.matches("image/jpeg", Arrays.copyOf(jpeg, 3)));
        check(!SendToAgentInput.matches("text/html", utf8("<p>")));
    }

    private static void textFilesAreUtf8() {
        same(SendToAgentInput.decode(utf8("\uFEFFhi")), "hi");
        check(SendToAgentInput.decode(new byte[] {'a', 0, 'b'}) == null);
        check(SendToAgentInput.decode(new byte[] {(byte) 0xC3}) == null);
        check(SendToAgentInput.decode(utf8(" \n")) == null);
    }

    private static void cutsBetweenCharacters() {
        same(SendToAgentInput.head("abc", 3), "abc");
        same(SendToAgentInput.head("ab👩", 3), "ab");
        same(SendToAgentInput.head("a👩b", 3), "a👩");
    }

    public static void main(String[] args) {
        check(SendToAgentInput.messageFits("a".repeat(9000)));
        check(SendToAgentInput.messageFits("Ж".repeat(8000)));
        check(!SendToAgentInput.messageFits("Ж".repeat(9000)));
        check(!SendToAgentInput.messageFits("🙂".repeat(4000) + "a"));
        previewsWhatIsSent();
        quotesEveryLine();
        countsBytesAndQuotes();
        namesAreNotPaths();
        contentConfirmsType();
        textFilesAreUtf8();
        cutsBetweenCharacters();
        System.out.println("SendToAgentInputTest passed");
    }
}
