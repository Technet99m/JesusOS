package android.content.pm;

import java.util.Map;

public final class PackageManager {
    public static class NameNotFoundException extends Exception {
        private static final long serialVersionUID = 1;
    }

    private static final Map<String, String> LABELS =
            Map.of("com.chat", "Chat", "com.bank", "Bank", "com.news", "News");

    public ApplicationInfo getApplicationInfo(String name, int flags) throws NameNotFoundException {
        if (!LABELS.containsKey(name)) throw new NameNotFoundException();
        return new ApplicationInfo(name);
    }

    public CharSequence getApplicationLabel(ApplicationInfo app) {
        return LABELS.get(app.name);
    }
}
