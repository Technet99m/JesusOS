package org.jesusos.phoneagent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs on the host with any org.json implementation. */
public final class GeneralTaskTest {
    private static final String ADD = "Add Jane Doe to Contacts with phone 555-010-1234";

    public static void main(String[] args) throws JSONException {
        GeneralTask open = new GeneralTask("Open Contacts");
        JSONObject home =
                screen(
                        node("text", "Contacts"),
                        node("label", "Create new contact", "tap"),
                        node("label", "Delete", "tap"),
                        node("", "", "tap"),
                        row(),
                        part(4, "Jane"),
                        part(4, "Send"));
        check(open.verified(home, "Contacts") && !open.verified(home, "Contact"));
        check(open.permits(home, 1, "tap", ""));
        check(!open.permits(home, 1, "longPress", ""));
        check(!open.permits(home, 2, "tap", ""));
        check(!open.permits(home, 3, "tap", ""));
        check(!open.permits(home, 4, "tap", ""));
        check(!open.permits(home, 99, "tap", "") && !open.permits(home, -1, "tap", ""));

        GeneralTask add = new GeneralTask(ADD);
        check(!add.verified(home, "Contacts"));
        JSONObject form =
                screen(
                        field("First name", ""),
                        field("Phone", ""),
                        node("text", "Save", "tap"),
                        field("User name", ""));
        check(add.permits(form, 0, "type", "Jane Doe") && !add.permits(form, 0, "type", "Bob"));
        check(!add.permits(form, 3, "type", "Jane"));
        check(add.permits(form, 2, "tap", "") && !open.permits(form, 2, "tap", ""));
        add.did(form, 0, "type", "Jane Doe");
        add.did(form, 1, "type", "555-010-1234");
        JSONObject saved = screen(node("text", "Jane Doe"), node("text", "(555) 010-1234", "tap"));
        check(!add.verified(saved, "Jane Doe")); // Not saved by this task.
        add.did(form, 2, "tap", "");
        check(add.verified(saved, "Jane Doe") && add.verified(saved, "(555) 010-1234"));
        check(!add.permits(saved, 1, "tap", ""));
        check(!add.verified(screen(node("text", "Jane Doe")), "Jane Doe"));
        JSONObject editing =
                screen(
                        field("Name", "Jane Doe"),
                        field("Phone", "(555) 010-1234"),
                        node("text", "Jane Doe"));
        check(!add.verified(editing, "Jane Doe"));

        GeneralTask forgot = new GeneralTask(ADD);
        forgot.did(form, 0, "type", "Jane Doe");
        forgot.did(form, 2, "tap", "");
        check(!forgot.verified(screen(node("text", "Jane Doe")), "Jane Doe"));
        System.out.println("General task checks passed");
    }

    private static JSONObject screen(JSONObject... nodes) throws JSONException {
        JSONArray list = new JSONArray();
        for (JSONObject node : nodes) list.put(node);
        return new JSONObject().put("nodes", list);
    }

    private static JSONObject node(String key, String value, String... actions)
            throws JSONException {
        JSONObject node = new JSONObject();
        if (!key.isEmpty()) node.put(key, value);
        JSONArray list = new JSONArray();
        for (String action : actions) list.put(action);
        return node.put("actions", list);
    }

    private static JSONObject row() throws JSONException {
        return node("", "", "tap");
    }

    private static JSONObject part(int container, String text) throws JSONException {
        return node("text", text).put("in", container);
    }

    private static JSONObject field(String hint, String text) throws JSONException {
        return node("text", text, "tap", "type")
                .put("hint", hint)
                .put("state", new JSONArray().put("editable"));
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
