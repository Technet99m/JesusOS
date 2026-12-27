package org.jesusos.draftbox;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Compares the files on disk with what a task should have left. Deliberately shares no code with
 * {@link Drafts}, so a fault there can't hide itself.
 */
final class SavedDrafts {
    private SavedDrafts() {}

    /**
     * Parses "none" or comma-separated {@code recipient:base64} pairs.
     *
     * @throws IllegalArgumentException for anything else, including empty or repeated drafts
     */
    static Map<String, byte[]> parse(String expected) {
        Map<String, byte[]> drafts = new HashMap<>();
        if ("none".equals(expected)) return drafts;
        if (expected == null) throw new IllegalArgumentException();
        for (String pair : expected.split(",", -1)) {
            String[] parts = pair.split(":", -1);
            if (parts.length != 2 || !parts[0].matches("[a-z_]+"))
                throw new IllegalArgumentException();
            byte[] text = Base64.getDecoder().decode(parts[1]);
            if (text.length == 0 || drafts.put(parts[0] + ".txt", text) != null)
                throw new IllegalArgumentException();
        }
        return drafts;
    }

    /** Whether exactly these drafts are saved, byte for byte, and nothing else is. */
    static boolean match(File files, Map<String, byte[]> expected) throws IOException {
        File directory = new File(files, "drafts");
        if (!directory.exists()) return expected.isEmpty();
        String[] names = directory.list();
        if (names == null) throw new IOException();
        if (names.length != expected.size()) return false;
        for (String name : names) {
            byte[] text = expected.get(name);
            if (text == null
                    || !Arrays.equals(text, Files.readAllBytes(new File(directory, name).toPath())))
                return false;
        }
        return true;
    }
}
