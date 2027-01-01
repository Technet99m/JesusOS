package org.jesusos.phoneagent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * The window of one action and everything in it, also what nobody listed or what is scrolled out of
 * view. Without the message field it tells whether a message the user has edited still goes to the
 * same place, with the same recipients and attachments. No Android code.
 */
final class Surroundings {
    private final String window;

    // The tree in reading order. Null ends a node.
    private final List<String> parts = new ArrayList<>();
    private final List<Integer> ids = new ArrayList<>();

    Surroundings(Object... window) {
        this.window = List.of(window).toString();
    }

    /** Returns its place, for {@link #list}. */
    int enter(String node) {
        parts.add(node);
        ids.add(-1);
        return parts.size() - 1;
    }

    /** The ID by which the model and {@link AskFirst} know this node. */
    void list(int place, int id) {
        ids.set(place, id);
    }

    void leave() {
        parts.add(null);
        ids.add(-1);
    }

    /** A digest of everything but this field and what is in it. All of it if the field is -1. */
    String without(int field) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            add(digest, window);
            int inside = 0;
            for (int i = 0; i < parts.size(); i++) {
                String part = parts.get(i);
                if (inside > 0 || field >= 0 && ids.get(i) == field) inside += part == null ? -1 : 1;
                else add(digest, part == null ? "" : part);
            }
            StringBuilder out = new StringBuilder();
            for (byte b : digest.digest()) out.append(String.format("%02x", b));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void add(MessageDigest digest, String part) {
        byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
        digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
        digest.update(bytes);
    }
}
