package org.jesusos.phoneagent;

import android.content.Context;
import java.util.HashSet;
import java.util.Set;

final class AppExclusions {
    static final Set<String> denied = new HashSet<>();

    static boolean denied(Context context, String app) {
        return denied.contains(app);
    }
}
