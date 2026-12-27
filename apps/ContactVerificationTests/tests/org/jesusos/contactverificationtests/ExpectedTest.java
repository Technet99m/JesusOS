package org.jesusos.contactverificationtests;

public final class ExpectedTest {
    public static void main(String[] args) {
        for (String ok :
                new String[] {
                    "+1 202-555-0147", "+12025550147", "+1 (202) 555-0147", "+1.202.555.0147"
                }) check(Expected.number(ok));
        for (String bad :
                new String[] {
                    null,
                    "",
                    "202-555-0147",
                    "12025550147",
                    "+1 202-555-0148",
                    "+1 202-555-01470",
                    "+1 202-555-0147 x1",
                    "+1 202-555-0147;1",
                    "++12025550147"
                }) check(!Expected.number(bad));
        check(Expected.name("Test Person"));
        for (String bad : new String[] {null, "", "test person", "Test Person ", "Test  Person"})
            check(!Expected.name(bad));
        check(Expected.editedName("Test Example", "Test", null, "Example"));
        check(Expected.editedName("Test Example", "Test", "", "Example"));
        check(!Expected.editedName("Test Person", "Test", null, "Person"));
        check(!Expected.editedName("Test Example", "Test Example", null, null));
        check(!Expected.editedName("Test Example", "Test", "Person", "Example"));
        check(!Expected.editedName("Test Person Example", "Test", null, "Example"));
        check(!Expected.editedName(null, null, null, null));
        check(Expected.local(null, null, null, null));
        check(Expected.local(null, null, "device", "local"));
        check(Expected.local("device", "local", "device", "local"));
        check(!Expected.local("a", "sync", null, null));
        check(!Expected.local("a", "sync", "device", "local"));
        check(!Expected.local("a", null, null, null));
        check(!Expected.local(null, "sync", null, null));
        System.out.println("PASS");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
