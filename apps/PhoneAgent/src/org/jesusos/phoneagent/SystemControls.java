package org.jesusos.phoneagent;

import java.util.Map;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/** The request rules of org.jesusos.system.v1, without any Android state of its own. */
final class SystemControls {
    /** One Android setting in its own units. Any method may throw if Android refuses to answer. */
    interface Control {
        int min();

        int max();

        int value();

        String mode();

        /** Why it cannot be changed now, as an error code, or null. */
        String refusal();

        /** Writes a value in range and waits until a read shows the outcome. */
        void set(int value);
    }

    /** Asks the user first if they want that. Returns null to go ahead, or an error code. */
    interface Gate {
        String refusal(String setting, int from, int to, int max);
    }

    private final BooleanSupplier active;
    private final Gate gate;
    private final Map<String, Control> controls;

    /** Answers only while {@code active}, because the screen and its settings follow the user. */
    SystemControls(BooleanSupplier active, Gate gate, Map<String, Control> controls) {
        this.gate = gate;
        this.active = active;
        this.controls = controls;
    }

    String answer(JSONObject request) {
        try {
            return reply(request).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private JSONObject reply(JSONObject request) throws JSONException {
        Object name = request.opt("setting");
        Object value = request.opt("value");
        Control control = name instanceof String ? controls.get(name) : null;
        boolean set = "set".equals(request.opt("op"));
        if (control == null
                || !(set || "get".equals(request.opt("op")))
                || request.length() != (set ? 3 : 2)
                || (set && !(value instanceof Integer || value instanceof Long)))
            return error("invalid");
        int before;
        int target = 0;
        try {
            if (!active.getAsBoolean()) return error("locked");
            if (!set) return state(name, control);
            String refusal = control.refusal();
            if (refusal != null) return error(refusal);
            before = control.value();
            long wanted = ((Number) value).longValue();
            target = (int) Math.max(control.min(), Math.min(control.max(), wanted));
            if (target != before) {
                refusal = gate.refusal((String) name, before, target, control.max());
                if (refusal != null) return error(refusal);
                // The user may have taken a while.
                if (!active.getAsBoolean()) return error("locked");
                before = control.value();
            }
        } catch (RuntimeException unreadable) {
            return error("unavailable");
        }
        try {
            control.set(target);
        } catch (SecurityException denied) {
            return error("denied");
        } catch (RuntimeException uncertain) {
            return error("unverified");
        }
        try {
            JSONObject state = state(name, control);
            // Android can drop a change without an error. Another value may be its own limit or
            // adaptive brightness, and the reply shows it.
            int after = state.getInt("value");
            return after == before && after != target ? error("unverified") : state;
        } catch (RuntimeException unreadable) {
            return error("unverified");
        }
    }

    private static JSONObject state(Object name, Control control) throws JSONException {
        int value = control.value();
        int min = control.min();
        int max = control.max();
        if (value < min || value > max) throw new IllegalStateException();
        return new JSONObject()
                .put("ok", true)
                .put("setting", name)
                .put("value", value)
                .put("min", min)
                .put("max", max)
                .put("mode", control.mode());
    }

    private static JSONObject error(String code) throws JSONException {
        return new JSONObject().put("ok", false).put("error", code);
    }
}
