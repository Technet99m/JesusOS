package org.jesusos.assistant;

public final class GatewayPinTest {
    private static final String ADDRESS = "https://127.12.34.56:12345/";
    private static final String PIN =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static void check(String url, byte[] certificate, boolean expected) throws Exception {
        if (GatewayPin.matches(ADDRESS, PIN, url, certificate) != expected)
            throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        byte[] certificate = {'a', 'b', 'c'};
        for (String scheme : new String[] {"https", "wss"}) {
            String base = scheme + "://127.12.34.56:12345";
            check(base + "/ws?x=y", certificate, true);
            check(base, new byte[] {'a', 'b', 'd'}, false);
            check(base + "@example.com/", certificate, false);
            check(scheme + "://user@127.12.34.56:12345/", certificate, false);
            check(scheme + "://127.12.34.56:12346/", certificate, false);
            check(scheme + "://127.12.34.57:12345/", certificate, false);
            check(scheme + "://127.12.34.56/", certificate, false);
        }
        check("ws://127.12.34.56:12345/", certificate, false);
        check("http://127.12.34.56:12345/", certificate, false);
        check("//127.12.34.56:12345/", certificate, false);
        System.out.println("GatewayPinTest passed");
    }
}
