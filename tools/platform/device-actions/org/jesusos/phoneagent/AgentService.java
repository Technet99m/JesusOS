package org.jesusos.phoneagent;

import android.os.State;

import java.util.function.Consumer;

/** Phone Use. Its own bar stays away, so a question needs the card of a chat. */
final class AgentService {
    static boolean running() {
        return State.is("phone_use");
    }

    static boolean showAsk(AskFirst.Ask ask, Consumer<String> answer) {
        return false;
    }

    static void hideAsk() {}
}
