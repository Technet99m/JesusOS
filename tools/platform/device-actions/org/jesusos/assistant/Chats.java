package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.List;

/** Running chats on the phone, each with the calls that jesusd reports for it. */
public final class Chats {
    /** The index of the chat that Quick Chat shows the question in, or -1. */
    public static int owner(String call, List<List<String>> calls) {
        List<LiveReplyState> chats = new ArrayList<>();
        for (List<String> each : calls) {
            LiveReplyState chat = new LiveReplyState(LiveReplyState.LOCAL, "t" + chats.size());
            chat.sent(new LiveReplyState.Command("c", "m", "Question"));
            chat.local = true;
            chat.phoneCalls = each;
            chats.add(chat);
        }
        return chats.indexOf(LiveReplyState.asker(chats, call));
    }
}
