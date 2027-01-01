package android.app;

import android.content.Intent;
import android.os.Bundle;

public final class RemoteInput {
    public static final int SOURCE_FREE_FORM_INPUT = 0;
    private final String key;
    private final boolean free;

    public RemoteInput(String key, boolean free) {
        this.key = key;
        this.free = free;
    }

    public String getResultKey() {
        return key;
    }

    public boolean getAllowFreeFormInput() {
        return free;
    }

    public static void addResultsToIntent(RemoteInput[] inputs, Intent intent, Bundle results) {
        intent.results = results;
    }

    public static void setResultsSource(Intent intent, int source) {
        intent.source = source;
    }
}
