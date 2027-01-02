package org.jesusos.phoneagent;

import org.json.JSONObject;

import java.util.List;

/**
 * One typed operation a local agent can ask for. Add it in {@link DeviceActions}. It waits for the
 * user unless {@link ActionPolicy} lists its name. Any worker thread can call it, also at the same
 * time as other actions.
 */
interface DeviceAction {
    /** For the model: what it does, its arguments and its own error codes. */
    String about();

    /** What the user has to turn on first. The broker refuses the action until all are granted. */
    default List<Consent> needs() {
        return List.of();
    }

    /**
     * Checks the arguments and finds the exact target. It must change nothing. The broker calls it
     * again after the user's approval, and only the same plan may run.
     */
    Plan plan(JSONObject args) throws Refusal;

    /** The user was asked, but no commit started. Delete what was prepared for these arguments. */
    default void dropped(JSONObject args) {}
}
