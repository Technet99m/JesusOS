package android.os;

import java.util.Map;
import java.util.TreeMap;

public final class Bundle {
    public final Map<String, Object> values = new TreeMap<>();

    public void putString(String name, String value) {
        values.put(name, value);
    }

    public void putBoolean(String name, boolean value) {
        values.put(name, value);
    }

    public void putBundle(String name, Bundle value) {
        values.put(name, value);
    }

    public String getString(String name) {
        return (String) values.get(name);
    }

    public String getString(String name, String fallback) {
        return (String) values.getOrDefault(name, fallback);
    }
}
