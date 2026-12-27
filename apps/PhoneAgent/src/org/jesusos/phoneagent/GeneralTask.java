package org.jesusos.phoneagent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What one task may do in an ordinary app, and what must be on screen before it counts as done. It
 * knows no routes. {@link Observation} separately refuses private fields and other windows.
 */
final class GeneralTask {
    private final String task;
    private final Set<String> typed = new LinkedHashSet<>();
    private boolean acted, saved;

    GeneralTask(String task) {
        this.task = task;
    }

    /** Whether the task allows this action on a listed node. */
    boolean permits(JSONObject screen, int id, String action, String text) {
        JSONArray nodes = screen.optJSONArray("nodes");
        JSONObject node = nodes == null ? null : nodes.optJSONObject(id);
        if (node == null || !has(node, "actions", action)) return false;
        if (action.startsWith("scroll")) return true;
        List<String> labels = labels(nodes, id);
        if (has(node, "state", "editable")) {
            for (String label : labels) if (TaskText.privateField(label)) return false;
            return !"type".equals(action) || TaskText.supplied(task, text);
        }
        // Without a label there is no telling what a control does.
        if ("type".equals(action) || labels.isEmpty()) return false;
        for (String label : labels) {
            if (TaskText.userOnly(label) || TaskText.number(label)) return false;
            if (TaskText.save(label) && !TaskText.changes(task)) return false;
        }
        return true;
    }

    /** Records an action the app has confirmed. */
    void did(JSONObject screen, int id, String action, String text) {
        if (action.startsWith("scroll")) return;
        acted = true;
        if ("type".equals(action)) {
            typed.add(text);
            saved = false;
        } else if ("tap".equals(action)) {
            for (String label : labels(screen.optJSONArray("nodes"), id))
                saved |= TaskText.save(label);
        }
    }

    /** Checks the claimed result against a fresh observation. */
    boolean verified(JSONObject screen, String evidence) {
        if (!exact(screen, evidence, false)) return false;
        if (!acted && TaskText.changes(task)) return false;
        if (!TaskText.saves(task)) {
            for (String value : typed)
                if (!shown(screen, value, true) && !shown(screen, value, false)) return false;
            return true;
        }
        // Text still in an editor proves nothing. The saved details must show every value.
        if (typed.isEmpty() || !exact(screen, evidence, true)) return false;
        boolean contact = TaskText.savesContact(task);
        if (contact && !saved) return false;
        boolean relevant = false;
        List<String> values = new ArrayList<>(typed);
        if (contact) values.addAll(TaskText.details(task));
        for (String value : values) {
            if (shown(screen, value, true) || !shown(screen, value, false)) return false;
            relevant |= TaskText.shows(evidence, value);
        }
        return relevant;
    }

    private static boolean exact(JSONObject screen, String value, boolean fixed) {
        JSONArray nodes = screen.optJSONArray("nodes");
        for (int i = 0; !value.isBlank() && nodes != null && i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (fixed && has(node, "state", "editable")) continue;
            if (value.equals(node.optString("text")) || value.equals(node.optString("label")))
                return true;
        }
        return false;
    }

    private static boolean shown(JSONObject screen, String value, boolean editable) {
        JSONArray nodes = screen.optJSONArray("nodes");
        for (int i = 0; nodes != null && i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (has(node, "state", "editable") != editable) continue;
            if (TaskText.shows(node.optString("text"), value)
                    || (!editable && TaskText.shows(node.optString("label"), value))) return true;
        }
        return false;
    }

    /** The node's own words and those of its parts, but not of separate controls inside it. */
    private static List<String> labels(JSONArray nodes, int id) {
        List<String> found = new ArrayList<>();
        Set<Integer> parts = new LinkedHashSet<>();
        // A container always comes before its parts.
        for (int i = id; nodes != null && i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (i != id
                    && (!parts.contains(node.optInt("in", -1)) || has(node, "actions", "tap")))
                continue;
            parts.add(i);
            for (String key : new String[] {"text", "label", "hint"}) {
                String value = node.optString(key);
                // What a field contains is not its name.
                if (!value.isBlank() && !("text".equals(key) && has(node, "state", "editable")))
                    found.add(value);
            }
        }
        return found;
    }

    private static boolean has(JSONObject node, String key, String value) {
        JSONArray values = node == null ? null : node.optJSONArray(key);
        for (int i = 0; values != null && i < values.length(); i++)
            if (value.equals(values.optString(i))) return true;
        return false;
    }
}
