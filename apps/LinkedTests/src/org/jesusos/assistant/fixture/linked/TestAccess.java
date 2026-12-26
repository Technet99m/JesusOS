package org.jesusos.assistant.fixture.linked;

import android.content.SharedPreferences;

/** Opens separate store instances, which the app's process-wide singleton does not allow. */
public final class TestAccess {
    private TestAccess() {}

    public static RequestStore store(SharedPreferences preferences) {
        return new PreferencesRequestStore(preferences);
    }
}
