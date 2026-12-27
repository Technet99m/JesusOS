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
        System.out.println("Chat route checks passed");
    }
}
