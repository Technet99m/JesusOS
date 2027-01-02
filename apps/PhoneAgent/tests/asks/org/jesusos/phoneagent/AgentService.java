package org.jesusos.phoneagent;

import java.util.function.Consumer;

/** Only the bar that asks when no card does. */
final class AgentService {
    static volatile boolean running, connected;
    static volatile Consumer<String> bar;

    static boolean running() {
        return running;
    }

    static boolean showAsk(AskFirst.Ask ask, Consumer<String> answer) {
        if (!connected) return false;
        bar = answer;
        return true;
    }

    static void hideAsk() {
        bar = null;
    }
}
