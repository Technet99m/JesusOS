package org.jesusos.phoneagent;

import java.util.Map;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/** The request rules of org.jesusos.system.v1, without any Android state of its own. */
final class SystemControls {
    /**
     * What Android reports at one moment, in the setting's own units. {@code min} and {@code max}
     * limit what can be written and never depend on the value. Android can hold another value, and
     * the mode then says why: "muted" for a volume of 0, "custom" for anything else.
     */
    static final class Reading {
        final int value;
        final int min;
        final int max;
        final String mode;

        /** Android is still on its way to another value. */
        final boolean changing;

        Reading(int value, int min, int max, String mode, boolean changing) {
            this.value = value;
            this.min = min;
            this.max = max;
            this.mode = mode;
            this.changing = changing;
            boolean outside = value < min || value > max;
            if (outside && !(mode.equals("custom") || (mode.equals("muted") && value == 0)))
                throw new IllegalStateException();
        }

        Reading(int value, int min, int max, String mode) {
            this(value, min, max, mode, false);
        }

        static Reading onOff(boolean on) {
            return new Reading(on ? 1 : 0, 0, 1, on ? "on" : "off");
        }
    }

    /**
     * One Android setting. Any method may throw if Android refuses to answer, and
     * UnsupportedOperationException if the phone does not have it.
     */
    interface Control {
        Reading read();

        /** Why it cannot be changed now, as an error code, or null. */
        String refusal();

        /**
         * Writes a value in range and waits until a read shows the outcome. Returns an error code
         * only if nothing was changed, or null.
         */
        String set(int value);
    }

    private final BooleanSupplier active;
    private final Map<String, Control> controls;

    /** Answers only while {@code active}, because the screen and its settings follow the user. */
    SystemControls(BooleanSupplier active, Map<String, Control> controls) {
        this.active = active;
        this.controls = controls;
    }

    /** Changes nothing once {@code gone}, because nobody would learn about it. */
    String answer(JSONObject request, BooleanSupplier gone) {
        try {
            return reply(request, gone).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private JSONObject reply(JSONObject request, BooleanSupplier gone) throws JSONException {
        Object name = request.opt("setting");
        Object value = request.opt("value");
        Control control = name instanceof String ? controls.get(name) : null;
        boolean set = "set".equals(request.opt("op"));
        if (control == null
                || !(set || "get".equals(request.opt("op")))
                || request.length() != (set ? 3 : 2)
                || (set && !(value instanceof Integer || value instanceof Long)))
            return error("invalid");
        Reading before;
        int target = 0;
        try {
            if (!active.getAsBoolean()) return error("locked");
            before = control.read();
            if (!set) return state(name, before);
            String refusal = control.refusal();
            if (refusal != null) return error(refusal);
            if (gone.getAsBoolean()) return error("cancelled");
            long wanted = ((Number) value).longValue();
            target = (int) Math.max(before.min, Math.min(before.max, wanted));
        } catch (UnsupportedOperationException missing) {
            return error("unsupported");
        } catch (RuntimeException unreadable) {
            return error("unavailable");
        }
        try {
            String refused = control.set(target);
            if (refused != null) return error(refused);
        } catch (SecurityException denied) {
            return error("denied");
        } catch (RuntimeException uncertain) {
            return error("unverified");
        }
        try {
            Reading after = control.read();
            // Android can drop a change without an error. Another value may be its own limit or
            // adaptive brightness, and the reply shows it. So does a change that is not over yet.
            boolean dropped =
                    after.value == before.value && after.value != target && !after.changing;
            return dropped ? error("unverified") : state(name, after);
        } catch (RuntimeException unreadable) {
            return error("unverified");
        }
    }

    private static JSONObject state(Object name, Reading reading) throws JSONException {
        return new JSONObject()
                .put("ok", true)
                .put("setting", name)
                .put("value", reading.value)
                .put("min", reading.min)
                .put("max", reading.max)
                .put("mode", reading.mode);
    }

    private static JSONObject error(String code) throws JSONException {
        return new JSONObject().put("ok", false).put("error", code);
    }
}
