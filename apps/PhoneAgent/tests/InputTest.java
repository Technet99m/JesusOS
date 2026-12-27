package org.jesusos.phoneagent;

public final class InputTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(Fields.input("Hello 👩‍🚀\nПривіт\t世界"));
        check(Fields.input("") && Fields.input("  two  spaces  "));
        check(!Fields.input("test\u202Ehidden") && !Fields.input("\uD800"));
        String value = "a😀b";
        check(Fields.range(value, 1, 3) && Fields.range(value, 4, 4));
        check(!Fields.range(value, 2, 3) && !Fields.range(value, 1, 2));
        check(
                !Fields.range(value, -1, 1)
                        && !Fields.range(value, 3, 2)
                        && !Fields.range(value, 0, 5));
        System.out.println("Text entry and selection checks passed");
    }
}
