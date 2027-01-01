package org.jesusos.phoneagent;

import android.content.Context;
import android.os.State;
import android.os.SystemClock;

/**
 * The rule and the user are switches of the test. The real question is on a chat's card or on the
 * Phone Use bar.
 */
final class Asks {
    static String setting(Context context, String name, int from, int to, int max) {
        if (!State.is("ask_settings")) return null;
        System.out.println("asked " + name + " " + from + " " + to + " " + max);
        while (true) {
            switch (State.get("ask_answer")) {
                case 0:
                    SystemClock.sleep(20);
                    break;
                case 1:
                    return null;
                case 2:
                    return "refused";
                default:
                    return "unanswered";
            }
        }
    }
}
