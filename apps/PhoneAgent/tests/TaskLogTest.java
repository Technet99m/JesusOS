package org.jesusos.phoneagent;

import java.util.UUID;

public final class TaskLogTest {
    public static void main(String[] args) {
        String first = new UUID(0, 1).toString(), second = new UUID(0, 2).toString();
        TaskLog log = new TaskLog("");
        require(log.state(first) == null && !log.finish(first, "success"));
        require(log.claim(first) && !log.claim(first));

        // A restart keeps the claim but not the task.
        log = new TaskLog(log.save());
        require("running".equals(log.state(first)) && !log.claim(first));
        log.recover();
        require("failed".equals(log.state(first)) && !log.claim(first));

        require(log.claim(second) && log.finish(second, "success"));
        require(!log.finish(second, "cancelled"));
        log = new TaskLog(log.save());
        log.recover();
        require("success".equals(log.state(second)) && !log.claim(second));

        // A lost task cannot stay running next to a new one.
        String lost = new UUID(0, 3).toString();
        require(log.claim(lost) && log.claim(new UUID(0, 4).toString()));
        require("failed".equals(log.state(lost)));

        for (int i = 5; i <= TaskLog.LIMIT + 1; i++) log.claim(new UUID(0, i).toString());
        log = new TaskLog(log.save());
        require(log.state(first) == null && "success".equals(log.state(second)));
        require("running".equals(log.state(new UUID(0, TaskLog.LIMIT + 1).toString())));
        System.out.println("Task log checks passed");
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
