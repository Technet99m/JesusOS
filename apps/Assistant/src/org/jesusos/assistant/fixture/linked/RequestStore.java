package org.jesusos.assistant.fixture.linked;

import java.util.Map;

/** Private storage for one whole snapshot. */
public interface RequestStore {
    Map<String, ?> load();

    /** Atomically replaces the snapshot. Returns true only once it is durable. */
    boolean save(Map<String, String> snapshot);
}
