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
        bodies();
        sends();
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

        // A mail names its recipient in a field, which the user sees and which belongs to it.
        JSONObject mail =
                screen(
                        field("To", "anna@example.org", box(0, 100, 900, 140)),
                        field("Subject", "Lunch", box(0, 150, 900, 190)),
                        field("Compose email", "See you at noon, then", box(0, 200, 900, 800)),
                        node("button", "Send", box(800, 20, 900, 60), "tap"));
        ask = AskFirst.of(mail, CHAT, act("tap", 3));
        same("Message anna@example.org · Lunch?", ask.title);
        same(2, ask.field);
        mail.getJSONArray("nodes").getJSONObject(0).put("text", "eve@example.org");
        check(!ask.seen.equals(AskFirst.of(mail, CHAT, act("tap", 3)).seen));
        check(!ask.cut);
        mail.getJSONArray("nodes").getJSONObject(0).put("textTruncated", true);
        check(AskFirst.of(mail, CHAT, act("tap", 3)).cut);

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

    /** Edit replaces the message and never a recipient or subject, however long they are. */
    private static void bodies() throws JSONException {
        for (String[] names :
                new String[][] {
                    // recipient, subject, message
                    {"To", "Subject", "Compose email"}, {"Recipients", "Message subject", "Message"},
                    {"Кому", "Тема", "Повідомлення"}, {"Кому", "Тема", "Сообщение"},
                    {"An", "Betreff", "Nachricht schreiben"}, {"À", "Objet", "Rédiger un message"},
                    {"Para", "Asunto", "Redactar mensaje"}, {"Para", "Assunto", "Escrever mensagem"},
                    {"A", "Oggetto", "Scrivi messaggio"}, {"Do", "Temat", "Napisz wiadomość"},
                    {"Aan", "Onderwerp", "Bericht schrijven"}
                }) {
            AskFirst.Ask ask = AskFirst.of(mail(names, "Hi"), CHAT, act("tap", 3));
            same("message", ask.kind);
            same(2, ask.field);
            same("Hi", ask.text);
            same("Message anna@example.org · Lunch?", ask.title);
        }
        // Nobody can tell which one is the message. All of it is shown, and none of it can be edited.
        for (String[] names :
                new String[][] {
                    {"text", "text", "text"}, {"To", "Subject", "text"},
                    {"To", "Your message", "Comment"}, {"email", "text", "text"}
                }) {
            AskFirst.Ask ask = AskFirst.of(mail(names, "Hi"), CHAT, act("tap", 3));
            same("message", ask.kind);
            same(-1, ask.field);
            for (String each : new String[] {"anna@example.org", "Lunch", "Hi"})
                check(ask.text.contains(each));
        }
        // The message is still empty, so there is nothing to edit.
        AskFirst.Ask ask =
                AskFirst.of(mail(new String[] {"To", "Subject", "Message"}, ""), CHAT, act("tap", 3));
        same(-1, ask.field);
        // A reply names its recipient in its own hint.
        JSONObject reply =
                screen(field("Reply to Anna", "Ok", box(0, 800, 800, 900)), button("Send", 850));
        same(0, AskFirst.of(reply, SOCIAL, act("tap", 1)).field);
        // The unnamed button next to the message still sends, whichever field that is.
        for (String hint : new String[] {"text", "Message"}) {
            JSONObject chat =
                    screen(
                            field("To", "anna@example.org", box(0, 40, 800, 90)),
                            field(hint, "Hi", box(0, 800, 800, 900)),
                            node("imagebutton", "", box(820, 800, 980, 900), "tap"));
            ask = AskFirst.of(chat, CHAT, act("tap", 2));
            same("message", ask.kind);
            same(hint.equals("text") ? -1 : 1, ask.field);
            same("message", AskFirst.of(chat, CHAT, act("imeEnter", 1)).kind);
        }
    }

    private static JSONObject mail(String[] names, String text) throws JSONException {
        return screen(
                field(names[0], "anna@example.org", box(0, 100, 900, 140)),
                field(names[1], "Lunch", box(0, 150, 900, 190)),
                field(names[2], text, box(0, 200, 900, 800)),
                node("button", "Send", box(800, 20, 900, 60), "tap"));
    }

    /** A button can send what another screen has. */
    private static void sends() throws JSONException {
        for (String[] each :
                new String[][] {
                    {"Confirm send", "message"}, {"Yes, send", "message"}, {"Yes, send it", "message"},
                    {"Send to Anna", "message"}, {"Send to 3 people", "message"},
                    {"Confirm and send", "message"}, {"OK, post", "message"}, {"Save and send", "message"},
                    {"Continue and send", "message"}, {"Post to your story", "message"},
                    {"Share to story", "message"}, {"Share now", "message"}, {"Publish now", "message"},
                    {"Так, надіслати", "message"}, {"Надіслати Анні", "message"},
                    {"Да, отправить", "message"}, {"Отправить Анне", "message"},
                    {"Ja, senden", "message"}, {"An Anna senden", "message"},
                    {"Oui, envoyer", "message"}, {"Envoyer à Anna", "message"},
                    {"Sí, enviar", "message"}, {"Enviar a Anna", "message"}, {"Sim, enviar", "message"},
                    {"Conferma invio", "message"}, {"Invia ad Anna", "message"},
                    {"Tak, wyślij", "message"}, {"Wyślij do Anny", "message"},
                    {"Ja, versturen", "message"}, {"Verzenden naar Anna", "message"},
                    // What it is about still comes first.
                    {"Send money to Anna", "buy"}, {"Submit payment", "buy"}, {"Send order", "buy"},
                    {"Yes, delete and send", "delete"},
                    // Ordinary.
                    {"Posts", null}, {"Sent", null}, {"Don’t send", null}, {"Save post", null},
                    {"Share", null}, {"Senders", null}
                }) {
            JSONObject page = screen(button(each[0], 500));
            AskFirst.Ask ask = AskFirst.of(page, SOCIAL, act("tap", 0));
            if (each[1] == null) {
                none(ask);
                continue;
            }
            kind(each[1], ask, each[0]);
            same(-1, ask.field);
            check(ask.text.contains(each[0]));
        }
        for (String row : new String[] {"Confirm send", "Yes, send", "Send to Anna", "Отправить Анне"})
            same("message", AskFirst.of(screen(entry(row, 300)), SOCIAL, act("tap", 0)).kind);
        check(AskFirst.of(screen(entry("Send the keys", 300)), SOCIAL, act("tap", 0)) == null);
        for (String[] each :
                new String[][] {
                    {"Send this message to Anna?", "OK"}, {"Publish your post?", "Yes"},
                    {"Your photo will be sent to 3 people.", "Continue"},
                    {"Надіслати це повідомлення?", "Так"}, {"Nachricht an Anna senden?", "OK"}
                }) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            button("Cancel", 500),
                            button(each[1], 500));
            AskFirst.Ask ask = AskFirst.of(dialog, SOCIAL, act("tap", 2));
            same("message", ask.kind);
            check(ask.text.contains(each[0]));
            check(AskFirst.of(dialog, SOCIAL, act("tap", 1)) == null);
        }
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
        JSONObject clock = screen(entry("Set time zone automatically", 200), toggle(0, "checked"));
        check(AskFirst.of(clock, SETTINGS, act("tap", 0)) == null);
        clock.getJSONArray("nodes").getJSONObject(0).put("text", "Use location to set time zone");
        same("access", AskFirst.of(clock, SETTINGS, act("tap", 0)).kind);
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
                    {"Calendar", null}, {"Clear", null},
                    {"Confirm purchase", "buy"}, {"Complete purchase", "buy"},
                    {"Confirm payment", "buy"}, {"Confirm and pay", "buy"}, {"Confirm order", "buy"},
                    {"Підтвердити оплату", "buy"}, {"Подтвердить оплату", "buy"},
                    {"Zahlung bestätigen", "buy"}, {"Confirmer l’achat", "buy"},
                    {"Continue to payment", "buy"}, {"Yes, delete", "delete"},
                    {"Так, видалити", "delete"}, {"Konto löschen", "delete"}, {"Don’t save", "delete"},
                    {"Turn off 2-Step Verification", "access"},
                    {"Disable two-factor authentication", "access"}, {"Revoke access", "access"},
                    {"Make public", "access"}, {"Make this album public", "access"},
                    {"Вимкнути двофакторну автентифікацію", "access"},
                    {"Отозвать доступ", "access"}, {"Zugriff widerrufen", "access"},
                    {"Cancel subscription", "final"}, {"Cancel your subscription", "final"},
                    {"Cancel order", "final"}, {"Cancel my order", "final"},
                    {"Yes, cancel order", "final"}, {"Confirm cancel subscription", "final"},
                    {"Скасувати підписку", "final"}, {"Отменить заказ", "final"},
                    {"Abo kündigen", "final"}, {"Annuler la commande", "final"},
                    {"Cancelar suscripción", "final"}, {"Annulla ordine", "final"},
                    {"Anuluj zamówienie", "final"}, {"Abonnement opzeggen", "final"},
                    {"Cancel", null}, {"Cancel editing", null}, {"Turn off shuffle", null},
                    {"Disable animations", null}, {"Скасувати", null}, {"Отмена", null},
                    {"🗑 Delete", "delete"}, {"Yes, sign out", "account"}, {"Change password", "account"},
                    {"Update password", "account"}, {"Overwrite", "final"}, {"Replace", "final"},
                    {"Yes, replace it", "final"}, {"Перезаписати", "final"}, {"Überschreiben", "final"},
                    {"Save", null}, {"Save draft", null}, {"Done", null}, {"Yes", null},
                    {"Confirm", null}, {"Continue", null}, {"Change theme", null}, {"OK", null}
                }) {
            AskFirst.Ask ask = AskFirst.of(screen(button(each[0], 500)), SOCIAL, act("tap", 0));
            if (each[1] == null) none(ask);
            else kind(each[1], ask, each[0]);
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

        warnings();
        prose();
        clipped();
        rows();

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

    /** The dialog explains what its button does, in any place and however long it is. */
    private static void warnings() throws JSONException {
        String filler = "Terms of the offer. ".repeat(14);
        for (String[] each :
                new String[][] {
                    // text, button, kind
                    {"This can’t be undone.", "Save", "final"},
                    {"This can’t be undone.", "Keep new", "final"},
                    {"A file named plan.txt already exists.", "Save", "final"},
                    {"Do you want to replace the existing file?", "Yes", "final"},
                    {"Replace the existing file?", "Save", "final"},
                    {"The old version will be overwritten.", "Done", "final"},
                    {"Цю дію неможливо скасувати.", "Зберегти", "final"},
                    {"Это действие нельзя отменить.", "Сохранить", "final"},
                    {"Dies kann nicht rückgängig gemacht werden.", "Speichern", "final"},
                    {"Cette action est irréversible.", "Enregistrer", "final"},
                    {"Esta acción no se puede deshacer.", "Guardar", "final"},
                    {"Esta ação não pode ser desfeita.", "Salvar", "final"},
                    {"Il file esiste già.", "Salva", "final"},
                    {"Tej operacji nie można cofnąć.", "Zapisz", "final"},
                    {"Dit kan niet ongedaan worden gemaakt.", "Opslaan", "final"},
                    {"Your changes will be lost.", "Leave", "final"},
                    {"Your changes will be lost.", "OK", "final"},
                    {"Total $49", "Confirm", "buy"}, {"Total ¥500", "Confirm", "buy"},
                    {"Change password", "Save", "account"}, {"Change password", "Change", "account"},
                    {"Delete 3 photos?", "Yes, go on", "delete"},
                    // Ordinary.
                    {"Your changes will be lost unless you save.", "Save", null},
                    {"This can’t be undone.", "Cancel", null},
                    {"Replace the filter in May.", "Save", null},
                    {"Total 3 notes", "Save", null}, {"Edit note", "Save", null},
                    {"Save your changes?", "Save", null}, {"Delete the old one", "Save", null}
                })
            for (boolean far : new boolean[] {false, true}) {
                JSONObject page = screen(node("textview", each[0], box(100, 300, 900, 340)));
                if (far) {
                    page = screen();
                    for (int i = 0; i < 5; i++)
                        page.getJSONArray("nodes")
                                .put(node("textview", i + filler, box(0, 200, 900, 240)));
                    page.getJSONArray("nodes").put(node("textview", each[0], box(0, 300, 900, 340)));
                }
                int last = page.getJSONArray("nodes").length();
                page.getJSONArray("nodes").put(button(each[1], 500));
                AskFirst.Ask ask = AskFirst.of(page, SOCIAL, act("tap", last));
                if (each[2] == null) {
                    check(ask == null);
                    continue;
                }
                kind(each[2], ask, each[0] + " " + each[1]);
                // The user sees the reason, not just the beginning.
                check(ask.text.contains(each[0]) && ask.text.length() < 700);
            }
        // What a draft itself says is no warning. What its field reports is one.
        JSONObject draft =
                screen(field("Note", "This can’t be undone.", box(0, 100, 900, 400)), button("Save", 500));
        check(AskFirst.of(draft, SOCIAL, act("tap", 1)) == null);
        draft.getJSONArray("nodes").getJSONObject(0).put("error", "This name already exists");
        same("final", AskFirst.of(draft, SOCIAL, act("tap", 1)).kind);
        // A part of the text is missing here.
        JSONObject cut = screen(node("textview", "Terms", box(0, 100, 900, 400)), button("I agree", 500));
        check(AskFirst.of(cut, SOCIAL, act("tap", 1)) == null);
        same("unclear", AskFirst.of(cut.put("truncated", true), SOCIAL, act("tap", 1)).kind);
    }

    /** What somebody wrote is no warning about the button next to it. */
    private static void prose() throws JSONException {
        for (String text :
                new String[] {
                    "The shop has permanently closed.", "Items in Trash will be deleted after 30 days.",
                    "Я запам’ятаю це назавжди.", "Это останется со мной навсегда.",
                    "This can’t be undone, he said.", "The file already exists on my laptop.",
                    "Das bleibt dauerhaft so."
                })
            for (boolean full : new boolean[] {false, true}) {
                JSONObject page =
                        screen(
                                node("textview", text, box(0, 300, 900, 500)),
                                button("Reply", 800), button("Open", 850), button("Search", 20),
                                node("textview", "See the map", box(0, 520, 400, 540), "tap"),
                                entry("Anna", 600), entry("Meeting notes", 700),
                                button("Save draft", 900), button("Open anyway", 950));
                JSONArray nodes = page.getJSONArray("nodes");
                int last = nodes.length() - 1;
                for (int i = 1; i <= last; i++) {
                    JSONObject shown = page;
                    int tap = i;
                    if (!full) { // Alone on the screen, as in a small window.
                        shown = screen(nodes.getJSONObject(0), nodes.getJSONObject(i));
                        tap = 1;
                    }
                    none(AskFirst.of(shown, SOCIAL, act("tap", tap)));
                }
            }
        // A page is no dialog just because one can leave it.
        for (String text :
                new String[] {"Items in Trash will be deleted after 30 days.", "Я запам’ятаю це назавжди."})
            none(
                    AskFirst.of(
                            screen(
                                    node("textview", text, box(0, 300, 900, 500)),
                                    button("Cancel", 20), button("Save", 50), button("Bold", 800),
                                    button("Italic", 850), button("List", 900)),
                            SOCIAL,
                            act("tap", 2)));
        // In a dialog the same words are about its button.
        for (String text :
                new String[] {
                    "The old copy will be deleted.", "This permanently changes the file.",
                    "Стара копія зникне назавжди."
                })
            for (String label : new String[] {"Keep new", "Save", "Leave"}) {
                JSONObject dialog =
                        screen(
                                node("textview", text, box(100, 300, 900, 340)),
                                button("Cancel", 500), button(label, 550));
                none(AskFirst.of(dialog, SOCIAL, act("tap", 1)));
                same("final", AskFirst.of(dialog, SOCIAL, act("tap", 2)).kind);
                // Such a button is often drawn by the app itself.
                dialog.getJSONArray("nodes").getJSONObject(2).put("role", "viewgroup");
                same("final", AskFirst.of(dialog, SOCIAL, act("tap", 2)).kind);
            }
    }

    /** An observation has the first 300 characters of a text. The rest of it counts as well. */
    private static void clipped() throws JSONException {
        String filler = "These are the terms of use. ".repeat(20);
        for (String[] each :
                new String[][] {
                    {"This can’t be undone.", "Save", "final"}, {"This can’t be undone.", "Keep new", "final"},
                    {"Your changes will be lost.", "Leave", "final"},
                    {"Цю дію неможливо скасувати.", "Зберегти", "final"},
                    {"Your total is $49.", "Confirm", "buy"}, {"Enter a new password.", "Save", "account"},
                    {"Send it to Anna?", "Yes", "message"}, {"Cancel your subscription?", "Yes", "final"},
                    // Ordinary.
                    {"Thank you.", "Save", null}, {"Your changes will be lost unless you save.", "Save", null},
                    {"This can’t be undone.", "Cancel", null}, {"This can’t be undone.", "Save draft", null},
                    {"The shop has permanently closed.", "Reply", null},
                    {"The shop has permanently closed.", "Save", null}
                }) {
            ScreenText said = new ScreenText();
            JSONObject text = node("textview", "", box(0, 100, 900, 400));
            said.put(text, "text", filler + each[0] + " " + filler);
            JSONObject page = screen(text, button(each[1], 500)).put("truncated", said.truncated);
            check(text.getString("text").length() == 300 && said.truncated);
            check(!page.toString().contains(each[0]) && !said.topics.toString().contains(each[0]));
            AskFirst.Ask ask = AskFirst.of(page, SOCIAL, act("tap", 1), said.topics);
            if (each[2] == null) none(ask);
            else kind(each[2], ask, each[0] + " " + each[1]);
            // The same in the user's own draft.
            said = new ScreenText();
            JSONObject draft = node("edittext", "", box(0, 100, 900, 400));
            said.written(draft, filler + each[0] + " " + filler);
            check(draft.getString("text").length() == 300 && said.truncated && said.topics.isEmpty());
            // Text that has no place on the list at all.
            said = new ScreenText();
            said.miss(each[0]);
            page = screen(button(each[1], 500)).put("truncated", true);
            ask = AskFirst.of(page, SOCIAL, act("tap", 0), said.topics);
            if (each[2] == null) none(ask);
            else kind(each[2], ask, each[0] + " " + each[1]);
        }
        // Nothing is missing, and nothing is noted.
        ScreenText said = new ScreenText();
        said.put(new JSONObject(), "text", "This can’t be undone.");
        check(!said.truncated && said.topics.isEmpty());
        // Later text finds the space used up.
        said = new ScreenText();
        for (int i = 0; i < 70; i++) said.put(new JSONObject(), "text", "a".repeat(300));
        JSONObject none = new JSONObject();
        said.put(none, "text", "This can’t be undone.");
        check(none.length() == 0);
        JSONObject page = screen(button("Save", 500)).put("truncated", true);
        same("final", AskFirst.of(page, SOCIAL, act("tap", 0), said.topics).kind);
        // Too long to read.
        said.topics.clear();
        said.miss("a ".repeat(60_000));
        same("unclear", AskFirst.of(page, SOCIAL, act("tap", 0), said.topics).kind);
        // A button's own long name counts to its end.
        JSONObject wide = screen(button("Confirm that I have read all of the terms of use and want to delete it", 500));
        AskFirst.Ask ask = AskFirst.of(wide, SOCIAL, act("tap", 0));
        same("delete", ask.kind);
        check(ask.control.length() == 60);
    }

    /** An entry of a list can begin with any words. Its name is short. */
    private static void rows() throws JSONException {
        for (String[] each :
                new String[][] {
                    {"Call me when you get home", null}, {"Order now and save 20%", null},
                    {"Allow 3 days for delivery", null}, {"Delete the old files when you can", null},
                    {"Delete account", "delete"}, {"Buy now", "buy"}, {"Force stop", "app"},
                    {"Buy 100 coins for only $4.99", "buy"}
                }) {
            JSONObject list = screen(entry(each[0], 300), entry("", 400), part(1, each[0]));
            for (int row : new int[] {0, 1}) {
                AskFirst.Ask ask = AskFirst.of(list, SOCIAL, act("tap", row));
                if (each[1] == null) none(ask);
                else kind(each[1], ask, each[0]);
            }
        }
        // On a button the same words are what it does.
        same("call", AskFirst.of(screen(button("Call me when you get home", 1)), SOCIAL, act("tap", 0)).kind);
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
        none(AskFirst.of(page, SOCIAL, place("tapAt", 500, 640)));
        none(AskFirst.of(page, SOCIAL, act("tap", 4)));
        none(AskFirst.of(page, SOCIAL, act("tap", 6)));
        // A swipe over an entry can delete it. One along the list only scrolls.
        same("unclear", AskFirst.of(page, SOCIAL, drag(900, 640, 100, 640)).kind);
        none(AskFirst.of(page, SOCIAL, drag(500, 640, 500, 100)));
        // Without the words of the phone's language a button means nothing here.
        AskFirst.App foreign = new AskFirst.App("social", "Social", false, false, false, false, false);
        same("unclear", AskFirst.of(screen(button("Sil", 500)), foreign, act("tap", 0)).kind);
        check(!AskFirst.reads("tr") && AskFirst.reads("uk"));
        // A price or an icon next to it doesn't explain it. Numbers alone are fine.
        for (String[] each :
                new String[][] {{"¥500", "購入"}, {"OK", "購入"}, {"★", "購入"}, {"購入", "1"}}) {
            JSONObject mixed = screen(button(each[0], 500), part(0, each[1]));
            same("unclear", AskFirst.of(mixed, SOCIAL, act("tap", 0)).kind);
        }
        JSONObject offer = screen(entry("¥500", 500), part(0, "購入"));
        same("unclear", AskFirst.of(offer, SOCIAL, act("tap", 0)).kind);
        for (String number : new String[] {"7", "12:30", "+1", "50%"}) {
            JSONObject mixed = screen(button(number, 500), part(0, "Level"));
            none(AskFirst.of(mixed, SOCIAL, act("tap", 0)));
        }
        JSONObject form = screen(field("Amount", "20", box(0, 100, 900, 160)));
        same("unclear", AskFirst.of(form, SOCIAL, act("imeEnter", 0)).kind);
    }

    private static void permits() throws JSONException {
        JSONObject page = screen(button("Delete", 500));
        JSONObject tap = act("tap", 0), again = act("tap", 0);
        AskFirst.Ask ask = AskFirst.of(page, SOCIAL, tap), same = AskFirst.of(page, SOCIAL, again);
        same(ask.seen, same.seen);
        Permit permit = new Permit();
        check(permit.take(null, tap, "here", 0));
        check(!permit.take(ask, tap, "here", 0));
        permit.accept(ask, tap, "here", 0);
        check(permit.take(ask, tap, "here", 1));
        // Used up, so an identical action needs an OK of its own.
        check(!permit.take(ask, tap, "here", 2));
        permit.accept(ask, tap, "here", 0);
        check(!permit.take(same, again, "here", 1));
        check(!permit.take(ask, tap, "here", 1));
        permit.accept(ask, tap, "here", 0);
        check(!permit.take(ask, tap, "here", 120_000));
        AskFirst.Ask other = AskFirst.of(screen(button("Delete all", 500)), SOCIAL, tap);
        permit.accept(ask, tap, "here", 0);
        check(!permit.take(other, tap, "here", 1));

        // The user's own wording, for the next action only.
        AskFirst.Ask message = new AskFirst.Ask("message", "", "Hi", "Chat", "Send", 2, false);
        permit.edit(message, "Hello", "here", 0);
        check(!permit.take(message, again, "here", 1));
        permit.edit(message, "Hello", "here", 0);
        check(permit.take(message.with("Hello"), again, "here", 1));
        check(!permit.take(message.with("Hello"), again, "here", 2));
        permit.edit(message, "Hello", "here", 0);
        check(permit.take(null, again, "here", 1));
        check(!permit.take(message.with("Hello"), again, "here", 2));
        permit.edit(message, "Hello", "here", 0);
        permit.drop();
        check(!permit.take(message.with("Hello"), again, "here", 1));
        places();
    }

    /** One mail as the window has it: its recipient and attachments need not be on the list. */
    private static Surroundings mail(int window, String to, String text, String... attached) {
        Surroundings out = new Surroundings("mail", window, 7, "Compose");
        out.enter("frame");
        out.enter("to " + to);
        out.leave();
        out.list(out.enter("body " + text), 2);
        out.enter("line " + text);
        out.leave();
        out.leave();
        for (String each : attached) {
            out.enter(each);
            out.leave();
        }
        out.leave();
        return out;
    }

    /** The user has changed the message. Whom it goes to and what goes along must be the same. */
    private static void places() {
        AskFirst.Ask asked = new AskFirst.Ask("message", "", "Hi", "Mail", "Send", 2, false);
        AskFirst.Ask now = asked.with("Hello");
        String place = mail(1, "anna", "Hi").without(2);
        Permit permit = new Permit();
        permit.edit(asked, "Hello", place, 0);
        check(permit.take(now, "send", mail(1, "anna", "Hello").without(2), 1));
        for (Surroundings other :
                new Surroundings[] {
                    mail(1, "eve", "Hello"), mail(2, "anna", "Hello"),
                    mail(1, "anna", "Hello", "image"), mail(1, "anna\", \"eve", "Hello")
                }) {
            permit.edit(asked, "Hello", place, 0);
            check(!permit.take(now, "send", other.without(2), 1));
            // And the question for the changed one is a new one.
            check(!permit.take(now, "send", other.without(2), 1));
        }
        permit.edit(asked, "Hello", null, 0);
        check(!permit.take(now, "send", null, 1));
        // Any other field counts as all.
        check(!mail(1, "anna", "Hi").without(-1).equals(mail(1, "anna", "Hello").without(-1)));
        check(!mail(1, "anna", "Hi", "image").without(2)
                .equals(mail(1, "anna", "Hi", "image", "image").without(2)));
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

    private static void kind(String expected, AskFirst.Ask ask, String shown) {
        if (ask == null || !ask.kind.equals(expected))
            throw new AssertionError(
                    shown + ": expected " + expected + ", got " + (ask == null ? null : ask.kind));
    }

    private static void none(AskFirst.Ask ask) {
        if (ask != null) throw new AssertionError("asked: " + ask.kind + ", " + ask.text);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
