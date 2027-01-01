package org.jesusos.phoneagent;

import android.os.SystemClock;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Notifications since the user gave access, in memory only. It is bounded by count and age, and
 * {@link #clear} forgets everything.
 */
final class NotificationStore {
    static final int MAX = 200;
    static final int MAX_PER_KEY = 10; // So that one noisy app can't push out the others.
    static final long KEEP_MS = 24 * 60 * 60_000L;

    /** One notification as it was posted once. Its ID never names an updated version. */
    static final class Entry {
        final String id = UUID.randomUUID().toString();
        final NotificationNote note;
        private final long seen; // Time since the phone started, whatever its clock says.
        private long sequence; // 0 if it was only seen on the screen, so it isn't history.
        private Object action; // The PendingIntent of its reply, while it is active.
        private boolean sole; // No other notification led there when Android was last asked.
        private boolean removed;
        private boolean replied;

        private Entry(NotificationNote note, Object action, long seen, long sequence) {
            this.note = note;
            this.action = action;
            this.seen = seen;
            this.sequence = sequence;
        }

    }

    static final class Page {
        final List<Entry> entries;
        final String cursor;
        final boolean more;

        /** The cursor was from before access was given again, so this starts from the beginning. */
        final boolean restarted;

        final long since;

        private Page(
                List<Entry> entries, String cursor, boolean more, boolean restarted, long since) {
            this.entries = entries;
            this.cursor = cursor;
            this.more = more;
            this.restarted = restarted;
            this.since = since;
        }
    }

    private final Map<String, Entry> active = new LinkedHashMap<>();
    private final ArrayDeque<Entry> history = new ArrayDeque<>();
    private final SecureRandom random = new SecureRandom();
    private String epoch = "";
    private long since;
    private long last;
    private boolean waiting;

    /**
     * Starts a new history at this time of day. What is already showing can be listed but isn't
     * part of it.
     */
    synchronized void begin(long now) {
        clear();
        epoch = String.format("%08x", random.nextInt());
        since = now;
    }

    synchronized void clear() {
        active.clear();
        history.clear();
        epoch = "";
        last = 0;
        notifyAll();
    }

    /**
     * Takes one notification. The same content with the same reply stays one entry. Only one that
     * arrived is history. One that is merely still showing may be from before the user gave access
     * or excluded its app.
     */
    synchronized Entry post(NotificationNote note, Object action, boolean arrived) {
        if (epoch.isEmpty()) return null;
        long now = SystemClock.elapsedRealtime();
        expire(now);
        Entry old = active.get(note.key);
        boolean record = arrived && !note.ongoing;
        if (old != null
                && old.note.digest.equals(note.digest)
                && Objects.equals(old.action, action)) {
            // A read can be faster than the event.
            if (record && old.sequence == 0) record(old);
            return old;
        }
        // An app can renew the reply of an unchanged notification. That ends the old ID but is
        // nothing new to read, and doesn't keep it any longer.
        boolean same = old != null && old.note.content.equals(note.content);
        Entry entry = new Entry(note, action, same ? old.seen : now, same ? old.sequence : 0);
        active.put(note.key, entry);
        if (old != null) retire(old);
        if (entry.sequence != 0) replace(old, entry);
        else if (record) record(entry);
        return entry;
    }

    private void record(Entry entry) {
        NotificationNote note = entry.note;
        entry.sequence = ++last;
        history.removeIf(e -> e.note.key.equals(note.key) && note.includes(e.note));
        history.addLast(entry);
        trim(note.key);
        notifyAll();
    }

    /**
     * Everything that is showing now, and how many notifications lead to the place of each reply.
     * Anything else is no longer active.
     */
    synchronized List<Entry> sync(Collection<Entry> showing, Map<Object, Integer> uses) {
        Set<Entry> current = new HashSet<>(showing);
        for (Iterator<Entry> all = active.values().iterator(); all.hasNext(); ) {
            Entry entry = all.next();
            entry.sole = entry.action != null && uses.getOrDefault(entry.action, 0) == 1;
            if (current.contains(entry)) continue;
            retire(entry);
            all.remove();
        }
        List<Entry> result = new ArrayList<>(active.values());
        result.sort(Comparator.comparingLong((Entry e) -> e.note.time).reversed());
        return withoutSummaries(result);
    }

    synchronized void remove(String key) {
        Entry entry = active.remove(key);
        if (entry != null) retire(entry);
    }

    /** Forgets all apps that the agent may not read, or no longer. */
    synchronized void keep(Predicate<String> allowed) {
        active.values().removeIf(e -> !allowed.test(e.note.app));
        history.removeIf(e -> !allowed.test(e.note.app));
    }

    /** The version with this ID if it is still the active one of its notification. */
    synchronized Entry find(String id) {
        for (Entry entry : active.values()) if (entry.id.equals(id)) return entry;
        return null;
    }

    /**
     * With an ID only if this exact version can still be answered, and if it was known to be the
     * only one with its reply at the last {@link #sync}.
     */
    synchronized JSONObject json(Entry entry) throws JSONException {
        return entry.note.json(open(entry) && entry.sole ? entry.id : null, entry.removed);
    }

    private static boolean open(Entry entry) {
        return !entry.removed && !entry.replied && entry.action != null;
    }

    synchronized boolean replied(Entry entry) {
        return entry.replied;
    }

    /** True once for an active entry. It can't be answered again, whatever happens next. */
    synchronized boolean claim(Entry entry) {
        if (active.get(entry.note.key) != entry || !open(entry)) return false;
        entry.replied = true;
        return true;
    }

    /**
     * Without a cursor the newest entries, and with one the entries after it. Both are in the order
     * they arrived. "start" reads from the beginning. Returns null for a malformed cursor.
     */
    synchronized Page read(String after, Predicate<NotificationNote> wanted, int limit) {
        expire(SystemClock.elapsedRealtime());
        long from = -1;
        boolean restarted = false;
        if ("start".equals(after)) {
            from = 0;
        } else if (after != null) {
            if (!after.matches("[0-9a-f]{8}-[0-9]{1,18}")) return null;
            from = Long.parseLong(after.substring(9));
            restarted = !after.startsWith(epoch + "-");
            if (restarted) from = 0;
        }
        List<Entry> found = new ArrayList<>();
        for (Entry entry : history)
            if (entry.sequence > from && wanted.test(entry.note)) found.add(entry);
        found = withoutSummaries(found);
        long cursor = last;
        boolean more = found.size() > limit;
        if (more && from < 0) {
            found = found.subList(found.size() - limit, found.size());
        } else if (more) {
            found = found.subList(0, limit);
            cursor = found.get(limit - 1).sequence;
        }
        return new Page(new ArrayList<>(found), cursor(cursor), more, restarted, since);
    }

    /** The same page cut to its first entries, so that the next read continues there. */
    synchronized Page cut(Page page, int count) {
        List<Entry> kept = new ArrayList<>(page.entries.subList(0, count));
        String cursor = count == 0 ? page.cursor : cursor(kept.get(count - 1).sequence);
        return new Page(kept, cursor, true, page.restarted, page.since);
    }

    /**
     * Waits for an entry after the cursor. One caller at a time, so waits can't use up the workers.
     * Returns false if another one is waiting.
     */
    synchronized boolean await(
            String after, Predicate<NotificationNote> wanted, long millis, BooleanSupplier gone)
            throws InterruptedException {
        if (waiting) return false;
        waiting = true;
        try {
            String started = epoch;
            long end = System.nanoTime() + millis * 1_000_000;
            while (started.equals(epoch) && !gone.getAsBoolean()) {
                Page page = read(after, wanted, 1);
                if (page == null || !page.entries.isEmpty()) break;
                long left = (end - System.nanoTime()) / 1_000_000;
                if (left <= 0) break;
                wait(Math.min(left, 250)); // Also notices a caller that has gone.
            }
            return true;
        } finally {
            waiting = false;
        }
    }

    private String cursor(long sequence) {
        return epoch + "-" + sequence;
    }

    private static void retire(Entry entry) {
        entry.removed = true;
        entry.action = null;
    }

    private void replace(Entry old, Entry entry) {
        List<Entry> all = new ArrayList<>(history);
        history.clear();
        for (Entry e : all) history.addLast(e == old ? entry : e);
    }

    private void expire(long now) {
        history.removeIf(e -> now - e.seen > KEEP_MS);
    }

    private void trim(String key) {
        long same = history.stream().filter(e -> e.note.key.equals(key)).count();
        for (Iterator<Entry> all = history.iterator(); same > MAX_PER_KEY && all.hasNext(); ) {
            if (!all.next().note.key.equals(key)) continue;
            all.remove();
            same--;
        }
        while (history.size() > MAX) history.removeFirst();
    }

    /** A group summary only repeats the notifications of its group. */
    private static List<Entry> withoutSummaries(List<Entry> entries) {
        Map<String, Integer> children = new HashMap<>();
        for (Entry e : entries) if (!e.note.summary) children.merge(e.note.group, 1, Integer::sum);
        entries.removeIf(e -> e.note.summary && children.containsKey(e.note.group));
        return entries;
    }
}
