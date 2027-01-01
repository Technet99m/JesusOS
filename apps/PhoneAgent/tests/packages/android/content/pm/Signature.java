package android.content.pm;

import java.nio.charset.StandardCharsets;

public class Signature {
    private final String key;

    Signature(String key) {
        this.key = key;
    }

    public byte[] toByteArray() {
        return key.getBytes(StandardCharsets.UTF_8);
    }
}
