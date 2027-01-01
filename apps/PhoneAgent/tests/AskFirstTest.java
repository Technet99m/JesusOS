package org.jesusos.phoneagent;

import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs on the host with any org.json implementation. */
public final class AskFirstTest {
    private static final Set<String> ALL =
            Set.of(AskFirst.MESSAGE, AskFirst.CALENDAR, AskFirst.SETTINGS);
    private static final AskFirst.App CHAT = new AskFirst.App("chat", "Chat", true, false, false);
    private static final AskFirst.App SOCIAL =
            new AskFirst.App("social", "Social", false, false, false);
    private static final AskFirst.App CALENDAR =
            new AskFirst.App("cal", "Calendar", false, true, false);
    private static final AskFirst.App SETTINGS =
            new AskFirst.App("settings", "Settings", false, false, true);

    public static void main(String[] args) throws JSONException {
        messages();
        events();
        settings();
        System.out.println("Ask-first checks passed");
    }

    private static void messages() throws JSONException {
        JSONObject chat =
                screen(
                        node("textview", "Anna", box(100, 40, 400, 80)),
                        node("button", "Attach photo", box(0, 900, 90, 960), "tap"),
                        field("Text message", "See you at 7", box(100, 900, 850, 960)),
                        node("view", "", box(880, 900, 980, 960), "tap"),
                        node("button", "Send SMS", box(880, 900, 980, 960), "tap"),
                        node("textview", "Send the keys", box(0, 300, 500, 350), "tap"));
        AskFirst.Ask ask = AskFirst.of(chat, CHAT, act("tap", 4), ALL);
        same("message", ask.kind);
        same("Message Anna?", ask.title);
        same("See you at 7", ask.text);
        same(2, ask.field);
        check(!ask.cut);
        // The same content is the same question. Any other text is a new one.
        same(ask.seen, AskFirst.of(chat, CHAT, act("tap", 4), ALL).seen);
        check(!ask.seen.equals(ask.with("See you at 8").seen));
        chat.getJSONArray("nodes").getJSONObject(2).put("text", "See you at 8");
        same(ask.with("See you at 8").seen, AskFirst.of(chat, CHAT, act("tap", 4), ALL).seen);

        // An unnamed button beside the text, the place of the button, and the keyboard's Send.
        check(AskFirst.of(chat, CHAT, act("tap", 3), ALL) != null);
        check(AskFirst.of(chat, CHAT, place("tapAt", 930, 930), ALL) != null);
        check(AskFirst.of(chat, CHAT, place("longPressAt", 930, 930), ALL) != null);
        check(AskFirst.of(chat, CHAT, act("imeEnter", 2), ALL) != null);
        // Not sending.
        check(AskFirst.of(chat, CHAT, act("tap", 1), ALL) == null);
        check(AskFirst.of(chat, CHAT, act("tap", 2), ALL) == null);
        check(AskFirst.of(chat, CHAT, act("tap", 5), ALL) == null);
        check(AskFirst.of(chat, CHAT, act("type", 2), ALL) == null);
        check(AskFirst.of(chat, CHAT, act("back", -1), ALL) == null);
        check(AskFirst.of(chat, CHAT, act("tap", 4), Set.of(AskFirst.CALENDAR)) == null);

        chat.getJSONArray("nodes").getJSONObject(2).put("textTruncated", true);
        check(AskFirst.of(chat, CHAT, act("tap", 4), ALL).cut);

        // Any app can have a Send button or a comment field.
        JSONObject post =
                screen(
                        field("Add a comment", "Nice", box(0, 800, 800, 900)),
                        node("view", "", box(820, 800, 980, 900), "tap"));
        check(AskFirst.of(post, SOCIAL, act("tap", 1), ALL) != null);
        JSONObject search =
                screen(
                        field("Search", "messages", box(0, 40, 800, 90)),
                        node("view", "", box(820, 40, 980, 90), "tap"));
        check(AskFirst.of(search, CHAT, act("tap", 1), ALL) == null);
        check(AskFirst.of(search, SOCIAL, act("imeEnter", 0), ALL) == null);
        JSONObject named =
                screen(node("button", "", box(0, 0, 10, 10), "tap").put("label", "Надіслати"));
        check(AskFirst.of(named, SOCIAL, act("tap", 0), ALL) != null);
    }

    private static void events() throws JSONException {
        JSONObject form =
                screen(
                        field("Title", "Dentist", box(100, 200, 900, 260)),
                        node("button", "Save", box(800, 40, 950, 90), "tap"),
                        node("button", "Time zone", box(100, 400, 900, 450), "tap"));
        AskFirst.Ask ask = AskFirst.of(form, CALENDAR, act("tap", 1), ALL);
        same("calendar", ask.kind);
        same("Save: Dentist", ask.text);
        // Leaving keeps the event in many calendars.
        check(AskFirst.of(form, CALENDAR, act("back", -1), ALL) != null);
        check(AskFirst.of(form, CALENDAR, act("launch", -1), ALL) != null);
        check(AskFirst.of(form, CALENDAR, act("tap", 0), ALL) == null);
        check(AskFirst.of(form, CALENDAR, act("tap", 2), ALL) == null);
        JSONObject event =
                screen(
                        node("textview", "Dentist", box(100, 100, 900, 140)),
                        node("button", "Delete", box(800, 40, 950, 90), "tap"));
        same("Delete: Dentist", AskFirst.of(event, CALENDAR, act("tap", 1), ALL).text);
        check(AskFirst.of(event, CALENDAR, act("back", -1), ALL) == null);
        check(AskFirst.of(event, CALENDAR, act("tap", 1), Set.of(AskFirst.MESSAGE)) == null);
    }

    private static void settings() throws JSONException {
        JSONObject page =
                screen(
                        node("linearlayout", "Dark theme", box(0, 100, 1000, 180), "tap"),
                        node("switch", "", box(850, 110, 950, 170))
                                .put("in", 0)
                                .put("state", new JSONArray().put("unchecked")),
                        node("linearlayout", "Display", box(0, 200, 1000, 280), "tap"),
                        node("seekbar", "Brightness", box(0, 300, 1000, 350), "tap"),
                        node("button", "Reset", box(0, 400, 300, 450), "tap"),
                        node("imagebutton", "Navigate up", box(0, 20, 90, 80), "tap"));
        AskFirst.Ask ask = AskFirst.of(page, SETTINGS, act("tap", 0), ALL);
        same("settings", ask.kind);
        same("Dark theme: off → on", ask.text);
        check(AskFirst.of(page, SETTINGS, act("tap", 2), ALL) == null);
        check(AskFirst.of(page, SETTINGS, act("tap", 3), ALL) != null);
        check(AskFirst.of(page, SETTINGS, place("swipe", 500, 320), ALL) != null);
        check(AskFirst.of(page, SETTINGS, act("tap", 4), ALL) != null);
        check(AskFirst.of(page, SETTINGS, act("tap", 5), ALL) == null);
        check(AskFirst.of(page, SETTINGS, place("tapAt", 500, 950), ALL) != null);
        check(AskFirst.of(page, SETTINGS, act("scrollDown", 2), ALL) == null);
        check(AskFirst.of(page, SETTINGS, act("tap", 0), Set.of(AskFirst.MESSAGE)) == null);
    }

    private static JSONObject act(String action, int node) throws JSONException {
        JSONObject out = new JSONObject().put("action", action);
        return node < 0 ? out : out.put("node", node);
    }

    private static JSONObject place(String action, int x, int y) throws JSONException {
        return new JSONObject().put("action", action).put("x", x).put("y", y);
    }

    private static JSONObject screen(JSONObject... nodes) throws JSONException {
        JSONArray all = new JSONArray();
        for (JSONObject node : nodes) all.put(node.put("id", all.length()));
        return new JSONObject().put("package", "app").put("title", "").put("nodes", all);
    }

    private static JSONObject field(String hint, String text, JSONArray box) throws JSONException {
        return node("edittext", text, box, "tap", "type")
                .put("hint", hint)
                .put("state", new JSONArray().put("editable"));
    }

    private static JSONObject node(String role, String text, JSONArray box, String... actions)
            throws JSONException {
        JSONArray can = new JSONArray();
        for (String action : actions) can.put(action);
        return new JSONObject()
                .put("role", role)
                .put("text", text)
                .put("box", box)
                .put("actions", can);
    }

    private static JSONArray box(int left, int top, int right, int bottom) {
        return new JSONArray().put(left).put(top).put(right).put(bottom);
    }

    private static void same(Object expected, Object actual) {
        if (!expected.equals(actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
