package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** One eligible conversation. History never infers membership or identity from display text. */
final class QuickChat {
    final String environmentId, threadId, title, preview, projectName;
    final long updatedAt;
    final boolean finished;

    /** "waiting", "working" or "complete". */
    final String state;

    QuickChat(
            String environmentId,
            String threadId,
            String title,
            String preview,
            long updatedAt,
            String projectName,
            boolean finished,
            String state) {
        this.environmentId = environmentId;
        this.threadId = threadId;
        this.title = title;
        this.preview = preview;
        this.updatedAt = updatedAt;
        this.projectName = projectName;
        this.finished = finished;
        this.state = state;
    }

    // Use only the typed instruction, never an attached draft or picture.
    static String title(String instruction) {
        String clean = instruction.replaceAll("[\\p{Cc}\\p{Cf}\\p{Z}]+", " ").strip();
        if (clean.isEmpty()) return "Quick Chat";
        return clean.codePointCount(0, clean.length()) <= 80
                ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, 79)) + "…";
    }

    static List<QuickChat> filter(
            List<QuickChat> eligible, String query, boolean hideFinished, long now) {
        String search = query.strip().toLowerCase(Locale.ROOT);
        long cutoff = now - TimeUnit.DAYS.toMillis(30);
        List<QuickChat> result = new ArrayList<>();
        for (QuickChat chat : eligible) {
            // Searching always includes older chats, even with the filter on.
            if (search.isEmpty() && hideFinished && chat.finished && chat.updatedAt <= cutoff)
                continue;
            if (search.isEmpty()
                    || chat.title.toLowerCase(Locale.ROOT).contains(search)
                    || chat.preview.toLowerCase(Locale.ROOT).contains(search)
                    || chat.projectName.toLowerCase(Locale.ROOT).contains(search)) result.add(chat);
        }
        result.sort(Comparator.comparingLong((QuickChat chat) -> chat.updatedAt).reversed());
        return result;
    }
}
