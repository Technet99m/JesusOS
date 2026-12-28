package org.jesusos.phoneagent;

public final class InputTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(Fields.input("Hello 👩‍🚀\nПривіт\t世界"));
        check(Fields.input("") && Fields.input("  two  spaces  "));
        check(!Fields.input("test\u202Ehidden") && !Fields.input("\uD800"));
        check(Fields.draft(1, true, "Write here"));
        check(Fields.draft(1, false, "messageBody"));
        check(Fields.draft(0x41, false, ""));
        check(!Fields.draft(0x81, true, "Message"));
        check(!Fields.draft(1, true, "searchMessage"));
        check(!Fields.draft(1, false, "subject", "Draft"));
        check(!Fields.draft(0x31, true, "Mail subject"));
        check(!Fields.draft(1, false, "Unknown"));
        check(!Fields.draft(3, true, "Phone"));
        check(!Fields.draft(1, false, "org.example.message:id/name", "Name"));
        check(Fields.draft(1, false, "org.example.search:id/message"));
        check(!Fields.draft(1, true, "Search / Write a message"));
        check(!Fields.conversation("example:id/chat_message", "Unstable row"));
        check(!Fields.conversation("example:id/chat_count", "400"));
        check(!Fields.conversation("", "Maya Reed"));
        check(!Fields.conversation("", "Today"));
        check(!Fields.conversation("example:id/date", "Сьогодні"));
        check(!Fields.conversation("example:id/chatTitle", "Today"));
        check(Fields.conversation("example:id/to", "To: Maya Reed"));
        check(Fields.conversation("example:id/chatTitle", "Test Group"));
        check(!Fields.conversation("org.chat.app:id/label", "Name"));
        check(!Fields.conversation("", "Send"));
        check(!Fields.conversation("", "Back"));
        check(!Fields.visible("  \u200c\u200d\n"));
        check(Fields.visible("👩‍🚀"));
        String value = "a😀b";
        check(Fields.range(value, 1, 3) && Fields.range(value, 4, 4));
        check(!Fields.range(value, 2, 3) && !Fields.range(value, 1, 2));
        check(
                !Fields.range(value, -1, 1)
                        && !Fields.range(value, 3, 2)
                        && !Fields.range(value, 0, 5));
        String exact = "  \u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645\n\n 👩‍🚀\t ";
        check(Fields.editable(exact, 20_000).equals(exact));
        // Hidden characters stay visible as placeholders, so later offsets don't move.
        String hidden = "a\u202eb\r\uD800c" + new String(Character.toChars(0xe0041)) + "d";
        String shown = Fields.editable(hidden, 20_000);
        check(shown.equals("a\ufffdb\ufffd\ufffdc\ufffd\ufffdd"));
        check(shown.length() == hidden.length());
        // A cut never splits an emoji.
        check(Fields.editable(value, 2).equals("a") && Fields.editable(value, 3).equals("a😀"));
        check(Fields.editable(value, 4).equals(value) && Fields.editable(value, 0).isEmpty());
        System.out.println("Text entry and selection checks passed");
    }
}
