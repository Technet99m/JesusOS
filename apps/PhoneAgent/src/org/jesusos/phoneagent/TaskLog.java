package org.jesusos.phoneagent;

import java.util.LinkedHashMap;
import java.util.Map;

/** Claimed request IDs, oldest first. An ID stays claimed whatever happens to its task. */
final class TaskLog {
    static final int LIMIT = 256;
    private static final int ID = 36;
    private final Map<String, String> tasks = new LinkedHashMap<>();

    TaskLog(String saved) {
        for (String line : saved.split("\n"))
            if (line.length() > ID + 1) tasks.put(line.substring(0, ID), line.substring(ID + 1));
    }

    String state(String id) {
        return tasks.get(id);
    }

    /** The caller has checked that nothing is running, so an older running task was lost. */
    boolean claim(String id) {
        if (tasks.containsKey(id)) return false;
        recover();
        tasks.put(id, "running");
        if (tasks.size() > LIMIT) tasks.remove(tasks.keySet().iterator().next());
        return true;
    }

    /** Only the first outcome counts. */
    boolean finish(String id, String state) {
        return tasks.replace(id, "running", state);
    }

    void recover() {
        tasks.replaceAll((id, state) -> "running".equals(state) ? "failed" : state);
    }

    String save() {
        StringBuilder saved = new StringBuilder();
        tasks.forEach((id, state) -> saved.append(id).append(' ').append(state).append('\n'));
        return saved.toString();
    }
}
