package org.jesusos.wireguard;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Deterministic, in-memory backend. Devices change state only when a test says so. */
final class FakeBackend implements TunnelBackend {
    /** Calls in order, by tunnel ID only. */
    final List<String> calls = new ArrayList<>();

    final Map<TunnelPolicy.Attempt, TunnelProfile> devices = new IdentityHashMap<>();
    TunnelPolicy.Attempt last;
    TunnelPolicy.Capture capture;
    Events events;
    /** Method that throws, or null. The text imitates an error that echoes a secret. */
    String broken;

    String secret = "";
    /** Runs inside start, to exercise reports that arrive before it returns. */
    Runnable duringStart = () -> {};

    Runnable duringStop = () -> {};

    private void call(String method, String detail) {
        calls.add(method + " " + detail);
        if (method.equals(broken)) throw new IllegalStateException("echo " + secret);
    }

    @Override
    public void capture(TunnelPolicy.Capture plan) {
        List<String> ids = new ArrayList<>();
        for (TunnelPolicy.Config config : plan.reserved) ids.add(config.id);
        call("capture", ids.toString());
        capture = plan;
    }

    @Override
    public void start(TunnelPolicy.Attempt attempt, TunnelProfile profile, Events events) {
        last = attempt;
        this.events = events;
        call("start", profile.id);
        devices.put(attempt, profile);
        duringStart.run();
    }

    @Override
    public void stop(TunnelPolicy.Attempt attempt) {
        call("stop", attempt.id);
        duringStop.run();
        devices.remove(attempt);
    }

    void fail(TunnelPolicy.Attempt attempt) {
        devices.remove(attempt);
        events.failed(attempt);
    }
}
