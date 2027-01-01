package android.content;

import java.util.HashSet;
import java.util.Set;

/** One file, with only the calls that AppExclusions makes. */
public final class SharedPreferences {
    private final Set<String> names = new HashSet<>();

    public synchronized boolean contains(String name) {
        return names.contains(name);
    }

    public Editor edit() {
        return new Editor();
    }

    public final class Editor {
        private final Set<String> changed = new HashSet<>(names);

        public Editor putBoolean(String name, boolean value) {
            changed.add(name);
            return this;
        }

        public Editor remove(String name) {
            changed.remove(name);
            return this;
        }

        public boolean commit() {
            synchronized (SharedPreferences.this) {
                names.clear();
                names.addAll(changed);
            }
            return true;
        }
    }
}
