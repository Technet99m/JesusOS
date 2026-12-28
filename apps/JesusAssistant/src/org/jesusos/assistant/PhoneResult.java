package org.jesusos.assistant;

/** Only the controller can confirm success. A failed model can also end the controller task. */
final class PhoneResult {
    static String message(String state, String runtime, boolean lab) {
        if ("success".equals(state)) return "Dark theme is on.";
        if ("cancelled".equals(state)) return "Stopped.";
        if ("signed_out".equals(runtime)) return "Open T3 Code and sign in before asking again.";
        if ("busy".equals(runtime))
            return "The agent is busy. Try again when the current request finishes.";
        if (!"running".equals(state)) return "Could not verify dark theme.";
        if (lab || "finished".equals(runtime)) return null;
        return "Couldn’t verify the result. The task won’t be repeated.";
    }
}
