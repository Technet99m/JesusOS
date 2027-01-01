package org.jesusos.phoneagent;

import android.content.Context;

final class AppExclusions {
    static String excluded;

    static boolean denied(Context context, String name) {
        return name.equals(excluded);
    }
}
