package org.jesusos.phoneagent;

import android.content.Context;
import android.content.Intent;
import java.util.Map;

final class AppCatalog {
    static Map<String, String> chat(Context context) {
        return Map.of("com.example.notes", "Notes");
    }

    static Intent chatLaunch(Context context, String name) {
        return chat(context).containsKey(name) ? new Intent("launch " + name) : null;
    }
}
