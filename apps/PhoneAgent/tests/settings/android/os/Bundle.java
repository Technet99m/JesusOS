package android.os;

import java.util.HashMap;
import java.util.Map;

public final class Bundle {
    private final Map<String, Object> values = new HashMap<>();

    public void put(String key, Object value) {
        values.put(key, value);
    }

    /** Like Android, null when missing or of another type. */
    public String getString(String key) {
        Object value = values.get(key);
        return value instanceof String ? (String) value : null;
    }
}
