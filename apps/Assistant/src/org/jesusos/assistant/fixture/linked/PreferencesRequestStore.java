package org.jesusos.assistant.fixture.linked;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Map;
import java.util.UUID;

/** Per-profile private preferences. Uses a synchronous commit because a launch may follow. */
public final class PreferencesRequestStore implements RequestStore {
    private static LinkedThreads shared;
    private final SharedPreferences preferences;

    PreferencesRequestStore(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    /**
     * Returns the only instance in this process, so a recreated activity keeps requests in flight.
     * Malformed data throws IllegalArgumentException and stays on disk.
     */
    public static synchronized LinkedThreads open(Context context) {
        if (shared == null) {
            SharedPreferences preferences =
                    context.getApplicationContext()
                            .getSharedPreferences("linked-threads-v1", Context.MODE_PRIVATE);
            shared =
                    new LinkedThreads(
                            new PreferencesRequestStore(preferences),
                            () -> UUID.randomUUID().toString());
        }
        return shared;
    }

    @Override
    public Map<String, ?> load() {
        return preferences.getAll();
    }

    @Override
    public boolean save(Map<String, String> snapshot) {
        SharedPreferences.Editor edit = preferences.edit().clear();
        snapshot.forEach(edit::putString);
        return edit.commit();
    }
}
