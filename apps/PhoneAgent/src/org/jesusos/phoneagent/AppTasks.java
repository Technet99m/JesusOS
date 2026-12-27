package org.jesusos.phoneagent;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which app each Android task was opened for, and which apps that app handed off to in it.
 * Launching an app can resume a picker that was left on top of its task. The picker's package alone
 * can't show that it belongs there.
 */
final class AppTasks {
    static final int NONE = -1;
    private static final int MAX_TASKS = 64;

    private static final Pattern TASK =
            Pattern.compile("(\\d{1,9}), type=TYPE_APPLICATION, .*", Pattern.DOTALL);

    /** What it means that another allowed app is in front after a launch. */
    enum Front {
        /** A picker seen earlier in the launched app's own task. */
        RESUMED,
        /** The launch was slow or failed, or can't be told apart from that. */
        WINDOW,
        /** The launch brought up another app's screen that can't be confirmed. */
        HANDOFF
    }

    private static final class Task {
        final String owner;
        final Set<String> handoffs = new HashSet<>();

        Task(String owner) {
            this.owner = owner;
        }
    }

    private final Map<Integer, Task> known = new LinkedHashMap<>();

    /**
     * The task in the description of this app window, or NONE if it has none or Android's format
     * changed. The ID has no public getter. The title comes before the display and is untrusted, so
     * only the last field counts, and no display may follow it.
     */
    static int id(String window, int windowId) {
        String key = ", id=" + windowId + ", taskId=";
        int at = window.lastIndexOf(", taskId=");
        int start = at + ", taskId=".length();
        if (at < 0
                || !window.substring(0, start).endsWith(key)
                || window.indexOf(", displayId=", start) >= 0) return NONE;
        Matcher task = TASK.matcher(window.substring(start));
        return task.matches() ? Integer.parseInt(task.group(1)) : NONE;
    }

    /** Call once the launched app itself is in front. The first owner of a task stays. */
    synchronized void opened(String app, int task) {
        if (task < 0 || known.containsKey(task)) return;
        if (known.size() >= MAX_TASKS) known.remove(known.keySet().iterator().next());
        known.put(task, new Task(app));
    }

    /** Call once an action has put this allowed app in front. Unknown tasks are ignored. */
    synchronized void handedOff(String front, int task) {
        Task in = known.get(task);
        if (in != null && !in.owner.equals(front)) in.handoffs.add(front);
    }

    synchronized boolean owns(String app, int task) {
        Task in = known.get(task);
        return in != null && in.owner.equals(app);
    }

    /**
     * Judges another allowed app in front after a launch.
     *
     * @param app the launched app
     * @param front the app in front, and whether it offers a picker
     * @param task the task in front
     * @param from the task in front before the launch
     */
    synchronized Front front(String app, String front, boolean picker, int task, int from) {
        if (picker && owns(app, task) && known.get(task).handoffs.contains(front))
            return Front.RESUMED;
        return task == NONE || task == from ? Front.WINDOW : Front.HANDOFF;
    }
}
