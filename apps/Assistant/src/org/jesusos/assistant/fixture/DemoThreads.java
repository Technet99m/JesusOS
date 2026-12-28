package org.jesusos.assistant.fixture;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One foreground simulation at a time. Only an explicit send can start work. */
final class DemoThreads {
    static final int MAX_CHATS = 8;
    static final int MAX_TURNS = 16;
    static final int MAX_DRAFT = 512;

    enum Destination {
        PHONE,
        SIMULATED_FARM
    }

    enum State {
        READY,
        RUNNING,
        STOPPED,
        PAUSED,
        OFFLINE
    }

    static final class Turn {
        final String prompt;
        final String reply;

        Turn(String prompt, String reply) {
            this.prompt = prompt;
            this.reply = reply;
        }
    }

    static final class Chat {
        final int id;
        final Destination destination;
        final List<Turn> turns = new ArrayList<>();
        String draft = "";
        State state = State.READY;

        Chat(int id, Destination destination) {
            this.id = id;
            this.destination = destination;
        }
    }

    final List<Chat> chats = new ArrayList<>();
    Chat current;
    boolean offline;
    private int nextId = 1;
    private Object pending;

    void create(Destination destination) {
        if (chats.size() >= MAX_CHATS) {
            throw new IllegalStateException("Thread limit reached");
        }
        Chat chat = new Chat(nextId++, destination);
        chats.add(chat);
        select(chat);
    }

    void select(Chat chat) {
        if (chat != null && !chats.contains(chat)) {
            throw new IllegalArgumentException("Unknown thread");
        }
        if (current != chat) {
            pause();
            current = chat;
        }
    }

    void deleteCurrent() {
        chats.remove(current);
        select(null);
    }

    void edit(String draft) {
        if (pending != null || draft.length() > MAX_DRAFT || current.turns.size() >= MAX_TURNS) {
            throw new IllegalStateException("Cannot edit this draft");
        }
        current.draft = draft;
        current.state = State.READY;
    }

    Object send() {
        if (pending != null
                || current.draft.trim().isEmpty()
                || current.turns.size() >= MAX_TURNS) {
            return null;
        }
        if (offline) {
            current.state = State.OFFLINE;
            return null;
        }
        current.state = State.RUNNING;
        pending = new Object();
        return pending;
    }

    // Tokens are process-local. A delayed reply can never finish a retry or another thread.
    boolean complete(Object token, String reply) {
        if (token == null || token != pending) {
            return false;
        }
        current.turns.add(new Turn(current.draft, reply));
        current.draft = "";
        cancel(State.READY);
        return true;
    }

    void setOffline(boolean value) {
        offline = value;
        if (offline) {
            cancel(State.OFFLINE);
        }
    }

    void stop() {
        cancel(State.STOPPED);
    }

    void pause() {
        cancel(State.PAUSED);
    }

    private void cancel(State state) {
        if (pending != null) {
            pending = null;
            current.state = state;
        }
    }

    // The whole bounded snapshot is applied in a single private preferences edit.
    Map<String, String> snapshot() {
        Map<String, String> values = new HashMap<>();
        values.put("next", String.valueOf(nextId));
        values.put("selected", String.valueOf(chats.indexOf(current)));
        values.put("count", String.valueOf(chats.size()));
        values.put("offline", String.valueOf(offline));
        for (int i = 0; i < chats.size(); i++) {
            Chat chat = chats.get(i);
            String key = i + ".";
            values.put(key + "id", String.valueOf(chat.id));
            values.put(key + "destination", chat.destination.name());
            values.put(key + "draft", chat.draft);
            values.put(key + "state", chat.state.name());
            values.put(key + "count", String.valueOf(chat.turns.size()));
            for (int j = 0; j < chat.turns.size(); j++) {
                Turn turn = chat.turns.get(j);
                values.put(key + "prompt." + j, turn.prompt);
                values.put(key + "reply." + j, turn.reply);
            }
        }
        return values;
    }

    static DemoThreads restore(Map<String, ?> values) {
        DemoThreads book = new DemoThreads();
        if (values.isEmpty()) {
            return book;
        }
        book.nextId = Integer.parseInt(read(values, "next"));
        book.offline = Boolean.parseBoolean(read(values, "offline"));
        int count = Integer.parseInt(read(values, "count"));
        if (count < 0 || count > MAX_CHATS) {
            throw new IllegalArgumentException("Invalid thread count");
        }
        for (int i = 0; i < count; i++) {
            String key = i + ".";
            Chat chat =
                    new Chat(
                            Integer.parseInt(read(values, key + "id")),
                            Destination.valueOf(read(values, key + "destination")));
            chat.draft = read(values, key + "draft");
            State state = State.valueOf(read(values, key + "state"));
            chat.state = state == State.RUNNING ? State.PAUSED : state;
            int turns = Integer.parseInt(read(values, key + "count"));
            if (turns < 0 || turns > MAX_TURNS || chat.draft.length() > MAX_DRAFT) {
                throw new IllegalArgumentException("Invalid thread contents");
            }
            for (int j = 0; j < turns; j++) {
                chat.turns.add(
                        new Turn(
                                read(values, key + "prompt." + j),
                                read(values, key + "reply." + j)));
            }
            book.chats.add(chat);
        }
        int selected = Integer.parseInt(read(values, "selected"));
        if (selected < -1 || selected >= count) {
            throw new IllegalArgumentException("Invalid selection");
        }
        book.current = selected == -1 ? null : book.chats.get(selected);
        return book;
    }

    private static String read(Map<String, ?> values, String key) {
        Object value = values.get(key);
        if (!(value instanceof String)) {
            throw new IllegalArgumentException("Malformed thread data");
        }
        return (String) value;
    }
}
