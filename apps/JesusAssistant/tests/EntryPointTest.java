package org.jesusos.assistant;

public final class EntryPointTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        check(PhoneResult.message("failed", "signed_out", false).contains("sign in"));
        check(PhoneResult.message("success", "signed_out", false).equals("Dark theme is on."));
        check(PhoneResult.message("cancelled", "signed_out", false).equals("Stopped."));
        check(PhoneResult.message("running", "finished", false) == null);
        check(PhoneResult.message("failed", "finished", false).contains("not verify"));

        LockAskRequest request = new LockAskRequest(0);
        check(!request.submit(0));
        request.edit(" Enable dark mode ", 1);
        check(request.submit(2) && !request.submit(2));
        int first = request.attempt();
        check(request.release(first, 3));
        check(request.take(3) == null);
        check(request.submit(4) && !request.waiting(first) && !request.release(first, 5));
        request.edit("replacement", 6);
        check("Enable dark mode".equals(request.take(7)));
        check(request.take(8) == null);
        check(request.answered("done") && !request.answered("again"));
        request.close();
        check(request.question().isEmpty() && request.answer().isEmpty());

        LockAskRequest expired = new LockAskRequest(10);
        expired.edit("Do it", 11);
        check(expired.submit(12));
        check(expired.take(12 + LockAskRequest.UNLOCK_MS) == null);
        expired.close();
        int[] cancels = {0};
        expired.started(() -> cancels[0]++);
        expired.close();
        check(cancels[0] == 1);

        String old = CameraAskSession.store("old", "first", true, "", false, 1);
        String newest = CameraAskSession.store("new", "second", false, "next", false, 2);
        check(!old.equals(newest));
        check(CameraAskSession.take(old, 3) == null && CameraAskSession.take(newest, 4) == null);
        String fresh = CameraAskSession.store("q", "a", false, "draft", false, 5);
        CameraAskSession session = CameraAskSession.take(fresh, 6);
        check(
                session != null
                        && session.answer.equals("a")
                        && session.draft.equals("draft")
                        && !session.include);
        check(CameraAskSession.take(fresh, 6) == null);
        String late = CameraAskSession.store("q", "a", true, "", false, 7);
        check(CameraAskSession.take(late, 7 + CameraAskSession.TTL_MS) == null);
        check(CameraAskSession.clip("a😀", 2).equals("a"));
        System.out.println("Lock request and camera handoff checks passed");
    }
}
