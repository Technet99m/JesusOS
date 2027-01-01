package android.os;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** What the simulated Android holds, by name. */
public final class State {
    public static final Map<String, Integer> values = new ConcurrentHashMap<>();

    public static int get(String name) {
        Integer value = values.get(name);
        if (value == null) throw new IllegalStateException(name);
        return value;
    }

    public static boolean is(String name) {
        return get(name) != 0;
    }

    public static void put(String name, int value) {
        values.put(name, value);
    }
}
