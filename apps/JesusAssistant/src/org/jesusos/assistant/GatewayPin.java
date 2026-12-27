package org.jesusos.assistant;

import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Checks only certificate challenges. WebSocket addresses are never navigation targets. */
final class GatewayPin {
    private GatewayPin() {}

    static boolean matches(String address, String pin, String challenge, byte[] der)
            throws NoSuchAlgorithmException {
        URI url = URI.create(challenge);
        if (!("https".equals(url.getScheme()) || "wss".equals(url.getScheme()))
                || !URI.create(address).getRawAuthority().equals(url.getRawAuthority()))
            return false;

        byte[] digest = MessageDigest.getInstance("SHA-256").digest(der);
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest)
            hex.append(Character.forDigit((b >> 4) & 15, 16))
                    .append(Character.forDigit(b & 15, 16));
        return pin.contentEquals(hex);
    }
}
