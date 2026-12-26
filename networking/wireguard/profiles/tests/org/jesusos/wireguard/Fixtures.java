package org.jesusos.wireguard;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.XECPrivateKey;
import java.security.interfaces.XECPublicKey;
import java.util.Base64;

/** Keys exist only in this process. Nothing here prints them. */
final class Fixtures {
    private Fixtures() {}

    static final class Keys {
        final String secret;
        final String shared;

        Keys() {
            try {
                KeyPair pair = KeyPairGenerator.getInstance("X25519").generateKeyPair();
                secret = encode(((XECPrivateKey) pair.getPrivate()).getScalar().get());
                byte[] little = new byte[32];
                BigInteger u = ((XECPublicKey) pair.getPublic()).getU();
                for (int i = 0; i < 32; i++) little[i] = u.shiftRight(8 * i).byteValue();
                shared = encode(little);
            } catch (GeneralSecurityException e) {
                throw new AssertionError(e);
            }
        }
    }

    static String encode(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** Same layout as network.config in networking/wireguard/peers/peer.go. */
    static String peerFile(Keys client, Keys server, int network, int port) {
        return "[Interface]\nPrivateKey = "
                + client.secret
                + "\nAddress = 10.73."
                + network
                + ".2/32, fd73:"
                + network
                + "::2/128\nMTU = 1280\n\n[Peer]\nPublicKey = "
                + server.shared
                + "\nAllowedIPs = 10.73."
                + network
                + ".0/24, fd73:"
                + network
                + "::/64\nEndpoint = 10.0.2.2:"
                + port
                + "\nPersistentKeepalive = 5\n";
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    /** Return the failure so the caller can inspect what it discloses. */
    static <T extends Throwable> T rejected(Class<T> type, Attempted action) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) return type.cast(failure);
            throw new AssertionError("Unexpected " + failure.getClass().getName());
        }
        throw new AssertionError("Expected a rejection");
    }

    interface Attempted {
        void run() throws Exception;
    }
}
