package org.jesusos.assistant;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * JesusOS · This phone. The foreground panel owns one instance per private profile store. Only an
 * exact /time request can ask for tool approval. Everything else stays a draft.
 */
final class LocalThreads {
    static final int MAX_DRAFT = 4096;
    static final int MAX_THREADS = 32;
    static final int MAX_TIMES = 64;
    private static final int MAX_TIME_LENGTH = 128;
    private static final String STORE_KEY = "local.threads.v1";
    // Includes modified UTF-8's worst case of three bytes per UTF-16 code unit and base64.
    private static final int MAX_ENCODED_LENGTH = 2 * 1024 * 1024;

    enum State {
        DRAFT,
        OFFLINE,
        CONFIRM,
        STOPPED
    }

    private static final class Entry {
        final int id;
        final List<String> times = new ArrayList<>();
        String draft = "";
        State state = State.DRAFT;

        Entry(int id) {
            this.id = id;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private int nextId = 1;
    private Entry current;
    // This capability exists only for the current foreground request. Never persist it.
    private Object pending;

    private LocalThreads() {}

    int currentId() {
        return current.id;
    }

    List<Integer> ids() {
        List<Integer> ids = new ArrayList<>();
        for (Entry entry : entries) ids.add(entry.id);
        return Collections.unmodifiableList(ids);
    }

    boolean create() {
        if (entries.size() >= MAX_THREADS || nextId == Integer.MAX_VALUE) return false;
        cancelConfirmation();
        current = new Entry(nextId++);
        entries.add(current);
        return true;
    }

    /** Adds a separate thread for confirmed shared text. Never edits an existing one. */
    boolean createDraft(String text) {
        if (!create()) return false;
        edit(text);
        return true;
    }

    void select(int id) {
        for (Entry entry : entries) {
            if (entry.id == id) {
                cancelConfirmation();
                current = entry;
                return;
            }
        }
        throw new IllegalArgumentException("Unknown thread");
    }

    void deleteCurrent() {
        cancelConfirmation();
        entries.remove(current);
        if (entries.isEmpty()) {
            if (nextId == Integer.MAX_VALUE) nextId = 1;
            create();
        } else {
            current = entries.get(entries.size() - 1);
        }
    }

    String draft() {
        return current.draft;
    }

    void edit(String text) {
        if (text == null || text.length() > MAX_DRAFT) {
            cancelConfirmation();
            throw new IllegalArgumentException("Invalid draft");
        }
        if (text.equals(current.draft)) return;
        cancelConfirmation();
        current.draft = text;
        current.state = State.DRAFT;
    }

    State state() {
        return current.state;
    }

    List<String> times() {
        return Collections.unmodifiableList(new ArrayList<>(current.times));
    }

    /**
     * Submit or explicitly retry the current draft. No automatic retry, model or network access.
     */
    Object submit() {
        if (pending != null || current.draft.trim().isEmpty()) return null;
        if (!current.draft.equals("/time")) {
            current.state = State.OFFLINE;
            return null;
        }
        current.state = State.CONFIRM;
        pending = new Object();
        return pending;
    }

    void stop() {
        cancelConfirmation();
        if (current.state == State.OFFLINE) current.state = State.STOPPED;
    }

    private void cancelConfirmation() {
        if (pending != null) {
            pending = null;
            current.state = State.STOPPED;
        }
    }

    /** The panel supplies the phone's formatted time only after the user explicitly approves. */
    boolean confirmTime(Object token, String formattedTime) {
        if (token == null || token != pending) return false;
        cancelConfirmation();
        if (!validTime(formattedTime)) return false;
        if (current.times.size() == MAX_TIMES) current.times.remove(0);
        current.times.add(formattedTime);
        current.draft = "";
        current.state = State.DRAFT;
        return true;
    }

    private static boolean validTime(String text) {
        return text != null && text.length() <= MAX_TIME_LENGTH && !text.trim().isEmpty();
    }

    /**
     * One versioned preference value keeps the selection, drafts and history together. Binary
     * framing avoids delimiter collisions and preserves arbitrary draft text through XML storage.
     */
    Map<String, String> snapshot() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(nextId);
            out.writeInt(current.id);
            out.writeByte(entries.size());
            for (Entry entry : entries) {
                out.writeInt(entry.id);
                out.writeUTF((entry.state == State.CONFIRM ? State.STOPPED : entry.state).name());
                out.writeUTF(entry.draft);
                out.writeByte(entry.times.size());
                for (String time : entry.times) out.writeUTF(time);
            }
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return Collections.singletonMap(
                STORE_KEY, Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }

    static LocalThreads restore(Map<String, ?> prefs) {
        if (prefs == null) throw malformed();
        LocalThreads threads = new LocalThreads();
        if (prefs.isEmpty()) {
            threads.create();
            return threads;
        }
        Object value = prefs.get(STORE_KEY);
        if (prefs.size() != 1
                || !(value instanceof String)
                || ((String) value).length() > MAX_ENCODED_LENGTH) {
            throw malformed();
        }
        try (DataInputStream in =
                new DataInputStream(
                        new ByteArrayInputStream(Base64.getDecoder().decode((String) value)))) {
            threads.nextId = in.readInt();
            int selected = in.readInt();
            int count = in.readUnsignedByte();
            if (count == 0 || count > MAX_THREADS) throw malformed();
            int previousId = 0;
            for (int i = 0; i < count; i++) {
                int id = in.readInt();
                if (id <= previousId || id >= threads.nextId) throw malformed();
                previousId = id;
                Entry entry = new Entry(id);
                entry.state = State.valueOf(in.readUTF());
                entry.draft = in.readUTF();
                if (entry.state == State.CONFIRM
                        || entry.draft.length() > MAX_DRAFT
                        || (entry.state != State.DRAFT && entry.draft.trim().isEmpty())
                        || (entry.state == State.OFFLINE && entry.draft.equals("/time")))
                    throw malformed();
                int times = in.readUnsignedByte();
                if (times > MAX_TIMES) throw malformed();
                for (int j = 0; j < times; j++) {
                    String time = in.readUTF();
                    if (!validTime(time)) throw malformed();
                    entry.times.add(time);
                }
                threads.entries.add(entry);
                if (entry.id == selected) threads.current = entry;
            }
            if (in.read() != -1 || threads.current == null) throw malformed();
            return threads;
        } catch (IOException | IllegalArgumentException invalid) {
            // Never echo private preference contents or discard the store on a failed read.
            throw malformed();
        }
    }

    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("Invalid local thread store");
    }
}
