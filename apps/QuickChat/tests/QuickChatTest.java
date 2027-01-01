package org.jesusos.assistant;

import java.util.List;
import java.util.Locale;

public final class QuickChatTest {
    public static void main(String[] args) {
        if (!QuickChat.title("  One\n\u202eTwo  ").equals("One Two")
                || !QuickChat.title("  ").equals("Quick Chat")
                || !QuickChat.title("🌍".repeat(81)).equals("🌍".repeat(79) + "…"))
            throw new AssertionError("title");
        QuickChat first = new QuickChat("here", "same", "Piano", "Violin", 3L, "Music", true, "complete");
        QuickChat second = new QuickChat("there", "same", "Piano", "Flight [1]", 7L, "Trips", true, "complete");
        QuickChat third = new QuickChat("there", "third", "Cafe", "Café", 7L, "Trips", false, "complete");
        List<QuickChat> chats = List.of(first, second, third);
        long now = 2_592_000_000L + first.updatedAt;
        expect(QuickChat.filter(chats, "  ", false, now), second, third, first);
        expect(QuickChat.filter(chats, "", true, now - 1), second, third, first);
        expect(QuickChat.filter(chats, "  ", true, now), second, third);
        expect(QuickChat.filter(chats, "", true, now + 10), third);
        expect(QuickChat.filter(chats, "  PiAno ", true, now + 10), second, first);
        expect(QuickChat.filter(chats, "", false, now + 10), second, third, first);
        expect(QuickChat.filter(chats, "trip", true, now), second, third);
        expect(QuickChat.filter(chats, "[1]", true, now), second);
        expect(QuickChat.filter(chats, "CAFÉ", true, now), third);
        expect(QuickChat.filter(chats, "there", false, now));
        expect(QuickChat.filter(chats, "same", false, now));
        expect(QuickChat.filter(List.of(), "", true, now));
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            expect(QuickChat.filter(chats, "VIOLIN", true, now), first);
        } finally {
            Locale.setDefault(original);
        }
        System.out.println("Quick Chat history checks passed");
    }

    private static void expect(List<QuickChat> actual, QuickChat... expected) {
        if (!actual.equals(List.of(expected))) throw new AssertionError();
    }
}
