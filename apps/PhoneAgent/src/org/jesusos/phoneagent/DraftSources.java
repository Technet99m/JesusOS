package org.jesusos.phoneagent;

import java.util.Arrays;
import java.util.LinkedHashMap;

/**
 * Read-only handles to the conversations observed before the prompt covered the app. The card may
 * keep the original handle across another gesture. Only its own verified write advances that
 * handle. Main thread only. No screenshot, app text or handle is persisted.
 */
final class DraftSources {
    static final long LIFETIME = 15 * 60_000;
    private static final int MAX_SOURCES = 4;

    private static final class Entry {
        final long expiry;
        byte[] identity;
        DraftEdit edit;

        Entry(long now, byte[] identity) {
            expiry = now + LIFETIME;
            this.identity = identity;
        }
    }

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    void add(String id, byte[] identity, long now) {
        expire(now);
        if (entries.size() >= MAX_SOURCES) entries.remove(entries.keySet().iterator().next());
        entries.put(id, new Entry(now, identity));
    }

    DraftEdit edit(String id) {
        Entry entry = entries.get(id);
        return entry == null ? null : entry.edit;
    }

    void setEdit(String id, DraftEdit edit) {
        entries.get(id).edit = edit;
    }

    void remove(String id) {
        entries.remove(id);
    }

    void expire(long now) {
        entries.values().removeIf(item -> now >= item.expiry);
    }

    boolean valid(String id, long now) {
        expire(now);
        return entries.containsKey(id);
    }

    boolean matches(String id, byte[] identity, long now) {
        return valid(id, now) && Arrays.equals(entries.get(id).identity, identity);
    }

    void advance(String id, byte[] identity) {
        entries.get(id).identity = identity;
    }

    void clear() {
        entries.clear();
    }
}
