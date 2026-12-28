package org.jesusos.fixturetests;

/** Requires an unlocked disposable emulator with fresh Assistant data. */
final class AssistTest {
    private static final String REPLY = "Demo reply 1 · Received 5 characters. No action taken.";
    private static final String FARM = "Render farm · Simulated";
    private static final String LINK = "Link: https://forum.example/t/render-notes?id=42#reply-42";

    static void run(FixtureTests test) {
        test.stage("assistant_stop");
        test.launchAssistant();
        test.expect("choose_title", "Start a thread");
        test.click("phone");
        test.expect("destination", "JesusOS · This phone");
        String first = test.text("destination");
        test.type("draft", "alpha");
        test.click("send");
        test.expect("send", "Stop");
        test.click("send");
        test.expect("status", "Stopped");
        test.expect("draft", "alpha");

        test.stage("assistant_second_local");
        test.click("threads");
        test.clickText("New thread");
        test.click("phone");
        test.expect("destination", "JesusOS · This phone");
        String second = test.text("destination");
        if (first.equals(second)) {
            throw new AssertionError("The second local thread reused the first thread");
        }
        test.type("draft", "bravo");

        test.stage("assistant_linked_simulation");
        test.click("threads");
        test.clickText("New thread");
        test.click("farm");
        test.expect("destination", FARM);
        // The passage contains invisible direction marks that the quote must drop.
        test.expect("linked_preview", "Nothing quoted yet.");
        test.selectText("linked_comment", "\u2066Frame 12\u2069 renders twice.");
        test.click("linked_quote");
        test.expect("linked_preview", "Quote:\nFrame 12 renders twice.\n");
        test.expect("linked_preview", LINK);
        test.expectWithout("linked_preview", "flickers", "Ignore", "reader@", "utm_source");
        test.click("linked_project_web");
        test.type("linked_instruction", "charlie");

        test.stage("assistant_retry");
        test.click("threads");
        test.clickText(first);
        test.expect("draft", "alpha");
        test.expect("send", "Retry");
        test.click("send");
        test.expectText(REPLY, 9000);
        test.click("threads");
        test.clickText(second);
        test.expect("draft", "bravo");

        test.stage("assistant_linked_draft");
        test.click("threads");
        test.clickText("New thread");
        test.click("farm");
        test.expect("linked_instruction", "charlie");
        test.restartAssistant();
        test.expect("destination", FARM);
        test.expect("linked_instruction", "charlie");
        test.expect("linked_preview", "Quote:\nFrame 12 renders twice.\n");
        test.expectChecked("linked_project_web");
        test.expectNoText("Demo reply");
        test.click("linked_review");
        test.expect("linked_status", "Saved, not sent.");
        test.expect("linked_request", "To: " + FARM + " · Website\n\nInstruction:\ncharlie\n");
        test.expect("linked_request", LINK);
        String request = test.text("linked_request");
        test.restartAssistant();
        test.expect("linked_status", "Saved, not sent.");
        test.expect("linked_request", request);

        test.stage("assistant_linked_offline");
        test.click("threads");
        test.clickText("Simulate offline host");
        test.click("linked_send");
        test.expect("linked_status", "Sending");
        test.expect("linked_status", "offline");
        test.restartAssistant();
        test.expect("linked_status", "offline");
        test.expect("linked_request", request);

        test.stage("assistant_linked_retry");
        test.expect("linked_send", "Retry");
        test.click("linked_send");
        test.expect("linked_status", "Accepted by the simulated host.");
        test.expect("linked_request", "Thread: t3-thread://simulated/render-farm/");
        test.expectNoText("Demo reply");
        test.click("threads");
        test.clickText(first);
        test.expect("destination", first);
        test.expectText(REPLY);
        test.expectNoText("charlie");
        test.expectNoText("Demo reply 2");
        test.click("threads");
        test.clickText(FARM + " · Website · charlie");
        test.expect("linked_status", "Accepted by the simulated host.");

        test.stage("assistant_linked_restart");
        test.type("linked_instruction", "delta");
        test.click("linked_review");
        test.expect("linked_status", "Saved, not sent.");
        test.click("linked_send");
        test.expect("linked_status", "Sending");
        test.restartAssistant();
        test.expect("linked_status", "Not confirmed. The request may have arrived.");
        test.expect("linked_request", "Follow-up:\ndelta");

        test.stage("assistant_linked_cancel");
        test.click("linked_cancel");
        test.expect("linked_status", "Cancelled on this phone.");
        test.restartAssistant();
        test.expect("linked_status", "Cancelled on this phone.");
        test.click("threads");
        test.clickText(second);
        test.expect("draft", "bravo");

        test.stage("assistant_reopen");
        test.click("close");
        test.launchAssistant();
        test.expect("destination", second);
        test.expect("draft", "bravo");
        test.click("close");
    }
}
