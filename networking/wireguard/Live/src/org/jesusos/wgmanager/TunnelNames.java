package org.jesusos.wgmanager;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Map;

/**
 * Names the user gave to tunnel slots, in the app's credential-protected storage. They are labels
 * only, kept apart from the encrypted configurations. Use off the main thread.
 */
final class TunnelNames {
    private TunnelNames() {}

    private static SharedPreferences state(Context context) {
        return context.getSharedPreferences("tunnel-names", Context.MODE_PRIVATE);
    }

    static Map<Integer, String> read(Context context) {
        Map<Integer, String> names = new HashMap<>();
        for (Map.Entry<String, ?> entry : state(context).getAll().entrySet()) {
            try {
                String name = Labels.name((String) entry.getValue());
                if (!name.isEmpty()) names.put(Integer.parseInt(entry.getKey()), name);
            } catch (ClassCastException | NumberFormatException damaged) {
                // The tunnel falls back to its number.
            }
        }
        return names;
    }

    /** An empty name clears the slot. Returns false if nothing was written. */
    static boolean write(Context context, int number, String name) {
        SharedPreferences.Editor editor = state(context).edit();
        String key = Integer.toString(number);
        return (name.isEmpty() ? editor.remove(key) : editor.putString(key, name)).commit();
    }
}
