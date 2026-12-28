package org.jesusos.assistant;

public final class ChatRouteTest {
    public static void main(String[] args) {
        String origin = "https://127.14.33.71:8080/";
        String thread = "env-42/1234-abc";
        if (!thread.equals(ChatRoute.thread(origin, origin + thread))) throw new AssertionError();
        for (String url :
                new String[] {
                    null,
                    origin,
                    origin + "settings/connections",
                    origin + "pair/code",
                    origin + thread + "?secret=abc",
                    origin + thread + "#token",
                    origin + "env/../secret",
                    origin + "env/%2f",
                    origin + "/evil.test/x",
                    "https://example.org/" + thread,
                    "https://127.14.33.71:9090/" + thread
                }) {
            if (!ChatRoute.thread(origin, url).isEmpty()) throw new AssertionError();
        }
        if (!"linked/phone/studio/1234".equals(ChatRoute.linked("phone", "studio", "1234")))
            throw new AssertionError();
        for (String bad : new String[] {"", "a/b", "a?b", "..", "settings/x"}) {
            if (!ChatRoute.linked(bad, "studio", "1234").isEmpty()) throw new AssertionError(bad);
            if (!ChatRoute.linked("phone", bad, "1234").isEmpty()) throw new AssertionError(bad);
            if (!ChatRoute.linked("phone", "studio", bad).isEmpty()) throw new AssertionError(bad);
        }
        System.out.println("Chat route checks passed");
    }
}
