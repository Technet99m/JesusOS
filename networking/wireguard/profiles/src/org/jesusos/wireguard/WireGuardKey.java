package org.jesusos.wireguard;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.KeyAgreement;

/**
 * A 32-byte WireGuard key. Interface keys compare by their X25519 public identity.
 *
 * <p>Deliberately not serializable, and without a value-based hash that could end up in a log.
 */
public final class WireGuardKey {
    private static final int LENGTH = 32;
    private final byte[] bytes;
    private final byte[] identity;

    private WireGuardKey(byte[] bytes, byte[] identity) {
        this.bytes = bytes;
        this.identity = identity;
    }

    /** Returns null unless the text is the one canonical encoding of a nonzero key. */
    static WireGuardKey decode(String text) {
        if (text.length() != 44) return null;
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        // The JDK decoder ignores nonzero trailing bits, so compare the round trip.
        if (decoded.length != LENGTH || !Base64.getEncoder().encodeToString(decoded).equals(text)) {
            return null;
        }
        // WireGuard treats an all-zero key as "no key".
        return MessageDigest.isEqual(decoded, new byte[LENGTH])
                ? null
                : new WireGuardKey(decoded, decoded);
    }

    // RFC 8410 X25519 encoding. Both the JDK and Android Conscrypt accept these
    // standard encoded key specs. Some providers reject raw XEC key specs.
    private static final byte[] PRIVATE_HEADER = {
        0x30, 0x2e, 0x02, 0x01, 0, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x04, 0x22, 0x04, 0x20
    };
    // SubjectPublicKeyInfo for RFC 7748 section 6.1's fixed base point (9, then 31 zeros).
    private static final X509EncodedKeySpec BASE_POINT =
            new X509EncodedKeySpec(
                    Arrays.copyOf(
                            new byte[] {
                                0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0,
                                9
                            },
                            44));

    /** Ask JCA for the local public identity once at import. Requires Android API 33+. */
    WireGuardKey asInterfaceKey() throws GeneralSecurityException {
        KeyFactory factory = KeyFactory.getInstance("XDH");
        KeyAgreement xdh = KeyAgreement.getInstance("XDH");
        byte[] encoded = Arrays.copyOf(PRIVATE_HEADER, PRIVATE_HEADER.length + LENGTH);
        try {
            System.arraycopy(bytes, 0, encoded, PRIVATE_HEADER.length, LENGTH);
            xdh.init(factory.generatePrivate(new PKCS8EncodedKeySpec(encoded)));
            xdh.doPhase(factory.generatePublic(BASE_POINT), true);
            byte[] publicKey = xdh.generateSecret();
            if (publicKey.length != LENGTH || MessageDigest.isEqual(publicKey, new byte[LENGTH])) {
                throw new GeneralSecurityException("Invalid X25519 identity");
            }
            return new WireGuardKey(bytes, publicKey);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    /** Raw key for the tunnel backend. The caller owns the copy and should clear it after use. */
    public byte[] copyBytes() {
        return bytes.clone();
    }

    boolean matches(WireGuardKey other) {
        return MessageDigest.isEqual(identity, other.identity);
    }

    @Override
    public String toString() {
        return "[redacted key]";
    }
}
