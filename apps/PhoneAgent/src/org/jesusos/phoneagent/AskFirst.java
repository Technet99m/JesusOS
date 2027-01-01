package org.jesusos.phoneagent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Decides whether an action has to wait for the user: sending a message, changing the calendar or
 * changing a setting. It only sees what is on the screen, so an unclear control next to a written
 * message counts as its Send button. No Android code.
 */
final class AskFirst {
    static final String MESSAGE = "message", CALENDAR = "calendar", SETTINGS = "settings";

    /** What kind of app is in front, as Android knows it and not by its name. */
    static final class App {
        final String name, label;
        final boolean messages, calendar, settings;

        App(String name, String label, boolean messages, boolean calendar, boolean settings) {
            this.name = name;
            this.label = label;
            this.messages = messages;
            this.calendar = calendar;
            this.settings = settings;
        }
    }

    /** One question for the user. {@code seen} names exactly this content. */
    static final class Ask {
        final String kind, title, text, app, control, seen;

        /** The node with the text of a message, or -1. */
        final int field;

        /** The screen didn't show all of it, so the user can't agree to it here. */
        final boolean cut;

        Ask(String kind, String title, String text, String app, String control, int field,
                boolean cut) {
            this.kind = kind;
            this.title = title;
            this.text = text;
            this.app = app;
            this.control = control;
            this.field = field;
            this.cut = cut;
            seen = hash(kind, title, text, app, control);
        }

        /** The same question after the user changed the message. */
        Ask with(String edited) {
            return new Ask(kind, title, edited, app, control, field, false);
        }
    }

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final int MAX_TITLE = 60;
    // Whole labels only. The first words of somebody's message are often "Send" or "Delete".
    private static final Pattern SEND =
            Pattern.compile(
                    "(send|post|publish|submit|tweet|reply all|schedule send|send later|submit comment"
                            + "|надіслати|відправити|опублікувати|відповісти всім"
                            + "|отправить|опубликовать|ответить всем|senden|posten|envoyer|publier"
                            + "|enviar|publicar|invia|pubblica|wyślij|opublikuj|verzenden|versturen)"
                            + "( (sms|mms|rcs|message|text|now|email|mail|it|reply|comment|anyway"
                            + "|photo|photos|picture|file|files|all|повідомлення|сообщение))?"
                            + "|(сохранить и отправить|save (&|and) send)",
                    FLAGS);
    private static final Pattern KEEP =
            Pattern.compile(
                    "(save|done|ok|create|add|update|зберегти|готово|створити|додати|сохранить"
                            + "|создать|добавить|speichern|fertig|enregistrer|guardar|salva|zapisz"
                            + "|opslaan)( event| changes| подію| зміни)?",
                    FLAGS);
    private static final Pattern EVENT =
            Pattern.compile(
                    "(delete|remove|discard event|yes|no|maybe|accept|decline|tentative|snooze"
                            + "|видалити|так|ні|можливо|прийняти|відхилити|удалить|да|нет"
                            + "|löschen|supprimer|eliminar|elimina|usuń|verwijderen)"
                            + "( event| events| reminder| task| подію)?"
                            + "|(only )?this event|this and following events|all events",
                    FLAGS);
    private static final Pattern TO_CALENDAR =
            Pattern.compile(
                    "(add|save) (it )?(to|in) (my |your )?calendar|create (calendar )?event"
                            + "|add event|додати (в|до) календар(я)?|добавить в календарь",
                    FLAGS);
    private static final Pattern TALK =
            Pattern.compile("messag|\\bsms\\b|reply|comment|chat|повідом|комент|сообщ|коммент|ответ|відпов", FLAGS);
    private static final Pattern SEARCH = Pattern.compile("search|find|пошук|поиск|url|web address", FLAGS);
    private static final Pattern PLAIN =
            Pattern.compile(
                    "(attach|add|insert|open|show|choose|select|take|record)?.{0,12}"
                            + "(attach|emoji|sticker|gif|camera|gallery|photo|voice|microphone|mic"
                            + "|expand|collapse|formatting|emoticon|емодзі|камера|файл).{0,24}"
                            + "|back|navigate up|close|clear|more options|назад|закрити",
                    FLAGS);
    private static final Pattern SCREEN =
            Pattern.compile(
                    "compose|new message|new conversation|conversation|messages?|chats?"
                            + "|(edit|new) event|event|calendar|from|to|cc|send|save|cancel|done",
                    FLAGS);
    private static final Pattern STAY =
            Pattern.compile(
                    "back|navigate up|close|cancel|search|search settings|more options|clear( text)?"
                            + "|expand|collapse|not now|назад|закрити|скасувати|пошук",
                    FLAGS);

    private AskFirst() {}

    /** Null if this action may go ahead. {@code decision} is what the model wants to do. */
    static Ask of(JSONObject screen, App app, JSONObject decision, Set<String> rules) {
        if (screen == null || rules.isEmpty()) return null;
        JSONArray nodes = screen.optJSONArray("nodes");
        if (nodes == null) nodes = new JSONArray();
        String action = decision.optString("action");
        boolean leaves =
                action.equals("back") || action.equals("home") || action.equals("launch");
        boolean press =
                action.equals("tap")
                        || action.equals("longPress")
                        || action.equals("tapAt")
                        || action.equals("longPressAt")
                        || action.equals("imeEnter");
        boolean drags = action.equals("swipe");
        if (!leaves && !press && !drags) return null;
        int x = decision.optInt("x", -1), y = decision.optInt("y", -1);
        int node = leaves ? -1 : x >= 0 ? at(nodes, x, y) : decision.optInt("node", -1);
        List<String> labels = labels(nodes, node);
        String control = labels.isEmpty() ? "" : labels.get(0);

        if (app.settings) {
            return rules.contains(SETTINGS) && !leaves && setting(nodes, node, labels, press)
                    ? new Ask(SETTINGS, "", change(nodes, node, control), app.label, control, -1, false)
                    : null;
        }
        if (rules.contains(CALENDAR) && !drags) {
            boolean form = app.calendar && form(nodes);
            boolean changes =
                    any(labels, TO_CALENDAR)
                            // Many calendars keep an open event when the user leaves it.
                            || form && (leaves || action.equals("imeEnter") || any(labels, KEEP))
                            || form && press && labels.isEmpty()
                            || app.calendar && press && any(labels, EVENT);
            if (changes && !(form && editable(nodes, node) && !action.equals("imeEnter"))) {
                String written = written(nodes);
                String text = written.isEmpty() ? heading(screen, nodes, app) : written;
                String verb = leaves ? "" : control;
                return new Ask(
                        CALENDAR,
                        "",
                        verb.isEmpty() ? text : text.isEmpty() ? verb : verb + ": " + text,
                        app.label,
                        control,
                        -1,
                        cut(nodes));
            }
        }
        if (!rules.contains(MESSAGE) || leaves || drags || app.calendar) return null;
        int field = message(nodes, app);
        boolean sends = any(labels, SEND);
        if (!sends && field >= 0) {
            if (action.equals("imeEnter")) sends = node == field;
            // The button next to a written message, in any language or without a name.
            else if (!editable(nodes, node))
                sends = beside(nodes, field, node, x, y) && !any(labels, PLAIN);
        }
        if (!sends) return null;
        String text = field < 0 ? "" : nodes.optJSONObject(field).optString("text");
        boolean cut = field >= 0 && nodes.optJSONObject(field).optBoolean("textTruncated");
        String to = heading(screen, nodes, app);
        return new Ask(
                MESSAGE,
                to.isEmpty() ? "" : "Message " + to + "?",
                text,
                app.label,
                control,
                field,
                cut);
    }

    private static boolean setting(
            JSONArray nodes, int node, List<String> labels, boolean press) {
        // An unknown place, such as a slider the screen doesn't list.
        if (node < 0) return true;
        JSONObject target = nodes.optJSONObject(node);
        boolean slider = role(target, "slider") || role(target, "seek");
        if (!press) return slider;
        if (editable(nodes, node)) return false;
        if (slider || control(target)) return true;
        for (int i = node + 1; i < nodes.length(); i++) {
            JSONObject part = nodes.optJSONObject(i);
            if (part.optInt("in", -1) == node && control(part) && !has(part, "actions", "tap"))
                return true;
        }
        // A list entry opens a page. A button does something.
        return role(target, "button") && !(!labels.isEmpty() && any(labels, STAY));
    }

    private static boolean control(JSONObject node) {
        return has(node, "state", "checked")
                || has(node, "state", "unchecked")
                || role(node, "switch")
                || role(node, "checkbox")
                || role(node, "radio");
    }

    private static String change(JSONArray nodes, int node, String label) {
        if (node < 0) return label;
        boolean on = false, off = false;
        for (int i = node; i < nodes.length(); i++) {
            JSONObject part = nodes.optJSONObject(i);
            if (i != node && part.optInt("in", -1) != node) continue;
            on |= has(part, "state", "checked");
            off |= has(part, "state", "unchecked");
        }
        return label + (on ? ": on → off" : off ? ": off → on" : "");
    }

    /** An event that is being edited: something to write in, and a button that keeps it. */
    private static boolean form(JSONArray nodes) {
        boolean field = false, save = false;
        for (int i = 0; i < nodes.length(); i++) {
            if (editable(nodes, i)) field |= !search(nodes.optJSONObject(i));
            else if (has(nodes.optJSONObject(i), "actions", "tap"))
                save |= any(labels(nodes, i), KEEP);
        }
        return field && save;
    }

    /** The field with a written message, or -1. */
    private static int message(JSONArray nodes, App app) {
        int best = -1, length = 0;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            String text = node.optString("text");
            if (!editable(nodes, i) || text.isBlank() || search(node)) continue;
            String about = node.optString("hint") + " " + node.optString("label");
            if (!app.messages && !TALK.matcher(about).find()) continue;
            // An email also has an address and a subject.
            if (text.length() >= length) {
                best = i;
                length = text.length();
            }
        }
        return best;
    }

    private static boolean search(JSONObject node) {
        return SEARCH.matcher(
                        node.optString("hint")
                                + " "
                                + node.optString("label")
                                + " "
                                + node.optString("input"))
                .find();
    }

    private static boolean beside(JSONArray nodes, int field, int node, int x, int y) {
        int[] text = box(nodes, field);
        int[] to = node < 0 ? new int[] {x, y, x, y} : box(nodes, node);
        if (text == null || to == null || x < 0 && node < 0) return false;
        // The whole row that holds the field is not a button.
        if (to[0] <= text[0] && to[2] >= text[2]) return false;
        int slack = 20;
        return to[2] > text[0] && to[3] >= text[1] - slack && to[1] <= text[3] + slack;
    }

    private static int[] box(JSONArray nodes, int id) {
        JSONArray box = id < 0 ? null : nodes.optJSONObject(id).optJSONArray("box");
        if (box == null || box.length() != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) out[i] = box.optInt(i);
        return out;
    }

    /** The smallest listed control at this place, or -1. */
    private static int at(JSONArray nodes, int x, int y) {
        int best = -1;
        long area = Long.MAX_VALUE;
        for (int i = 0; i < nodes.length(); i++) {
            int[] box = box(nodes, i);
            if (box == null || x < box[0] || x > box[2] || y < box[1] || y > box[3]) continue;
            long size = (long) (box[2] - box[0]) * (box[3] - box[1]);
            if (size <= area) {
                best = i;
                area = size;
            }
        }
        // A part of a button, such as its text, stands for the button.
        for (int i = best; i >= 0; i = nodes.optJSONObject(i).optInt("in", -1))
            if (has(nodes.optJSONObject(i), "actions", "tap")) return i;
        return best;
    }

    /** Whom or what the screen is about: its title, or the first heading at the top. */
    private static String heading(JSONObject screen, JSONArray nodes, App app) {
        String title = screen.optString("title").strip();
        if (!title.isEmpty() && names(title, app)) return shorter(title);
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            int[] box = box(nodes, i);
            if (box == null || box[1] > 150) continue;
            String text = node.optString("text").strip();
            if (!text.isEmpty() && !editable(nodes, i) && names(text, app))
                return shorter(text);
        }
        return "";
    }

    /** Not just the app or the kind of screen. */
    private static boolean names(String text, App app) {
        return !text.equalsIgnoreCase(app.label) && !SCREEN.matcher(text).matches();
    }

    private static String shorter(String text) {
        String line = text.replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").strip();
        return line.length() <= MAX_TITLE ? line : line.substring(0, MAX_TITLE - 1) + "…";
    }

    /** Everything that was entered, one below the other. */
    private static String written(JSONArray nodes) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (editable(nodes, i) && !node.optString("text").isBlank() && !search(node))
                out.add(node.optString("text").strip());
        }
        return String.join("\n", out);
    }

    private static boolean cut(JSONArray nodes) {
        for (int i = 0; i < nodes.length(); i++)
            if (nodes.optJSONObject(i).optBoolean("textTruncated")) return true;
        return false;
    }

    /** The control's own words and those of its parts, but not of separate controls inside it. */
    private static List<String> labels(JSONArray nodes, int id) {
        List<String> found = new ArrayList<>();
        if (id < 0 || id >= nodes.length()) return found;
        Set<Integer> parts = new LinkedHashSet<>();
        // A container always comes before its parts.
        for (int i = id; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (i != id && (!parts.contains(node.optInt("in", -1)) || has(node, "actions", "tap")))
                continue;
            parts.add(i);
            if (editable(nodes, i)) continue;
            for (String key : new String[] {"text", "label"}) {
                String value = shorter(node.optString(key));
                if (!value.isEmpty()) found.add(value);
            }
        }
        return found;
    }

    private static boolean any(List<String> labels, Pattern words) {
        for (String label : labels)
            if (words.matcher(label.replaceAll("[.…!]+$", "").strip()).matches()) return true;
        return false;
    }

    private static boolean editable(JSONArray nodes, int id) {
        return id >= 0 && id < nodes.length() && has(nodes.optJSONObject(id), "state", "editable");
    }

    private static boolean role(JSONObject node, String part) {
        return node != null && node.optString("role").toLowerCase(java.util.Locale.ROOT).contains(part);
    }

    private static boolean has(JSONObject node, String key, String value) {
        JSONArray values = node == null ? null : node.optJSONArray(key);
        for (int i = 0; values != null && i < values.length(); i++)
            if (value.equals(values.optString(i))) return true;
        return false;
    }

    private static String hash(String... parts) {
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
