package android.os;

import java.util.HashMap;
import java.util.Map;

public final class Bundle {
    private final Map<String, Object> values = new HashMap<>();

    /** Like extras that another app wrote and that can't be read. */
    public boolean malformed;

    private Object get(String key) {
        if (malformed) throw new IllegalStateException("private text");
        return values.get(key);
    }

    public Bundle with(String key, Object value) {
        values.put(key, value);
        return this;
    }

    public void putCharSequence(String key, CharSequence value) {
        values.put(key, value);
    }

    public boolean getBoolean(String key) {
        return Boolean.TRUE.equals(get(key));
    }

    public CharSequence getCharSequence(String key) {
        return (CharSequence) get(key);
    }

    public CharSequence[] getCharSequenceArray(String key) {
        return (CharSequence[]) get(key);
    }

    public <T> T getParcelable(String key, Class<T> type) {
        return type.cast(get(key));
    }

    public <T> T[] getParcelableArray(String key, Class<T> type) {
        @SuppressWarnings("unchecked")
        T[] found = (T[]) get(key);
        return found;
    }
}
