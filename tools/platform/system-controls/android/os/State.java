package android.os;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The simulated Android state: one "name=value" line per setting, in a file the test edits and
 * reads without going through the endpoint.
 */
public final class State {
    private static final Path FILE = Path.of(System.getProperty("state"));

    public static synchronized int get(String name) {
        try {
            for (String line : Files.readAllLines(FILE))
                if (line.startsWith(name + "="))
                    return Integer.parseInt(line.substring(name.length() + 1));
        } catch (IOException failed) {
            throw new IllegalStateException(failed);
        }
        throw new IllegalStateException(name);
    }

    public static boolean is(String name) {
        return get(name) != 0;
    }

    public static synchronized void put(String name, int value) {
        try {
            List<String> lines = new ArrayList<>(Files.readAllLines(FILE));
            lines.removeIf(line -> line.startsWith(name + "="));
            lines.add(name + "=" + value);
            Files.write(FILE, lines);
        } catch (IOException failed) {
            throw new IllegalStateException(failed);
        }
    }
}
