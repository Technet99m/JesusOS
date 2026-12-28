package org.jesusos.assistant;

import java.util.function.Function;

/** One preference per shortcut and route. Empty means to use the project's own default. */
final class ScenarioModels {
    enum Scenario {
        OVERLAY("overlay"),
        CAMERA("camera"),
        SUMMARIES("summaries");

        private final String id;

        Scenario(String id) {
            this.id = id;
        }

        String key(String route) {
            return id + "/" + (route.isEmpty() ? "phone" : "link/" + route);
        }
    }

    private final Function<String, String> read;

    ScenarioModels(Function<String, String> read) {
        this.read = read;
    }

    static String encode(String provider, String model) {
        return encode(provider, model, "");
    }

    static String encode(String provider, String model, String effort) {
        if (!provider.matches("[a-zA-Z0-9_-][a-zA-Z0-9_:-]{0,255}")
                || !model.matches("[a-zA-Z0-9_][a-zA-Z0-9_.:/+@-]{0,191}")
                || !effort.isEmpty() && !effort.matches("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,31}"))
            throw new IllegalArgumentException();
        // Keep the original representation when the provider picks the effort.
        return provider + "|" + model + (effort.isEmpty() ? "" : "|" + effort);
    }

    static String base(String value) {
        int split = value.indexOf('|', value.indexOf('|') + 1);
        return split < 0 ? value : value.substring(0, split);
    }

    static String effort(String value) {
        int split = value.indexOf('|', value.indexOf('|') + 1);
        return split < 0 ? "" : value.substring(split + 1);
    }

    static String label(String value) {
        if (value.isEmpty()) return "";
        String base = base(value);
        String effort = effort(value);
        int split = base.indexOf('|');
        return base.substring(split + 1)
                + " · "
                + base.substring(0, split)
                + (effort.isEmpty() ? "" : " · " + effort);
    }

    String chosen(Scenario scenario, String route) {
        return read.apply(scenario.key(route));
    }

    /** A reply has no new invocation. Don't change its thread even if preferences changed. */
    String selection(boolean invoked, boolean camera, String route, String current) {
        return invoked ? chosen(camera ? Scenario.CAMERA : Scenario.OVERLAY, route) : current;
    }
}
