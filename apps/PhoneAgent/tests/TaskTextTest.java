package org.jesusos.phoneagent;

/** Runs on the host. */
public final class TaskTextTest {
    private static final String ADD =
            "Add a contact named Jane Doe with phone 555-010-1234 and email jane@example.com.";

    public static void main(String[] args) {
        // Only values from the request, whole.
        check(TaskText.supplied(ADD, "Jane"));
        check(TaskText.supplied(ADD, "Jane Doe"));
        check(TaskText.supplied(ADD, "jane@example.com"));
        check(!TaskText.supplied(ADD, "Jan"));
        check(!TaskText.supplied(ADD, "John"));
        check(!TaskText.supplied(ADD, " "));
        check(TaskText.supplied(ADD, "555-010-1234"));
        check(TaskText.supplied(ADD, "(555) 010-1234"));
        check(TaskText.supplied(ADD, "5550101234"));
        check(!TaskText.supplied(ADD, "010-1234"));
        check(!TaskText.supplied(ADD, "5550101235"));
        check(!TaskText.supplied("Call +1 555-010-1234", "555-010-1234"));

        check(TaskText.shows("(555) 010-1234", "5550101234"));
        check(TaskText.shows("Call Mobile (555) 010-1234", "555-010-1234"));
        check(!TaskText.shows("(555) 010-12345", "5550101234"));
        check(TaskText.shows("Jane Doe", "Doe"));
        check(!TaskText.shows("Janet Doe", "Jane"));
        check(TaskText.details(ADD).size() == 2);
        check(TaskText.details("Add contact Jane, born 1990-05-12").isEmpty());

        for (String label :
                new String[] {
                    "Send",
                    "Delete",
                    "Delete Mobile Phone",
                    "Call Mobile (555) 010-1234",
                    "Pay",
                    "Buy now",
                    "$4.99",
                    "Allow",
                    "Sign in",
                    "Log in with Google",
                    "Share contact",
                    "Add account",
                    "SUBMIT",
                    "Uninstall",
                    "Discard",
                    "Don’t delete, send",
                    "Make video call",
                    "Confirm",
                    "Forward",
                    "Merge",
                    "Yes",
                    "Click here to send this message to Ana now",
                    "Join",
                    "Invite",
                    "Upload"
                }) check(TaskText.userOnly(label), label);
        for (String label :
                new String[] {
                    "Create new contact",
                    "Save",
                    "More fields",
                    "Jane Doe",
                    "Sort order",
                    "Call history",
                    "Clear search",
                    "Don’t allow",
                    "Next",
                    "Add contact photo",
                    "Alarm"
                }) check(!TaskText.userOnly(label), label);
        check(TaskText.number("(555) 010-1234") && !TaskText.number("7"));
        check(TaskText.privateField("User name") && !TaskText.privateField("Nickname"));
        check(!TaskText.privateField("First name") && !TaskText.privateField("Phone"));

        check(TaskText.savesContact(ADD) && !TaskText.savesContact("Open Contacts"));
        check(TaskText.changes(ADD) && !TaskText.changes("Open Contacts"));
        check(!TaskText.savesContact("Show the number of my new contact"));
        var apps = java.util.Map.of("a", "Contacts", "b", "Clock");
        check("a".equals(TaskText.namedApp("Add a new contact", apps)));
        check("b".equals(TaskText.namedApp("Open CLOCK", apps)));
        check(TaskText.namedApp("Open clockwork", apps) == null);
        check(TaskText.namedApp("Check Clock and Contacts", apps) == null);
        check(
                TaskText.namedApp("Open Clock", java.util.Map.of("a", "Clock", "b", "Clock"))
                        == null);
        System.out.println("Task text checks passed");
    }

    private static void check(boolean ok) {
        check(ok, "");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
