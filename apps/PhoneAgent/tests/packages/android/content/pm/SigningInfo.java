package android.content.pm;

/** "b<a" is signed by b and proves that it follows a. "a+b" has two signers. */
public class SigningInfo {
    private final String keys;

    SigningInfo(String keys) {
        this.keys = keys;
    }

    public boolean hasMultipleSigners() {
        return keys.contains("+");
    }

    public Signature[] getApkContentsSigners() {
        return signatures(keys.split("<")[0].split("\\+"));
    }

    public Signature[] getSigningCertificateHistory() {
        return hasMultipleSigners() ? null : signatures(keys.split("<"));
    }

    private static Signature[] signatures(String[] keys) {
        Signature[] out = new Signature[keys.length];
        for (int i = 0; i < keys.length; i++) out[i] = new Signature(keys[i]);
        return out;
    }
}
