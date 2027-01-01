package org.jesusos.phoneagent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * The only way from the agent runtime to a {@link DeviceAction}. The runtime also runs the agent's
 * shell, so a request is never proof of what the user wants. Whether to ask, what the user sees and
 * what then runs are all decided here. An approval is good for one call and never leaves this
 * process. No Android code.
 */
final class ActionBroker {
    interface Approval {
        /**
         * Waits for the user. Null only if they agreed to exactly this, just now. {@code call} says
         * which chat should show the question and proves nothing.
         */
        String ask(AskFirst.Ask ask, String call, BooleanSupplier gone);
    }

    interface Owner {
        /** The Android user this process belongs to. */
        int user();

        /** That user is in front and has unlocked the phone since it started. */
        boolean active();

        /** The screen is also on and unlocked, so that the user can answer. */
        boolean present();
    }

    static final int MAX_RESULT = 64 * 1024; // As in phone-mcp.
    private static final int MAX_TITLE = 160, MAX_APP = 200, MAX_TEXT = 4000;
    private static final long FRESH_MS = 10_000;
    private static final Pattern CALL = Pattern.compile("([0-9a-f]{64})?");
    private static final Pattern CONTENT = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern WORD = Pattern.compile("[a-z_]{1,20}");

    private final Map<String, DeviceAction> actions;
    private final Map<String, Consent> consents;
    private final Approval approval;
    private final Owner owner;
    private final LongSupplier clock;
    private final Object approved = new Object();

    ActionBroker(
            Map<String, DeviceAction> actions,
            Map<String, Consent> consents,
            Approval approval,
            Owner owner,
            LongSupplier clock) {
        this.actions = actions;
        this.consents = consents;
        this.approval = approval;
        this.owner = owner;
        this.clock = clock;
    }

    /** Answers one request. {@code gone} is true once its caller has hung up. */
    String answer(JSONObject request, BooleanSupplier gone) {
        JSONObject reply;
        try {
            try {
                reply = new JSONObject().put("ok", true).put("result", handle(request, gone));
            } catch (Refusal refused) {
                reply = new JSONObject().put("ok", false).put("error", refused.code);
                if (refused.code.equals("needs_consent")) reply.put("consents", missing(request));
            }
            String line = reply.toString();
            if (line.getBytes(StandardCharsets.UTF_8).length <= MAX_RESULT) return line;
            return "{\"ok\":false,\"error\":\"too_large\"}";
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * Takes one file for an {@link Upload}. The bytes come with a request of the agent, so this is
     * only for actions that change nothing the user would be asked about.
     */
    String take(JSONObject request, Upload.Source file) throws IOException {
        try {
            JSONObject reply;
            try {
                reply = new JSONObject().put("ok", true).put("result", upload(request, file));
            } catch (Refusal refused) {
                reply = new JSONObject().put("ok", false).put("error", refused.code);
                if (refused.code.equals("needs_consent")) reply.put("consents", missing(request));
            }
            return reply.toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private JSONObject upload(JSONObject request, Upload.Source file)
            throws Refusal, JSONException, IOException {
        Object name = request.opt("action"), args = request.opt("args");
        Object size = request.opt("size"), sha256 = request.opt("sha256");
        if (!"put".equals(request.opt("op"))
                || request.length() != 5
                || !(name instanceof String)
                || !(args instanceof JSONObject)
                || !(size instanceof Integer || size instanceof Long)
                || !(sha256 instanceof String && CONTENT.matcher((String) sha256).matches()))
            throw new Refusal("invalid");
        DeviceAction action = actions.get(name);
        if (!(action instanceof Upload) || !ActionPolicy.free((String) name))
            throw new Refusal("unknown");
        ready(action);
        try {
            return ((Upload) action)
                    .receive((JSONObject) args, ((Number) size).longValue(), (String) sha256, file);
        } catch (RuntimeException failed) {
            throw new Refusal("unavailable");
        }
    }

    private JSONObject handle(JSONObject request, BooleanSupplier gone)
            throws Refusal, JSONException {
        Object op = request.opt("op");
        if ("list".equals(op) && request.length() == 1) return list();
        boolean mayAsk = "request".equals(op);
        Object name = request.opt("action"), args = request.opt("args");
        Object call = request.opt("call");
        if (!(mayAsk || "run".equals(op))
                || request.length() != (mayAsk ? 4 : 3)
                || !(name instanceof String)
                || !(args instanceof JSONObject)
                || mayAsk && !(call instanceof String && CALL.matcher((String) call).matches()))
            throw new Refusal("invalid");
        DeviceAction action = actions.get(name);
        if (action == null) throw new Refusal("unknown");
        boolean free = ActionPolicy.free((String) name);
        if (!free && !mayAsk) throw new Refusal("approval_required");
        // One fixed copy, so that an action cannot see other arguments the second time.
        String fixed = canonical(args);
        Plan plan = plan(action, fixed);
        if (!plan.asks()) {
            // An action that isn't listed as free has to say what it does.
            if (!free) throw new Refusal("unavailable");
            if (plan.shows() && !owner.present()) throw new Refusal("locked");
            if (gone.getAsBoolean()) throw new Refusal("cancelled");
            return commit(plan, gone);
        }
        if (!mayAsk) throw new Refusal("approval_required");
        int user = owner.user();
        AskFirst.Ask ask = question((String) name, fixed, user, plan);
        String no = approval.ask(ask, (String) call, gone);
        if ("busy".equals(no) || "hidden".equals(no)) throw new Refusal(no); // Nobody could answer.
        boolean started = false;
        try {
            if (no != null) throw new Refusal(WORD.matcher(no).matches() ? no : "unavailable");
            long since = clock.getAsLong();
            synchronized (approved) {
                // Other apps and the user had time to change the target.
                Plan now = plan(action, fixed);
                if (!now.asks()
                        || owner.user() != user
                        || !question((String) name, fixed, user, now).seen.equals(ask.seen))
                    throw new Refusal("changed");
                if (!owner.present()) throw new Refusal("locked");
                if (clock.getAsLong() - since > FRESH_MS) throw new Refusal("unanswered");
                if (gone.getAsBoolean()) throw new Refusal("cancelled");
                started = true;
                return commit(now, gone);
            }
        } finally {
            if (!started) drop(action, fixed);
        }
    }

    private Plan plan(DeviceAction action, String args) throws Refusal, JSONException {
        ready(action);
        try {
            Plan plan = action.plan(new JSONObject(args));
            if (plan != null) return plan;
        } catch (RuntimeException failed) {
            // Planning changes nothing. Never log why, because it can contain arguments.
        }
        throw new Refusal("unavailable");
    }

    private void ready(DeviceAction action) throws Refusal {
        if (!owner.active()) throw new Refusal("locked");
        for (Consent consent : action.needs())
            if (!granted(consent)) throw new Refusal("needs_consent");
    }

    private static void drop(DeviceAction action, String args) throws JSONException {
        try {
            action.dropped(new JSONObject(args));
        } catch (RuntimeException failed) {
            // The refusal still reaches the agent.
        }
    }

    private static JSONObject commit(Plan plan, BooleanSupplier gone) throws Refusal {
        try {
            JSONObject result = plan.commit.run(gone);
            if (result != null) return result;
        } catch (JSONException | RuntimeException uncertain) {
            // It may have happened.
        }
        throw new Refusal("unverified");
    }

    private JSONObject list() throws JSONException {
        JSONArray all = new JSONArray();
        for (Map.Entry<String, DeviceAction> entry : actions.entrySet()) {
            JSONArray needs = new JSONArray();
            for (Consent consent : entry.getValue().needs())
                if (!granted(consent)) needs.put(consent.name);
            all.put(
                    new JSONObject()
                            .put("action", entry.getKey())
                            .put("about", entry.getValue().about())
                            .put("asks_user", !ActionPolicy.free(entry.getKey()))
                            .put("needs_consent", needs));
        }
        JSONArray access = new JSONArray();
        for (Consent consent : consents.values())
            access.put(describe(consent).put("granted", granted(consent)));
        return new JSONObject().put("actions", all).put("consents", access);
    }

    private JSONArray missing(JSONObject request) throws JSONException {
        JSONArray out = new JSONArray();
        for (Consent consent : actions.get(request.getString("action")).needs())
            if (!granted(consent)) out.put(describe(consent));
        return out;
    }

    private static JSONObject describe(Consent consent) throws JSONException {
        return new JSONObject().put("consent", consent.name).put("how", consent.how);
    }

    private static boolean granted(Consent consent) {
        try {
            return consent.granted.getAsBoolean();
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /** What the user sees. Its {@code seen} covers the action, its arguments and every fact. */
    private static AskFirst.Ask question(String name, String args, int user, Plan plan)
            throws Refusal {
        String title = visible(plan.title, false);
        String text = visible(plan.text, true);
        String app = visible(plan.app, false);
        if (title.isBlank() || text.isBlank()) throw new Refusal("unavailable");
        if (title.length() > MAX_TITLE || text.length() > MAX_TEXT || app.length() > MAX_APP)
            throw new Refusal("too_long");
        List<String> parts = new ArrayList<>(plan.facts);
        // With the original text, as a visible mark could also have been typed.
        parts.addAll(0, List.of(name, args, "" + user, plan.title, plan.text, plan.app));
        return new AskFirst.Ask(plan.kind, title, text, app, hash(parts), -1, false);
    }

    /** Shows characters that could hide or reorder what the user agrees to. */
    static String visible(String text, boolean lines) {
        StringBuilder out = new StringBuilder();
        text.codePoints()
                .forEach(
                        c -> {
                            if (lines && c == '\n' || !hidden(c)) out.appendCodePoint(c);
                            else out.append(String.format("<U+%04X>", c));
                        });
        return out.toString();
    }

    private static boolean hidden(int c) {
        // Blank letters, and the two joiners that emoji and some scripts need.
        if (c == 0x115f || c == 0x1160 || c == 0x2800 || c == 0x3164 || c == 0xffa0) return true;
        if (c == 0x200c || c == 0x200d) return false;
        switch (Character.getType(c)) {
            case Character.CONTROL:
            case Character.FORMAT:
            case Character.LINE_SEPARATOR:
            case Character.PARAGRAPH_SEPARATOR:
            case Character.SURROGATE:
            case Character.UNASSIGNED:
                return true;
            default:
                return false;
        }
    }

    /** The same text for the same arguments, whatever their order. */
    static String canonical(Object value) throws JSONException {
        StringBuilder out = new StringBuilder();
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            TreeSet<String> names = new TreeSet<>();
            // Some builds of this library return a raw iterator.
            for (Iterator<?> keys = object.keys(); keys.hasNext(); )
                names.add((String) keys.next());
            for (String name : names)
                out.append(out.length() == 0 ? "" : ",")
                        .append(JSONObject.quote(name))
                        .append(':')
                        .append(canonical(object.get(name)));
            return "{" + out + "}";
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++)
                out.append(i == 0 ? "" : ",").append(canonical(array.get(i)));
            return "[" + out + "]";
        }
        return value instanceof String ? JSONObject.quote((String) value) : value.toString();
    }

    private static String hash(List<String> parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(bytes);
            }
            StringBuilder out = new StringBuilder();
            for (byte b : digest.digest()) out.append(String.format("%02x", b));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
