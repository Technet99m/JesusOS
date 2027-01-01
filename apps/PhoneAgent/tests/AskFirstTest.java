package org.jesusos.phoneagent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs on the host with any org.json implementation. */
public final class AskFirstTest {
    private static final AskFirst.App CHAT = new AskFirst.App("chat", "Chat", true, false, false, false, true);
    private static final AskFirst.App SOCIAL =
            new AskFirst.App("social", "Social", false, false, false, false, true);
    private static final AskFirst.App CALENDAR =
            new AskFirst.App("cal", "Calendar", false, true, false, false, true);
    private static final AskFirst.App SETTINGS =
            new AskFirst.App("settings", "Settings", false, false, true, false, true);

    private static final AskFirst.App STORE =
            new AskFirst.App("store", "Store", false, false, false, true, true);

    public static void main(String[] args) throws JSONException {
        messages();
        events();
        settings();
        irreversible();
        unclear();
        permits();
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
        AskFirst.Ask ask = AskFirst.of(chat, CHAT, act("tap", 4));
        same("message", ask.kind);
        same("Message Anna?", ask.title);
        same("See you at 7", ask.text);
        same(2, ask.field);
        check(!ask.cut);
        // The same content is the same question. Any other text is a new one.
        same(ask.seen, AskFirst.of(chat, CHAT, act("tap", 4)).seen);
        check(!ask.seen.equals(ask.with("See you at 8").seen));
        chat.getJSONArray("nodes").getJSONObject(2).put("text", "See you at 8");
        same(ask.with("See you at 8").seen, AskFirst.of(chat, CHAT, act("tap", 4)).seen);

        // An unnamed button beside the text, the place of the button, and the keyboard's Send.
        check(AskFirst.of(chat, CHAT, act("tap", 3)) != null);
        check(AskFirst.of(chat, CHAT, place("tapAt", 930, 930)) != null);
        check(AskFirst.of(chat, CHAT, place("longPressAt", 930, 930)) != null);
        check(AskFirst.of(chat, CHAT, act("imeEnter", 2)) != null);
        // Not sending.
        check(AskFirst.of(chat, CHAT, act("tap", 1)) == null);
        check(AskFirst.of(chat, CHAT, act("tap", 2)) == null);
        check(AskFirst.of(chat, CHAT, act("tap", 5)) == null);
        check(AskFirst.of(chat, CHAT, act("type", 2)) == null);
        check(AskFirst.of(chat, CHAT, act("back", -1)) == null);

        chat.getJSONArray("nodes").getJSONObject(2).put("textTruncated", true);
        check(AskFirst.of(chat, CHAT, act("tap", 4)).cut);

        // Any app can have a Send button or a comment field.
        JSONObject post =
                screen(
                        field("Add a comment", "Nice", box(0, 800, 800, 900)),
                        node("view", "", box(820, 800, 980, 900), "tap"));
        check(AskFirst.of(post, SOCIAL, act("tap", 1)) != null);
        JSONObject search =
                screen(
                        field("Search", "messages", box(0, 40, 800, 90)),
                        node("view", "", box(820, 40, 980, 90), "tap"));
        // No message, but a button without a name.
        same("unclear", AskFirst.of(search, CHAT, act("tap", 1)).kind);
        check(AskFirst.of(search, SOCIAL, act("imeEnter", 0)) == null);
        JSONObject named =
                screen(node("button", "", box(0, 0, 10, 10), "tap").put("label", "Надіслати"));
        check(AskFirst.of(named, SOCIAL, act("tap", 0)) != null);
    }

    private static void events() throws JSONException {
        JSONObject form =
                screen(
                        field("Title", "Dentist", box(100, 200, 900, 260)),
                        node("button", "Save", box(800, 40, 950, 90), "tap"),
                        node("button", "Time zone", box(100, 400, 900, 450), "tap"),
                        node("textview", "Add guests", box(100, 500, 900, 550)));
        // An event of one's own can be changed back.
        check(AskFirst.of(form, CALENDAR, act("tap", 1)) == null);
        check(AskFirst.of(form, CALENDAR, act("back", -1)) == null);
        check(AskFirst.of(form, CALENDAR, act("tap", 2)) == null);
        // Guests can get an invitation.
        form.getJSONArray("nodes").getJSONObject(3).put("text", "anna@example.org");
        AskFirst.Ask ask = AskFirst.of(form, CALENDAR, act("tap", 1));
        same("calendar", ask.kind);
        same("Save: Dentist", ask.text);
        // Leaving keeps the event in many calendars.
        check(AskFirst.of(form, CALENDAR, act("back", -1)) != null);
        check(AskFirst.of(form, CALENDAR, act("launch", -1)) != null);
        check(AskFirst.of(form, CALENDAR, act("tap", 0)) == null);
        JSONObject event =
                screen(
                        node("textview", "Dentist", box(100, 100, 900, 140)),
                        node("button", "Delete", box(800, 40, 950, 90), "tap"),
                        node("button", "Maybe", box(400, 900, 600, 950), "tap"));
        same("Delete: Dentist", AskFirst.of(event, CALENDAR, act("tap", 1)).text);
        same("delete", AskFirst.of(event, CALENDAR, act("tap", 1)).kind);
        same("calendar", AskFirst.of(event, CALENDAR, act("tap", 2)).kind);
        check(AskFirst.of(event, CALENDAR, act("back", -1)) == null);
    }

    private static void settings() throws JSONException {
        JSONObject page =
                screen(
                        entry("Dark theme", 160),
                        toggle(0, "unchecked"),
                        entry("Display", 240),
                        node("seekbar", "Brightness level", box(0, 300, 1000, 350), "tap"),
                        node("button", "Reset", box(0, 400, 300, 450), "tap"),
                        node("imagebutton", "Navigate up", box(0, 20, 90, 80), "tap"),
                        entry("Use location", 500),
                        toggle(6, "checked"),
                        entry("Something new", 600),
                        toggle(8, "unchecked"),
                        entry("Use Wi-Fi", 700),
                        toggle(10, "unchecked"),
                        entry("Use Bluetooth", 800),
                        toggle(12, "checked"),
                        entry("Wi-Fi scanning for location", 900),
                        toggle(14, "checked"));
        // How the phone looks and sounds, and its known connections.
        for (int ordinary : new int[] {0, 2, 3, 5, 10, 12})
            check(AskFirst.of(page, SETTINGS, act("tap", ordinary)) == null);
        check(AskFirst.of(page, SETTINGS, drag(500, 320, 700, 320)) == null);
        check(AskFirst.of(page, SETTINGS, act("scrollDown", 2)) == null);
        check(AskFirst.of(page, SETTINGS, drag(500, 620, 500, 120)) == null);
        AskFirst.Ask ask = AskFirst.of(page, SETTINGS, act("tap", 6));
        same("access", ask.kind);
        same("Use location: on → off", ask.text);
        same("access", AskFirst.of(page, SETTINGS, act("tap", 14)).kind);
        // Nobody knows what this one is.
        ask = AskFirst.of(page, SETTINGS, act("tap", 8));
        same("settings", ask.kind);
        same("Something new: off → on", ask.text);
        same("delete", AskFirst.of(page, SETTINGS, act("tap", 4)).kind);
        same("unclear", AskFirst.of(page, SETTINGS, place("tapAt", 500, 990)).kind);

        // An ordinary name on a page about security doesn't help.
        JSONObject lock = screen(entry("Sound", 200), toggle(0, "checked"));
        check(AskFirst.of(lock, SETTINGS, act("tap", 0)) == null);
        lock.put("title", "Lock screen");
        same("access", AskFirst.of(lock, SETTINGS, act("tap", 0)).kind);

        JSONObject internet =
                screen(
                        entry("Home", 200),
                        part(0, "Saved"),
                        entry("Cafe", 300),
                        entry("Network preferences", 400));
        internet.put("title", "Internet");
        check(AskFirst.of(internet, SETTINGS, act("tap", 0)) == null);
        same("pair", AskFirst.of(internet, SETTINGS, act("tap", 2)).kind);
        check(AskFirst.of(internet, SETTINGS, act("tap", 3)) == null);
        JSONObject pair = screen(entry("Headset", 200));
        pair.put("title", "Pair new device");
        same("pair", AskFirst.of(pair, SETTINGS, act("tap", 0)).kind);
        JSONObject devices = screen(entry("Pair new device", 200));
        check(AskFirst.of(devices, SETTINGS, act("tap", 0)) == null);
        JSONObject dialog = screen(button("Pair", 800), button("Uninstall", 850), button("Turn off", 900));
        same("pair", AskFirst.of(dialog, SETTINGS, act("tap", 0)).kind);
        same("app", AskFirst.of(dialog, SETTINGS, act("tap", 1)).kind);
        same("settings", AskFirst.of(dialog, SETTINGS, act("tap", 2)).kind);
    }

    private static void irreversible() throws JSONException {
        for (String[] each :
                new String[][] {
                    {"Buy now", "buy"}, {"Pay $4.99", "buy"}, {"Оплатити", "buy"},
                    {"Jetzt kaufen", "buy"}, {"Delete forever", "delete"}, {"Empty trash", "delete"},
                    {"Видалити", "delete"}, {"Supprimer", "delete"}, {"Clear all data", "delete"},
                    {"Install", "app"}, {"Uninstall", "app"}, {"Force stop", "app"},
                    {"Allow", "access"}, {"While using the app", null}, {"Sign in", "account"},
                    {"Log out", "account"}, {"Add account", "account"}, {"Link a device", "pair"},
                    {"Video call", "call"}, {"Calls", null}, {"Open", null}, {"Play", null},
                    {"Payments", null}, {"Library", null}, {"Post", "message"}, {"12", null},
                    {"Calendar", null}, {"Clear", null}
                }) {
            AskFirst.Ask ask = AskFirst.of(screen(button(each[0], 500)), SOCIAL, act("tap", 0));
            if (each[1] == null) check(ask == null);
            else same(each[1], ask.kind);
        }
        check(AskFirst.of(screen(button("Update", 500)), SOCIAL, act("tap", 0)) == null);
        same("app", AskFirst.of(screen(button("Update", 500)), STORE, act("tap", 0)).kind);
        same("app", AskFirst.of(screen(button("4,99 €", 500)), STORE, act("tap", 0)).kind);

        // The button says OK. The dialog says what for.
        JSONObject dialog =
                screen(
                        node("textview", "Delete 3 photos?", box(100, 300, 900, 340)),
                        node("textview", "This can’t be undone.", box(100, 350, 900, 390)),
                        button("Cancel", 500),
                        button("OK", 500));
        check(AskFirst.of(dialog, SOCIAL, act("tap", 2)) == null);
        AskFirst.Ask ask = AskFirst.of(dialog, SOCIAL, act("tap", 3));
        same("delete", ask.kind);
        same("OK: Delete 3 photos?\nThis can’t be undone.", ask.text);
        JSONObject harmless =
                screen(node("textview", "Sorted by name", box(100, 300, 900, 340)), button("OK", 500));
        check(AskFirst.of(harmless, SOCIAL, act("tap", 1)) == null);

        // An app's own switches.
        JSONObject own =
                screen(
                        entry("Private account", 200),
                        toggle(0, "checked"),
                        entry("Shuffle", 300),
                        toggle(2, "checked"));
        same("access", AskFirst.of(own, SOCIAL, act("tap", 0)).kind);
        check(AskFirst.of(own, SOCIAL, act("tap", 2)) == null);
        AskFirst.App sums = new AskFirst.App("com.android.calculator2", "Calculator", false, false, false, false, true);
        check(AskFirst.of(screen(button("delete", 500)), sums, act("tap", 0)) == null);
    }

    private static void unclear() throws JSONException {
        JSONObject page =
                screen(
                        node("imagebutton", "", box(900, 40, 980, 90), "tap"),
                        button("✓", 300),
                        button("削除", 400),
                        node("textview", "Title", box(100, 100, 900, 140)),
                        entry("Inbox item", 600),
                        node("imageview", "", box(0, 700, 1000, 900)),
                        node("linearlayout", "", box(0, 20, 400, 60), "tap"),
                        field("Notes", "", box(0, 20, 400, 60)).put("in", 6));
        AskFirst.Ask ask = AskFirst.of(page, SOCIAL, act("tap", 0));
        same("unclear", ask.kind);
        check(ask.text.contains("94%"));
        for (int node : new int[] {1, 2})
            same("unclear", AskFirst.of(page, SOCIAL, act("tap", node)).kind);
        same("unclear", AskFirst.of(page, SOCIAL, place("tapAt", 500, 800)).kind);
        same("unclear", AskFirst.of(page, SOCIAL, place("tapAt", 500, 950)).kind);
        check(AskFirst.of(page, SOCIAL, place("tapAt", 500, 640)) == null);
        check(AskFirst.of(page, SOCIAL, act("tap", 4)) == null);
        check(AskFirst.of(page, SOCIAL, act("tap", 6)) == null);
        // A swipe over an entry can delete it. One along the list only scrolls.
        same("unclear", AskFirst.of(page, SOCIAL, drag(900, 640, 100, 640)).kind);
        check(AskFirst.of(page, SOCIAL, drag(500, 640, 500, 100)) == null);
        // Without the words of the phone's language a button means nothing here.
        AskFirst.App foreign = new AskFirst.App("social", "Social", false, false, false, false, false);
        same("unclear", AskFirst.of(screen(button("Sil", 500)), foreign, act("tap", 0)).kind);
        check(!AskFirst.reads("tr") && AskFirst.reads("uk"));
        JSONObject form = screen(field("Amount", "20", box(0, 100, 900, 160)));
        same("unclear", AskFirst.of(form, SOCIAL, act("imeEnter", 0)).kind);
    }

    private static void permits() throws JSONException {
        JSONObject page = screen(button("Delete", 500));
        JSONObject tap = act("tap", 0), again = act("tap", 0);
        AskFirst.Ask ask = AskFirst.of(page, SOCIAL, tap), same = AskFirst.of(page, SOCIAL, again);
        same(ask.seen, same.seen);
        Permit permit = new Permit();
        check(permit.take(null, tap, 0));
        check(!permit.take(ask, tap, 0));
        permit.accept(ask, tap, 0);
        check(permit.take(ask, tap, 1));
        // Used up, so an identical action needs an OK of its own.
        check(!permit.take(ask, tap, 2));
        permit.accept(ask, tap, 0);
        check(!permit.take(same, again, 1));
        check(!permit.take(ask, tap, 1));
        permit.accept(ask, tap, 0);
        check(!permit.take(ask, tap, 120_000));
        AskFirst.Ask other = AskFirst.of(screen(button("Delete all", 500)), SOCIAL, tap);
        permit.accept(ask, tap, 0);
        check(!permit.take(other, tap, 1));

        // The user's own wording, for the next action only.
        AskFirst.Ask message = new AskFirst.Ask("message", "", "Hi", "Chat", "Send", 2, false);
        permit.edit(message, "Hello", 0);
        check(!permit.take(message, again, 1));
        permit.edit(message, "Hello", 0);
        check(permit.take(message.with("Hello"), again, 1));
        check(!permit.take(message.with("Hello"), again, 2));
        permit.edit(message, "Hello", 0);
        check(permit.take(null, again, 1));
        check(!permit.take(message.with("Hello"), again, 2));
        permit.edit(message, "Hello", 0);
        permit.drop();
        check(!permit.take(message.with("Hello"), again, 1));
    }

    private static JSONObject button(String text, int top) throws JSONException {
        return node("button", text, box(100, top, 900, top + 40), "tap");
    }

    private static JSONObject entry(String text, int top) throws JSONException {
        return node("linearlayout", text, box(0, top, 1000, top + 80), "tap");
    }

    private static JSONObject toggle(int in, String state) throws JSONException {
        return node("switch", "", box(850, 0, 950, 1))
                .put("in", in)
                .put("state", new JSONArray().put(state));
    }

    private static JSONObject part(int in, String text) throws JSONException {
        return node("textview", text, box(0, 0, 1, 1)).put("in", in);
    }

    private static JSONObject drag(int x, int y, int x2, int y2) throws JSONException {
        return place("swipe", x, y).put("x2", x2).put("y2", y2);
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
