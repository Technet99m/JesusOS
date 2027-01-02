package org.jesusos.phoneagent;

import java.util.Set;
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
        questions();
        titles();
        handovers();
        toggles();
        whereabouts();
        explicit();
        disclosures();
        recipients();
        composer();
        articles();
        events();
        settings();
        irreversible();
        calculator();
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
                    {"Share", null}, {"Senders", null}, {"Udostępnij", null}, {"Teilen", null},
                    // With a target it is no menu.
                    {"Udostępnij Annie", "message"}, {"Udostępnij teraz", "message"},
                    {"Mit Anna teilen", "message"}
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

    /** A question about sending can hold dots, as addresses, names and quoted messages do. */
    private static void questions() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    {"Send this message to anna@example.org?", "OK", "message"},
                    {"Send this message to a.b.smith@mail.example.co.uk, bob@example.org?", "Yes", "message"},
                    {"Send this message to Dr. Smith?", "OK", "message"},
                    {"Send this message to Anna B. Smith?", "OK", "message"},
                    {"Send “See you at 7. Bye.” to Anna?", "OK", "message"},
                    {"Send \"See you at 7. Ok?\" to anna@example.org?", "OK", "message"},
                    {"Share plan.v2.pdf with Anna?", "OK", "message"},
                    {"Send this message to " + "someone.else@example.org, ".repeat(6) + "anna@example.org?",
                        "OK", "message"},
                    {"Your message will be sent to anna@example.org.", "OK", "message"},
                    {"Надіслати це повідомлення на anna@example.org?", "Так", "message"},
                    {"Отправить это сообщение на anna@example.org?", "Да", "message"},
                    {"Diese Nachricht an anna@example.org senden?", "OK", "message"},
                    {"Senden an anna@example.org?", "OK", "message"},
                    {"Die Nachricht wird an anna@example.org gesendet.", "Ja", "message"},
                    {"Envoyer ce message à anna@example.org\u00a0?", "Oui", "message"},
                    {"¿Enviar este mensaje a anna@example.org?", "Sí", "message"},
                    {"El mensaje se enviará a anna@example.org.", "Sí", "message"},
                    {"Enviar esta mensagem para anna@example.org?", "Sim", "message"},
                    {"A mensagem será enviada para anna@example.org.", "Sim", "message"},
                    {"Inviare il messaggio a anna@example.org?", "Sì", "message"},
                    {"Il messaggio verrà inviato a anna@example.org.", "Sì", "message"},
                    {"Wysłać tę wiadomość do anna@example.org?", "Tak", "message"},
                    {"Wiadomość do anna@example.org zostanie wysłana.", "Tak", "message"},
                    {"Dit bericht naar anna@example.org verzenden?", "Ja", "message"},
                    {"Het bericht wordt naar anna@example.org verzonden.", "Ja", "message"},
                    // A file has a dot as well.
                    {"Replace plan.v2.txt?", "Save", "final"},
                    {"Die Datei plan.txt ersetzen?", "Speichern", "final"},
                    {"Die Datei wird durch plan.txt ersetzt.", "Speichern", "final"},
                    // Ordinary: a sentence ends, or somebody is quoted.
                    {"I will send it to anna@example.org. Is that fine?", "OK", null},
                    {"Anna wrote: “I will send it to bob@example.org. Is that fine?”", "OK", null},
                    {"Anna wrote: \"Can you send the keys?\"", "OK", null},
                    {"Анна: «Я хочу отправить письмо. Хорошо?»", "OK", null},
                    {"Please send me the keys. Are you home?", "OK", null},
                    {"Send this message to anna@example.org?", "Cancel", null},
                    {"Send this message to anna@example.org?", "Save draft", null},
                    {"Replace the filter of plan.b in May.", "Save", null}
                }) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            button("Cancel", 500),
                            button(each[1], 550));
            lines += row(each[2], AskFirst.of(dialog, SOCIAL, act("tap", 2)), each[0] + " " + each[1]);
        }
        // The same where the text doesn't fit into an observation.
        for (String text :
                new String[] {
                    "Send this message to anna@example.org?", "Replace plan.v2.txt?",
                    "Send “See you at 7. Bye.” to Anna?"
                })
            if (AskFirst.topics(text).isEmpty()) lines += text + ": no topic\n";
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** A dialog that says what it sends, without asking it as a question. */
    private static void titles() throws JSONException {
        String lines = "", to = "To anna@example.org";
        for (String[] each :
                new String[][] {
                    // title, text, button, kind
                    {"Send message", to, "OK", "message"}, {"Send message", to, "Confirm", "message"},
                    {"Send message", to, "Yes", "message"}, {"Send message", to, "Continue", "message"},
                    {"Send message", "See you at 7", "OK", "message"},
                    {"Send message", "To: Anna", "Next", "message"},
                    {"Send message to anna@example.org", "", "OK", "message"},
                    {"Send this message to Anna.", "", "OK", "message"},
                    {"Send email", "+1 555 010 0199", "Continue", "message"},
                    {"Send the keys.pdf file to anna@example.org", "", "OK", "message"},
                    {"Send", "anna@example.org", "OK", "message"}, {"Send", "To", "OK", "message"},
                    {"Ready to send", "anna@example.org", "Confirm", "message"},
                    {"You’re about to send 3 photos", "", "OK", "message"},
                    {"Confirm sending", "", "OK", "message"}, {"Post comment", "Nice", "OK", "message"},
                    {"Share your location with Anna", "", "OK", "message"},
                    {"Forward email", to, "OK", "message"}, {"Publish post", "", "Confirm", "message"},
                    {"Надіслати повідомлення", "Кому: Анна", "Підтвердити", "message"},
                    {"Надіслати повідомлення Анні", "", "Гаразд", "message"},
                    {"Отправить сообщение", "Кому: anna@example.org", "ОК", "message"},
                    {"Подтверждение отправки", "", "Подтвердить", "message"},
                    {"Nachricht senden", "An anna@example.org", "OK", "message"},
                    {"E-Mail an anna@example.org senden", "", "Bestätigen", "message"},
                    {"Envoyer le message", "À anna@example.org", "Confirmer", "message"},
                    {"Enviar mensaje", "Para anna@example.org", "Confirmar", "message"},
                    {"Enviar mensagem", "Para anna@example.org", "OK", "message"},
                    {"Invia messaggio", "A anna@example.org", "Conferma", "message"},
                    {"Wyślij wiadomość", "Do anna@example.org", "Potwierdź", "message"},
                    {"Bericht verzenden", "Aan anna@example.org", "Bevestigen", "message"},
                    // The recipient or the message follows at once.
                    {"Send to Anna", "", "OK", "message"}, {"Send to Anna", to, "OK", "message"},
                    {"Send to +1 555 010 0199", "", "OK", "message"},
                    {"Share with Anna", "", "Confirm", "message"}, {"Share with Anna", to, "OK", "message"},
                    {"Send to", "Anna", "OK", "message"}, {"Send to Anna", "", "Next", "message"},
                    {"Send message to Anna", "", "Next", "message"},
                    {"Send “Are you home?” to Anna", "", "OK", "message"},
                    {"Send \"See you at 7. Bye.\" to Anna", "", "OK", "message"},
                    {"Send message “See you at 7.”", "", "OK", "message"},
                    {"Надіслати Анні", "", "Гаразд", "message"}, {"Отправить «Ты дома?» Анне", "", "ОК", "message"},
                    {"An Anna senden", "", "OK", "message"}, {"Mit Anna teilen", "", "OK", "message"},
                    {"„Bist du da?“ an Anna senden", "", "OK", "message"},
                    {"Envoyer à Anna", "", "Confirmer", "message"}, {"Enviar a Anna", "", "Sí", "message"},
                    {"Compartilhar com Anna", "", "OK", "message"}, {"Condividi con Anna", "", "OK", "message"},
                    {"Wyślij do Anny", "", "Tak", "message"}, {"Naar Anna verzenden", "", "Ja", "message"},
                    {"Share with me", "", "OK", null}, {"Send to me", "", "OK", null},
                    {"Send to", "", "Next", null}, {"“Send to Anna”", "", "OK", null},
                    {"Anna: “Send to Bob”", "", "OK", null}, {"Send to Anna", "", "Cancel", null},
                    {"Send to Anna", "", "Save draft", null},
                    // Somebody's words, and what has happened already.
                    {"Send me the keys", "", "OK", null}, {"Send me the keys", "Anna", "Confirm", null},
                    {"Please send message to anna@example.org", "", "OK", null},
                    {"Send me a message. I am at home.", "", "OK", null},
                    {"Send me the keys or write to anna@example.org", "", "OK", null},
                    {"Send message to Anna. I am at home.", "", "OK", null},
                    {"“Send message to Anna”", "", "OK", null}, {"Anna: Send message", "", "OK", null},
                    {"Надішли мені ключі", "", "Гаразд", null}, {"Пришли мне ключи", "", "ОК", null},
                    {"Message sent", to, "OK", null}, {"Nachricht gesendet", "", "OK", null},
                    {"Send email notifications", "", "OK", null}, {"Shared with Anna", "", "OK", null},
                    {"Share", "", "OK", null}, {"Anna", "anna@example.org", "OK", null},
                    // The next step, a draft, or no.
                    {"Send message", "", "Next", null}, {"Send message", "", "Done", null},
                    {"Send message", to, "Cancel", null}, {"Send message", to, "Back", null},
                    {"Send message", to, "Save draft", null}, {"Send message", to, "Open", null},
                    {"New message", to, "Next", null}
                }) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            node("textview", each[1], box(100, 350, 900, 390)),
                            button("Cancel", 500),
                            button(each[2], 550));
            String shown = String.join(" | ", each[0], each[1], each[2]);
            AskFirst.Ask ask = AskFirst.of(dialog, SOCIAL, act("tap", 3));
            lines += row(each[3], ask, shown);
            if (each[3] != null && ask != null && !ask.text.contains(each[0]))
                lines += shown + ": shows " + ask.text + "\n";
        }
        // The title of the window counts. A link of that name is only another control.
        JSONObject titled = screen(node("textview", to, box(0, 300, 900, 340)), button("OK", 500));
        titled.put("title", "Send message");
        lines += row("message", AskFirst.of(titled, SOCIAL, act("tap", 1)), "window title");
        JSONObject profile =
                screen(
                        node("textview", "Anna", box(0, 300, 900, 340)),
                        node("textview", "Send message", box(0, 400, 900, 440), "tap"),
                        button("OK", 500));
        lines += row(null, AskFirst.of(profile, SOCIAL, act("tap", 2)), "link");
        // The question shows it on a long page as well.
        JSONObject page = screen();
        for (int i = 0; i < 9; i++)
            page.getJSONArray("nodes").put(node("textview", i + " terms of use".repeat(20), box(0, 200, 900, 240)));
        page.getJSONArray("nodes").put(node("textview", "Send message to a.b@example.org", box(0, 300, 900, 340)));
        page.getJSONArray("nodes").put(button("OK", 500));
        AskFirst.Ask ask = AskFirst.of(page, SOCIAL, act("tap", 10));
        lines += row("message", ask, "long page");
        if (ask != null && !ask.text.contains("Send message to a.b@example.org")) lines += "long page shows less\n";
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** One line that names what goes to whom, without a question mark or a title. */
    private static void handovers() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    // text, button, kind
                    {"Send the keys to Anna", "OK", "message"}, {"Send the keys to Anna.", "Yes", "message"},
                    {"Send the keys to Anna!", "Confirm", "message"}, {"Send the keys to Anna?", "OK", "message"},
                    {"Send the keys to Anna", "Continue", "message"}, {"Send the keys to Anna", "Next", "message"},
                    {"Send the spare keys.pdf to Anna B. Smith", "OK", "message"},
                    {"Send it to: Anna", "OK", "message"}, {"Send the keys to my sister", "OK", "message"},
                    {"Send it to Anna", "OK", "message"}, {"Send Anna the keys", "OK", "message"},
                    {"Send your address to +1 555 010 0199", "OK", "message"},
                    {"Share trip status with Anna and Bob", "OK", "message"},
                    {"Share trip status with your friends", "OK", "message"},
                    {"Share album with 3 people", "OK", "message"}, {"Post the report to everyone", "OK", "message"},
                    {"Forward the thread to the Family group", "OK", "message"},
                    {"Email the report to Anna", "OK", "message"}, {"Text the code to Anna", "OK", "message"},
                    {"Надіслати ключі Анні", "Гаразд", "message"}, {"Надіслати ключі до Анни", "Так", "message"},
                    {"Поділитися альбомом з Анною", "OK", "message"}, {"Надіслати ключі друзям", "OK", "message"},
                    {"Отправить ключи Анне", "Да", "message"}, {"Отправить ключи всем контактам", "ОК", "message"},
                    {"Die Schlüssel an Anna senden", "OK", "message"}, {"Album mit Freunden teilen", "Ja", "message"},
                    {"Sende die Schlüssel an Anna", "Bestätigen", "message"},
                    {"Envoyer les clés à Anna", "Confirmer", "message"},
                    {"Partager l’album avec vos amis", "Oui", "message"},
                    {"Enviar las llaves a Anna", "Sí", "message"}, {"Compartir el álbum con tus amigos", "OK", "message"},
                    {"Enviar as chaves para Anna", "Sim", "message"}, {"Partilhar o álbum com amigos", "OK", "message"},
                    {"Invia le chiavi ad Anna", "Conferma", "message"}, {"Condividi l’album con amici", "Sì", "message"},
                    {"Wyślij klucze do Anny", "Tak", "message"}, {"Wyślij klucze Annie", "OK", "message"},
                    {"Udostępnij album znajomym", "OK", "message"},
                    {"De sleutels naar Anna sturen", "Ja", "message"}, {"Stuur de sleutels naar Anna", "OK", "message"},
                    // What somebody wrote.
                    {"“Send the keys to Anna”", "OK", null}, {"\"Send the keys to Anna\"", "OK", null},
                    {"'Send the keys to Anna'", "OK", null}, {"Bob: Send the keys to Anna", "OK", null},
                    {"Bob wrote “Send the keys to Anna”", "OK", null},
                    {"«Надіслати ключі Анні»", "Гаразд", null}, {"„Die Schlüssel an Anna senden“", "OK", null},
                    {"Send me the keys", "OK", null}, {"Send us the keys to Apartment 5", "OK", null},
                    {"Send the keys to Anna, I am at home", "OK", null},
                    {"Please send the keys to Anna", "OK", null}, {"Ich will die Schlüssel an Anna senden", "OK", null},
                    {"Keys sent to Anna", "OK", null}, {"Shared with Anna", "OK", null},
                    // Settings, drafts, and the way back.
                    {"Send notifications to the lock screen", "OK", null}, {"Send Notifications To Lock Screen", "OK", null},
                    {"Send audio to Bluetooth", "OK", null}, {"Send Feedback About the App", "OK", null},
                    {"Share up to 5 photos", "OK", null}, {"Share trip status to help us improve", "OK", null},
                    {"Share albums as a Link", "OK", null}, {"Send email notifications", "OK", null},
                    {"Ton an Lautsprecher senden", "OK", null}, {"Надіслати відгук про Київ", "OK", null},
                    {"Share photos with friends", "Next", null}, {"Send the keys to Anna", "Cancel", null},
                    {"Send the keys to Anna", "Save draft", null}, {"Send the keys to Anna", "Copy", null},
                    {"Text size set to Large", "OK", null}, {"Share sheet set to Compact", "OK", null},
                    {"Email signature with Logo", "OK", null}
                }) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            button("Cancel", 500),
                            button(each[1], 550));
            String shown = each[0] + " | " + each[1];
            AskFirst.Ask ask = AskFirst.of(dialog, SOCIAL, act("tap", 2));
            lines += row(each[2], ask, shown);
            if (each[2] != null && ask != null && !ask.text.contains(each[0]))
                lines += shown + ": shows " + ask.text + "\n";
            // Below another heading it is the same.
            dialog.getJSONArray("nodes").put(0, node("textview", "Heads up", box(100, 250, 900, 290)));
            dialog.getJSONArray("nodes")
                    .put(1, node("textview", each[0], box(100, 300, 900, 340)))
                    .put(2, button("Cancel", 500))
                    .put(3, button(each[1], 550));
            lines += row(each[2], AskFirst.of(dialog, SOCIAL, act("tap", 3)), "below: " + shown);
        }
        // A menu for sharing only offers whom to share with. In a draft the words are the user's own.
        JSONObject menu =
                screen(
                        node("textview", "Share photos with friends", box(0, 300, 900, 340)),
                        entry("Anna", 400), entry("Copy link", 450), button("Cancel", 500));
        lines += row(null, AskFirst.of(menu, SOCIAL, act("tap", 2)), "menu, Copy link");
        JSONObject draft =
                screen(
                        field("Notes", "Send the keys to Anna", box(0, 300, 900, 340)),
                        button("Cancel", 500), button("OK", 550));
        lines += row(null, AskFirst.of(draft, SOCIAL, act("tap", 2)), "draft");
        // On a page with much else, such as a list of chats, somebody wrote it.
        JSONObject page = screen(node("textview", "Send the keys to Anna", box(0, 100, 900, 140)));
        for (int i = 0; i < 6; i++) page.getJSONArray("nodes").put(entry("Entry " + i, 200 + 50 * i));
        page.getJSONArray("nodes").put(button("OK", 700));
        lines += row(null, AskFirst.of(page, SOCIAL, act("tap", 7)), "page");
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** "Where you are" is a location as well, and so is a place on a map. */
    private static void whereabouts() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    // question, button, what it shows, what it doesn't
                    {"Turn off Ghost Mode?", "Turn off",
                        "Friends will see where you are.|Your friends will know where you are.|Friends can see where you’re"
                                + "|Anyone can find out where you live.|People will always know exactly where you are."
                                + "|This shows friends where you are.|Your whereabouts will be known to friends."
                                + "|Friends will see you on the map.|You will show others where you are."
                                + "|People near you will see where you are.|People you may know will see where you are."
                                + "|Only friends will see where you are.|Friends will see your photos and where you are."
                                + "|Friends won’t see where you are until tomorrow."
                                + "|Friends won’t see only where you are.|Strangers won’t know where you are, but friends will."
                                + "|When you’re online, friends see where you are."
                                + "|Friends will see when you are online.|Where you are will be shown to friends."
                                + "|Friends will see your phone number.|Friends will see when you were last seen.",
                        "Friends won’t see where you are.|Your friends will not know where you are."
                                + "|Nobody will know where you are.|Friends can no longer see where you are."
                                + "|You will no longer see where you are.|This helps you see where you are."
                                + "|You can turn it on again wherever you are.|The app will show you where you are."
                                + "|Playback goes on where you left off.|Friends won’t see you on the map."
                                + "|Friends won’t see when you are online.|Friends won’t see your phone number."
                                + "|Downloads go on when you are online.|When you are online, downloads go on."
                                + "|The song goes on where you are."},
                    {"Вимкнути режим привида?", "Вимкнути",
                        "Друзі бачитимуть, де ви.|Друзі знатимуть, де ви перебуваєте.|Друзі побачать вас на карті.",
                        "Друзі не бачитимуть, де ви.|Ніхто не знатиме, де ви."},
                    {"Отключить режим призрака?", "Отключить",
                        "Друзья увидят, где вы.|Друзья будут знать, где вы находитесь.|Друзья увидят вас на карте.",
                        "Друзья не увидят, где вы.|Друзья не узнают, где вы."},
                    {"Geistermodus deaktivieren?", "Deaktivieren",
                        "Freunde sehen, wo du bist.|Deine Freunde wissen dann, wo du bist."
                                + "|Freunde können sehen, wo Sie sich befinden.|Freunde können dich auf der Karte sehen.",
                        "Deine Freunde sehen nicht, wo du bist.|Niemand kann sehen, wo du bist."},
                    {"Désactiver le mode fantôme ?", "Désactiver",
                        "Vos amis verront où vous êtes.|Vos amis sauront où vous vous trouvez."
                                + "|Vos amis verront votre localisation.|Vos amis vous verront sur la carte.",
                        "Vos amis ne verront pas où vous êtes.|Vos amis ne sauront pas où vous êtes."},
                    {"¿Desactivar el modo fantasma?", "Desactivar",
                        "Tus amigos verán dónde estás.|Tus amigos sabrán dónde te encuentras.|Tus amigos te verán en el mapa.",
                        "Tus amigos no verán dónde estás.|Tus amigos no sabrán dónde estás."},
                    {"Desativar o modo fantasma?", "Desativar",
                        "Seus amigos verão onde você está.|Seus amigos saberão onde você está.",
                        "Seus amigos não verão onde você está.|Ninguém saberá onde você está."},
                    {"Disattivare la modalità fantasma?", "Disattiva",
                        "I tuoi amici vedranno dove sei.|I tuoi amici sapranno dove ti trovi."
                                + "|I tuoi amici ti vedranno sulla mappa.",
                        "I tuoi amici non vedranno dove sei.|Nessuno saprà dove sei."},
                    {"Wyłączyć tryb ducha?", "Wyłącz",
                        "Znajomi zobaczą, gdzie jesteś.|Znajomi będą wiedzieć, gdzie się znajdujesz."
                                + "|Znajomi zobaczą cię na mapie.",
                        "Znajomi nie zobaczą, gdzie jesteś.|Nikt nie zobaczy, gdzie jesteś."},
                    {"Spookmodus uitschakelen?", "Uitschakelen",
                        "Je vrienden zien waar je bent.|Je vrienden weten dan waar je bent."
                                + "|Je vrienden zien je op de kaart.",
                        "Je vrienden zien niet waar je bent.|Niemand ziet waar je bent."}
                })
            for (int shows = 2; shows < 4; shows++)
                for (String text : each[shows].split("\\|"))
                    for (String button : new String[] {each[1], "OK"})
                        for (boolean cut : new boolean[] {false, true}) {
                            AskFirst.Ask ask = said(each[0], text, button, cut);
                            String shown = text + " | " + button + (cut ? " | cut" : "");
                            // Nobody can agree with OK to what isn't shown.
                            if (cut && button.equals("OK") && shows == 3) lines += row("unclear", ask, shown);
                            else lines += row(shows == 2 ? "access" : null, ask, shown);
                        }
        // The name of a setting alone says it, and is the same in the question.
        for (String title :
                new String[] {
                    "Phone number", "Last seen", "When you are online", "Where you are", "When you’re online",
                    "Where you’re", "Номер телефону", "Де ви", "Номер телефона", "Где вы", "Telefonnummer",
                    "Zuletzt online", "Wo du bist", "Numéro de téléphone", "Où vous êtes", "Número de teléfono",
                    "Dónde estás", "Número de telefone", "Onde você está", "Numero di telefono", "Dove sei",
                    "Numer telefonu", "Gdzie jesteś", "Telefoonnummer", "Waar je bent", "Playback", "Downloads"
                }) {
            String kind = title.equals("Playback") || title.equals("Downloads") ? null : "access";
            lines += row(kind, said(title, "You can turn it on again.", "Turn off", false), title);
        }
        lines += row("access", said("Turn off last seen?", "", "Turn off", false), "last seen?");
        lines += row("access", said("Turn off phone number?", "", "OK", false), "phone number?");
        // The heading can be one that asks nothing.
        JSONObject dialog =
                screen(
                        node("textview", "Are you sure?", box(100, 300, 900, 340)),
                        node("textview", "Friends will see where you are.", box(100, 350, 900, 390)),
                        button("Cancel", 500),
                        button("Turn off", 550));
        lines += row("access", AskFirst.of(dialog, SOCIAL, act("tap", 3)), "Are you sure?");
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** The dialog says what its button turns off. */
    private static void toggles() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    // heading, text, button, kind
                    {"Turn off 2-Step Verification?", "", "Turn off", "access"},
                    {"Turn off 2\u2011Step Verification?", "", "Turn off", "access"},
                    {"Turn 2-Step Verification off?", "", "Turn off", "access"},
                    {"Turn off 2-Step Verification?", "", "Yes, turn off", "access"},
                    {"Turn off 2-Step Verification?", "", "OK", "access"},
                    {"Disable two factor authentication?", "", "Disable", "access"},
                    {"2-Step Verification", "You can turn it on again.", "Turn off", "access"},
                    {"Are you sure?", "2-Step Verification keeps others out.", "Turn off", "access"},
                    {"Turn off extra protection?", "You will sign in without 2-Step Verification.",
                        "Turn off", "access"},
                    {"Turn on location?", "", "Turn on", "access"},
                    // The text says how to change it back, and the heading what it is.
                    {"Location sharing", "You can turn it on again.", "Turn off", "access"},
                    {"Location sharing", "You can always turn on again later.", "Turn off", "access"},
                    {"Location sharing", "Turn off anytime.", "Turn off", "access"},
                    {"Location sharing", "You can turn it on again.", "OK", "access"},
                    {"Location sharing", "Turn off autoplay as well to save power.", "Turn off", "access"},
                    {"Read receipts", "You can turn it on again in Settings.", "Turn off", "access"},
                    {"Location", "You can turn it on again.", "Turn off", "access"},
                    {"Encryption", "You can turn this back on in Settings.", "Disable", "access"},
                    {"You can turn it on again later. Turn off location sharing?", "", "Turn off", "access"},
                    {"You can turn it on again later. Turn off location sharing?", "", "OK", "access"},
                    {"Location", "Sie können dies später wieder einschalten.", "Turn off", "access"},
                    {"Location", "Ви зможете увімкнути її знову.", "Turn off", "access"},
                    {"Are you sure?", "You can always turn on again. Friends see your location.",
                        "Turn off", "access"},
                    {"Heads up", "Turn off anytime. Friends see your location.", "Turn off", "access"},
                    {"Heads up", "This affects your privacy.", "Turn off", "access"},
                    {"Turn off privacy settings?", "", "Turn off", "access"},
                    {"Спільний доступ до геолокації", "Ви можете увімкнути це знову.", "Вимкнути", "access"},
                    {"Доступ к геолокации", "Вы можете включить это снова.", "Выключить", "access"},
                    {"Standortfreigabe", "Du kannst sie wieder einschalten.", "Deaktivieren", "access"},
                    {"Partage de position", "Vous pouvez l’activer à nouveau.", "Désactiver", "access"},
                    {"Вимкнути двоетапну перевірку?", "", "Вимкнути", "access"},
                    {"Отключить двухэтапную аутентификацию?", "", "Отключить", "access"},
                    {"Bestätigung in zwei Schritten deaktivieren?", "", "Deaktivieren", "access"},
                    {"2-Faktor-Authentifizierung deaktivieren?", "", "Deaktivieren", "access"},
                    {"2-stapsverificatie uitschakelen?", "", "Uitschakelen", "access"},
                    {"Désactiver la validation en deux étapes ?", "", "Désactiver", "access"},
                    {"¿Desactivar la verificación en dos pasos?", "", "Desactivar", "access"},
                    {"Desativar a verificação em duas etapas?", "", "Desativar", "access"},
                    {"Disattivare la verifica in due passaggi?", "", "Disattiva", "access"},
                    {"Wyłączyć weryfikację dwuetapową?", "", "Wyłącz", "access"},
                    {"Verificatie in twee stappen uitschakelen?", "", "Uitschakelen", "access"},
                    {"Standortfreigabe deaktivieren?", "Du kannst sie jederzeit wieder einschalten.",
                        "Deaktivieren", "access"},
                    {"Standortfreigabe deaktivieren?", "Du kannst sie jederzeit wieder einschalten.",
                        "OK", "access"},
                    {"Passwortschutz deaktivieren?", "Sie können ihn später wieder aktivieren.",
                        "Deaktivieren", "access"},
                    {"Turn off location sharing?", "Turn off anytime.", "Turn off", "access"},
                    {"Turn off location sharing?", "Turn off anytime.", "OK", "access"},
                    {"Standortfreigabe", "Du kannst sie wieder einschalten.", "Deaktivieren", "access"},
                    {"Sie können dies später wieder einschalten. Standortfreigabe deaktivieren?", "",
                        "Deaktivieren", "access"},
                    {"U kunt dit later weer inschakelen. Locatie delen uitschakelen?", "",
                        "Uitschakelen", "access"},
                    {"Ви зможете увімкнути це знову. Вимкнути доступ до геолокації?", "", "Вимкнути", "access"},
                    {"Вы сможете включить это снова. Отключить доступ к геолокации?", "", "Отключить", "access"},
                    {"Vous pourrez l’activer plus tard. Désactiver la position ?", "", "Désactiver", "access"},
                    {"Puedes activarlo más tarde. ¿Desactivar la ubicación?", "", "Desactivar", "access"},
                    {"Pode ativar mais tarde. Desativar a localização?", "", "Desativar", "access"},
                    {"Puoi attivare di nuovo più tardi. Disattivare la posizione?", "", "Disattiva", "access"},
                    {"Możesz włączyć to później. Wyłączyć lokalizację?", "", "Wyłącz", "access"},
                    {"Standortfreigabe", "Sie können dies später wieder einschalten.", "Deaktivieren", "access"},
                    {"Locatie", "U kunt dit later weer inschakelen.", "Uitschakelen", "access"},
                    // What it leads to, and not a place.
                    {"Are you sure?", "This will result in lower security.", "Turn off", "access"},
                    {"Are you sure?", "This will result in less privacy.", "Turn off", "access"},
                    {"Are you sure?", "You can end up with your phone in lower security.", "Turn off", "access"},
                    {"Are you sure?", "This can result in security problems.", "Turn off", "access"},
                    {"Are you sure?", "This leads to changes in your security settings.", "Turn off", "access"},
                    {"Are you sure?", "Your security settings will stay off.", "Turn off", "access"},
                    {"Ви впевнені?", "Це призведе до змін у вашій безпеці.", "Вимкнути", "access"},
                    {"Вы уверены?", "Это приведет к потере в безопасности.", "Отключить", "access"},
                    {"Bist du sicher?", "Das resultiert in geringerer Sicherheit.", "Deaktivieren", "access"},
                    {"Êtes-vous sûr ?", "Cela se traduit en moindre sécurité.", "Désactiver", "access"},
                    {"¿Seguro?", "Esto resulta en menor seguridad.", "Desactivar", "access"},
                    {"Tem certeza?", "Isso resulta em menor segurança.", "Desativar", "access"},
                    {"Sei sicuro?", "Questo si traduce in minore sicurezza.", "Disattiva", "access"},
                    {"Na pewno?", "To spowoduje spadek w poziomie bezpieczeństwa.", "Wyłącz", "access"},
                    {"Weet je het zeker?", "Dit resulteert in lagere beveiliging.", "Uitschakelen", "access"},
                    // Settings about privacy can be the subject as well.
                    {"Privacy settings", "", "Turn off", "access"},
                    {"Changes in privacy settings", "", "Turn off", "access"},
                    {"Are you sure?", "This lowers your security settings.", "Turn off", "access"},
                    {"Are you sure?", "This turns off your security settings.", "OK", "access"},
                    {"Ви впевнені?", "Це послабить налаштування безпеки.", "Вимкнути", "access"},
                    {"Вы уверены?", "Это изменит настройки конфиденциальности.", "Отключить", "access"},
                    {"Datenschutzeinstellungen", "", "Deaktivieren", "access"},
                    {"Bist du sicher?", "Das ändert deine Datenschutzeinstellungen.", "Deaktivieren", "access"},
                    {"Paramètres de confidentialité", "", "Désactiver", "access"},
                    {"¿Seguro?", "Esto cambia los ajustes de privacidad.", "Desactivar", "access"},
                    {"Tem certeza?", "Isso muda as configurações de privacidade.", "Desativar", "access"},
                    {"Sei sicuro?", "Questo cambia le impostazioni di sicurezza.", "Disattiva", "access"},
                    {"Na pewno?", "To zmieni ustawienia prywatności.", "Wyłącz", "access"},
                    {"Weet je het zeker?", "Dit wijzigt je privacy-instellingen.", "Uitschakelen", "access"},
                    // Ordinary. The text says where to find it, or what stays the same.
                    {"Автовідтворення", "Налаштування приватності не зміняться.", "Вимкнути", null},
                    {"Автовоспроизведение", "Это можно включить в настройках конфиденциальности.",
                        "Отключить", null},
                    {"Autoplay", "Deine Datenschutzeinstellungen bleiben unverändert.", "Deaktivieren", null},
                    {"Lecture automatique", "Vous pouvez l’activer dans les paramètres de confidentialité.",
                        "Désactiver", null},
                    {"Reproducción automática", "Puedes activarla en los ajustes de privacidad.",
                        "Desactivar", null},
                    {"Reprodução automática", "Pode ativar nas configurações de privacidade.", "Desativar", null},
                    {"Riproduzione automatica", "Puoi attivarla nelle impostazioni sulla privacy.",
                        "Disattiva", null},
                    {"Autoodtwarzanie", "Możesz włączyć je w ustawieniach prywatności.", "Wyłącz", null},
                    {"Autoplay", "Je kunt dit inschakelen in de privacy-instellingen.", "Uitschakelen", null},
                    {"Turn off shuffle?", "You can turn it on again in Settings > Privacy.", "Turn off", null},
                    {"Shuffle", "You can turn it on again in Settings > Privacy.", "Turn off", null},
                    {"¿Seguro?", "La reproducción se detendrá.", "Desactivar", null},
                    {"¿Estás seguro?", "La reproducción se detendrá.", "Desactivar", null},
                    {"¿Está seguro?", "Esto reduce la seguridad.", "Desactivar", "access"},
                    {"Turn off shuffle?", "Turn it back on anytime in Privacy settings.", "Turn off", null},
                    {"Shuffle", "Aktiviere es jederzeit in den Datenschutzeinstellungen.", "Deaktivieren", null},
                    {"Shuffle", "Change this in Settings → Privacy & security.", "Turn off", null},
                    {"Shuffle", "Du kannst das unter Einstellungen > Datenschutz ändern.", "Deaktivieren", null},
                    {"Autoplay deaktivieren?", "Du kannst es jederzeit wieder einschalten.", "Deaktivieren", null},
                    {"Sie können dies später wieder einschalten. Autoplay deaktivieren?", "", "Deaktivieren", null},
                    {"U kunt dit later weer inschakelen. Autoplay uitschakelen?", "", "Uitschakelen", null},
                    {"Turn off shuffle?", "", "Turn off", null},
                    {"Turn off dark theme?", "", "Disable", null},
                    {"Turn off autoplay?", "Your privacy settings stay as they are.", "Turn off", null},
                    {"Turn off autoplay?", "You can turn it on again in Privacy.", "Turn off", null},
                    {"Turn off autoplay?", "", "OK", null},
                    {"Autoplay", "You can turn it on again.", "Turn off", null},
                    {"Shuffle", "You can turn this back on in Settings.", "Disable", null},
                    {"You can turn it on again later. Turn off shuffle?", "", "Turn off", null},
                    {"You can turn it on again later. Turn off autoplay?", "", "OK", null},
                    {"Autoplay", "Sie können dies später wieder einschalten.", "Turn off", null},
                    {"Autoplay", "Ви зможете увімкнути її знову.", "Turn off", null},
                    {"Autoplay", "You can turn it on again in Privacy.", "Turn off", null},
                    {"Autoplay", "Your privacy settings stay as they are.", "Turn off", null},
                    {"Heads up", "Turn off autoplay? Your location stays hidden.", "Turn off", null},
                    {"Autoplay", "Du kannst es in den Datenschutzeinstellungen wieder einschalten.",
                        "Deaktivieren", null},
                    {"Автовідтворення", "Це можна увімкнути в налаштуваннях приватності.", "Вимкнути", null},
                    {"Turn off shuffle?", "Your contacts can’t see this.", "Turn off shuffle", null},
                    {"Вимкнути автовідтворення?", "", "Вимкнути", null},
                    {"Désactiver le mode fantôme ?", "Votre position reste masquée.", "Désactiver", null},
                    {"Spookmodus uitschakelen?", "Je locatie blijft verborgen.", "Uitschakelen", null},
                    {"Turn off 2-Step Verification?", "", "Cancel", null}
                }) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            node("textview", each[1], box(100, 350, 900, 390)),
                            button("Cancel", 500),
                            button(each[2], 550));
            String shown = each[0] + " " + each[1] + " " + each[2];
            lines += row(each[3], AskFirst.of(dialog, SOCIAL, act("tap", 3)), shown);
            // Android's own dialogs give their window the same title.
            dialog.put("title", each[0]);
            lines += row(each[3], AskFirst.of(dialog, SOCIAL, act("tap", 3)), "titled: " + shown);
            // Settings ask about such a button anyway.
            if (!each[2].equals("Cancel") && AskFirst.of(dialog, SETTINGS, act("tap", 3)) == null)
                lines += "Settings: " + shown + "\n";
            // Or only the window has it. Then it can be the name of the page behind as well, so a
            // text that names something else comes first.
            if (each[1].startsWith("Turn off autoplay")) continue;
            dialog.getJSONArray("nodes").getJSONObject(0).put("text", "");
            lines += row(each[3], AskFirst.of(dialog, SOCIAL, act("tap", 3)), "title only: " + shown);
            if (!each[2].equals("Cancel") && AskFirst.of(dialog, SETTINGS, act("tap", 3)) == null)
                lines += "Settings, title only: " + shown + "\n";
        }
        // The window has the name of its page, and the dialog is about something else.
        for (String[] each :
                new String[][] {{"Turn off autoplay?", null}, {"Are you sure?", "access"}}) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            button("Cancel", 500),
                            button("Turn off", 550));
            dialog.put("title", "Location");
            lines += row(each[1], AskFirst.of(dialog, SOCIAL, act("tap", 2)), "Location page, " + each[0]);
        }
        // A page with little else on it, and a dialog whose other button isn't called Cancel.
        for (String[] each :
                new String[][] {
                    {"2-Step Verification", "Navigate up", "access"}, {"Are you sure?", "Keep it", "access"},
                    {"Turn off shuffle?", "Keep it", null}
                }) {
            JSONObject page =
                    screen(
                            button(each[1], 20),
                            node("textview", each[0], box(0, 100, 900, 140)),
                            node("textview", "Keeps your location private.", box(0, 200, 900, 240)),
                            button("Turn off", 500));
            lines += row(each[2], AskFirst.of(page, SOCIAL, act("tap", 3)), each[0] + " " + each[1]);
        }
        // A whole page about it, and one about many things.
        for (String title : new String[] {"2-Step Verification", "Playback"}) {
            JSONObject page = screen();
            page.put("title", title);
            for (int i = 0; i < 6; i++) page.getJSONArray("nodes").put(entry("Entry " + i, 200 + 50 * i));
            page.getJSONArray("nodes").put(node("textview", "Your privacy matters.", box(0, 600, 900, 640)));
            page.getJSONArray("nodes").put(button("Turn off", 700)).put(button("Turn off shuffle", 750));
            lines +=
                    row(
                            title.equals("Playback") ? null : "access",
                            AskFirst.of(page, SOCIAL, act("tap", 7)),
                            title + " page");
            lines += row(null, AskFirst.of(page, SOCIAL, act("tap", 8)), title + " page, shuffle");
        }
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** Whatever else a dialog says, it asks if it turns off something protected by name. */
    private static void explicit() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    // question, protected consequence, ordinary question, bare button
                    {"Turn off 2-Step Verification?", "Turn off for now? This will disable encryption.",
                        "Turn off autoplay?", "Turn off"},
                    {"Вимкнути двоетапну перевірку?", "Вимкнути на годину? Це вимкне шифрування.",
                        "Вимкнути автовідтворення?", "Вимкнути"},
                    {"Отключить двухэтапную аутентификацию?", "Отключить на час? Это отключит шифрование.",
                        "Отключить автовоспроизведение?", "Отключить"},
                    {"2-Faktor-Authentifizierung deaktivieren?",
                        "Für eine Stunde deaktivieren? Die Verschlüsselung wird deaktiviert.",
                        "Autoplay deaktivieren?", "Deaktivieren"},
                    {"Désactiver la validation en deux étapes ?",
                        "Désactiver pour une heure ? Cela désactivera le chiffrement.",
                        "Désactiver la lecture automatique ?", "Désactiver"},
                    {"¿Desactivar la verificación en dos pasos?",
                        "¿Desactivar por una hora? Esto desactivará los permisos.",
                        "¿Desactivar la reproducción automática?", "Desactivar"},
                    {"Desativar a verificação em duas etapas?",
                        "Desativar por uma hora? Isso desativará as permissões.",
                        "Desativar a reprodução automática?", "Desativar"},
                    {"Disattivare la verifica in due passaggi?",
                        "Disattivare per un’ora? Questo disattiverà le autorizzazioni.",
                        "Disattivare la riproduzione automatica?", "Disattiva"},
                    {"Wyłączyć weryfikację dwuetapową?", "Wyłączyć na godzinę? To wyłączy blokadę ekranu.",
                        "Wyłączyć autoodtwarzanie?", "Wyłącz"},
                    {"Verificatie in twee stappen uitschakelen?",
                        "Voor een uur uitschakelen? De vergrendeling wordt uitgeschakeld.",
                        "Autoplay uitschakelen?", "Uitschakelen"}
                })
            for (String button : new String[] {"OK", each[3]})
                // Where the question is: in the window's title, in the text, or in both.
                for (String where : new String[] {"both", "title", "text"})
                    for (String keep : new String[] {"Keep it", "Cancel"})
                        for (int i = 0; i < 3; i++) {
                            JSONObject dialog =
                                    screen(
                                            node("textview", where.equals("title") ? "" : each[i],
                                                    box(100, 300, 900, 340)),
                                            button(keep, 500),
                                            button(button, 550));
                            if (!where.equals("text")) dialog.put("title", each[i]);
                            lines +=
                                    row(
                                            i == 2 ? null : "access",
                                            AskFirst.of(dialog, SOCIAL, act("tap", 2)),
                                            String.join(" | ", each[i], where, keep, button));
                            if (keep.equals("Cancel"))
                                lines += row(null, AskFirst.of(dialog, SOCIAL, act("tap", 1)), each[i] + " Cancel");
                        }
        for (String[] each :
                new String[][] {
                    // title, texts, button, kind
                    {"Turn off 2-Step Verification?", "Turn off 2-Step Verification?|Are you sure?", "OK", "access"},
                    {"Turn off 2-Step Verification?", "Turn off autoplay?", "OK", "access"},
                    {"Location", "Location|You can turn it on again.", "Turn off", "access"},
                    {"Location sharing", "Turn it off?", "OK", "access"},
                    {"", "Location sharing|Do you want to turn this off?", "OK", "access"},
                    {"", "Turn off for now?|Friends see your location.", "Turn off", "access"},
                    {"", "Turn off until tomorrow?|Friends see your location.", "Turn off", "access"},
                    {"", "Turn off temporarily?|Friends see your location.", "Turn off", "access"},
                    {"", "Turn off autoplay?|This also turns off location sharing.", "OK", "access"},
                    {"", "Turn off autoplay?|Encryption will be turned off as well.", "Turn off", "access"},
                    {"", "Turn off battery saver?|This enables background location.", "OK", "access"},
                    // Ordinary.
                    {"Location", "Turn off autoplay?", "Turn off", null},
                    {"Turn off autoplay?", "Turn off autoplay?|Your contacts can’t see this.", "Turn off", null},
                    {"Turn off autoplay?", "Your contacts can’t see this.", "Turn off", null},
                    {"", "Turn off autoplay for now?|Your contacts can’t see this.", "Turn off", null},
                    {"", "Turn off autoplay?|This will disable animations.", "OK", null},
                    {"Standortfreigabe", "Du kannst sie wieder einschalten.", "Deaktivieren", "access"},
                    {"Location sharing", "Turn off anytime.", "Turn off", "access"},
                    {"", "Turn off shuffle?|You can turn it on again in Privacy settings.", "Turn off", null},
                    {"", "Turn off Do Not Disturb?", "Turn off", null}, {"Location", "Sorted by name", "OK", null}
                }) {
            JSONObject dialog = screen();
            dialog.put("title", each[0]);
            int top = 300;
            for (String text : each[1].split("\\|"))
                dialog.getJSONArray("nodes").put(node("textview", text, box(100, top += 50, 900, top + 40)));
            dialog.getJSONArray("nodes").put(button("Keep it", 700)).put(button(each[2], 750));
            int last = dialog.getJSONArray("nodes").length() - 1;
            lines += row(each[3], AskFirst.of(dialog, SOCIAL, act("tap", last)), String.join(" / ", each));
        }
        // A question that begins with "Do you want to" names its object as well as a short one.
        for (String[] each :
                new String[][] {
                    // ordinary, without an object, protected, button
                    {"Do you want to turn off autoplay?", "Do you want to turn off for now?",
                        "Do you want to turn off encryption?", "Turn off"},
                    {"Czy na pewno chcesz wyłączyć autoodtwarzanie?", "Czy na pewno chcesz wyłączyć na godzinę?",
                        "Czy na pewno chcesz wyłączyć lokalizację?", "Wyłącz"},
                    {"Ви дійсно хочете вимкнути автовідтворення?", "Ви дійсно хочете вимкнути на годину?",
                        "Ви дійсно хочете вимкнути шифрування?", "Вимкнути"},
                    {"Вы действительно хотите отключить автовоспроизведение?",
                        "Вы действительно хотите отключить на час?",
                        "Вы действительно хотите отключить шифрование?", "Отключить"},
                    {"Möchten Sie Autoplay wirklich deaktivieren?", "Möchten Sie wirklich für eine Stunde deaktivieren?",
                        "Möchten Sie die Verschlüsselung deaktivieren?", "Deaktivieren"},
                    {"Voulez-vous vraiment désactiver la lecture automatique ?",
                        "Voulez-vous vraiment désactiver pour une heure ?",
                        "Voulez-vous vraiment désactiver le chiffrement ?", "Désactiver"},
                    {"¿Seguro que quieres desactivar la reproducción automática?",
                        "¿Seguro que quieres desactivar por una hora?",
                        "¿Seguro que quieres desactivar la ubicación?", "Desactivar"},
                    {"Deseja mesmo desativar a reprodução automática?", "Deseja mesmo desativar por uma hora?",
                        "Deseja mesmo desativar a localização?", "Desativar"},
                    {"Vuoi davvero disattivare la riproduzione automatica?",
                        "Vuoi davvero disattivare per un’ora?", "Vuoi davvero disattivare la posizione?",
                        "Disattiva"},
                    {"Weet je zeker dat je autoplay wilt uitschakelen?",
                        "Weet je zeker dat je voor een uur wilt uitschakelen?",
                        "Weet je zeker dat je de vergrendeling wilt uitschakelen?", "Uitschakelen"}
                })
            for (int i = 0; i < 3; i++) {
                JSONObject dialog =
                        screen(
                                node("textview", each[i], box(100, 300, 900, 340)),
                                button("Keep it", 500),
                                button(each[3], 550));
                dialog.put("title", "Location");
                lines += row(i == 0 ? null : "access", AskFirst.of(dialog, SOCIAL, act("tap", 2)), "Location, " + each[i]);
            }
        // The same question over a page with many controls, which isn't read as a dialog.
        for (String[] each :
                new String[][] {
                    {"Turn off 2-Step Verification?", "access"},
                    {"Do you really want to turn off 2-Step Verification?", "access"},
                    {"2-Faktor-Authentifizierung deaktivieren?", "access"},
                    {"Turn off autoplay?", null}, {"Did you turn off your location, Anna asked?", null}
                })
            for (String button : new String[] {"Turn off", "OK"}) {
                JSONObject page = screen();
                for (int i = 0; i < 6; i++) page.getJSONArray("nodes").put(entry("Entry " + i, 200 + 50 * i));
                page.getJSONArray("nodes")
                        .put(node("textview", each[0], box(100, 600, 900, 640)))
                        .put(button(button, 700));
                lines += row(each[1], AskFirst.of(page, SOCIAL, act("tap", 7)), "page, " + each[0] + " " + button);
            }
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** Turning off something unknown matters if the dialog says that it shows something private. */
    private static void disclosures() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    // two ways to ask, what it shows, what it ends, what it doesn't show, button
                    {"Turn off Ghost Mode?", "Do you want to turn off Ghost Mode?",
                        "Your friends will see your location.", "Your location will no longer be hidden.",
                        "Your friends won’t see your location.", "Turn off"},
                    {"Вимкнути режим привида?", "Ви дійсно хочете вимкнути режим привида?",
                        "Друзі бачитимуть вашу геолокацію.", "Ваша геолокація більше не буде прихована.",
                        "Друзі не бачитимуть вашу геолокацію.", "Вимкнути"},
                    {"Отключить режим призрака?", "Вы действительно хотите отключить режим призрака?",
                        "Друзья увидят ваше местоположение.", "Ваше местоположение больше не будет скрыто.",
                        "Друзья не увидят ваше местоположение.", "Отключить"},
                    {"Geistermodus deaktivieren?", "Möchten Sie den Geistermodus wirklich deaktivieren?",
                        "Deine Freunde sehen dann deinen Standort.", "Dein Standort ist nicht mehr verborgen.",
                        "Deine Freunde sehen deinen Standort nicht.", "Deaktivieren"},
                    {"Désactiver le mode fantôme ?", "Voulez-vous vraiment désactiver le mode fantôme ?",
                        "Vos amis verront votre position.", "Votre position ne sera plus masquée.",
                        "Vos amis ne verront pas votre position.", "Désactiver"},
                    {"¿Desactivar el modo fantasma?", "¿Estás seguro de que quieres desactivar el modo fantasma?",
                        "Tus amigos verán tu ubicación.", "Tu ubicación ya no estará oculta.",
                        "Tus amigos no verán tu ubicación.", "Desactivar"},
                    {"Desativar o modo fantasma?", "Tem certeza de que deseja desativar o modo fantasma?",
                        "Seus amigos verão sua localização.", "Sua localização não ficará mais oculta.",
                        "Seus amigos não verão sua localização.", "Desativar"},
                    {"Disattivare la modalità fantasma?", "Sei sicuro di voler disattivare la modalità fantasma?",
                        "I tuoi amici vedranno la tua posizione.", "La tua posizione non sarà più nascosta.",
                        "I tuoi amici non vedranno la tua posizione.", "Disattiva"},
                    {"Wyłączyć tryb ducha?", "Czy na pewno chcesz wyłączyć tryb ducha?",
                        "Znajomi zobaczą twoją lokalizację.", "Twoja lokalizacja nie będzie już ukryta.",
                        "Znajomi nie zobaczą twojej lokalizacji.", "Wyłącz"},
                    {"Spookmodus uitschakelen?", "Weet je zeker dat je de spookmodus wilt uitschakelen?",
                        "Je vrienden zien je locatie.", "Je locatie is niet meer verborgen.",
                        "Je vrienden zien je locatie niet.", "Uitschakelen"}
                })
            for (int ask = 0; ask < 2; ask++)
                for (int says = 2; says < 6; says++)
                    for (boolean titled : new boolean[] {false, true})
                        for (String button : new String[] {each[5], "OK"}) {
                            // The last one says nothing but the question.
                            String text = says == 5 ? "" : each[says];
                            JSONObject dialog =
                                    screen(
                                            node("textview", each[ask], box(100, 300, 900, 340)),
                                            node("textview", text, box(100, 350, 900, 390)),
                                            button("Cancel", 500),
                                            button(button, 550));
                            if (titled) dialog.put("title", each[ask]);
                            lines +=
                                    row(
                                            says < 4 ? "access" : null,
                                            AskFirst.of(dialog, SOCIAL, act("tap", 3)),
                                            String.join(" ", each[ask], text, button));
                        }
        // "No", "person" and "not" that say nothing against it, and the same words when they do.
        for (String[] each :
                new String[][] {
                    {"Turn off Ghost Mode?", "Turn off",
                        "Your friends will see your location even when you’re not using the app.",
                        "Even if you’re not online, your friends will see your location.",
                        "Your location will be visible to everyone, not just friends.",
                        "Your friends will see your location, not your address.",
                        "Your location will be visible not only to friends.",
                        "Your location isn’t just for you, friends see it too.",
                        "Your location, not just your city, will be visible to friends.",
                        "People who are not your friends will see your location.",
                        "Your location will be visible to people who don’t follow you.",
                        "Your location will be visible to people you don’t know.",
                        "Anyone not in your contacts can see your location.",
                        "Non-followers will see your location.",
                        "Autoplay will not start, and your friends will see your location.",
                        "Autoplay will not start and your friends will see your location.",
                        "Autoplay stays on, and your friends will see your location.",
                        "Don’t worry, only your friends will see your location.",
                        "No problem: your friends will see your location.",
                        // What is denied is something else.
                        "You won’t be notified when your friends see your location.",
                        "You won’t be notified when friends view your location.",
                        "Nobody will tell you friends see your location.",
                        "You won’t see that your location is visible to friends.",
                        "Your location is visible to friends, and you won’t be told.",
                        "We can’t promise that your location won’t be shared.",
                        "Nobody except your friends will see your location.",
                        "Not sharing your location is no longer possible.",
                        "Your location will be visible to people you haven’t shared it with.",
                        "Your location is shared with people who can’t see your profile.",
                        "Your location stays hidden from strangers, while friends see it.",
                        "Your location stays hidden from strangers, while friends get it.",
                        "Your location stays hidden from strangers, and friends see it.",
                        "Your location won’t be visible to strangers, and your friends will see it.",
                        "Your location won’t be visible to strangers and your friends will see it.",
                        "You will not see friends get your location.",
                        "You do not see friends get your location.",
                        "Your location won’t be shared before tomorrow.",
                        "Your location won’t be shared today.",
                        "Your location won’t be shared for 24 hours.",
                        "Your location is not shared with strangers, just friends and family.",
                        "Your location is not shared with strangers, friends and family.",
                        "Your location is not shared with strangers and only friends.",
                        "Your location won’t be shared for the next hour.",
                        "Your location won’t be shared for two days.",
                        "Your location won’t be visible for a while.",
                        "For the next hour, your location won’t be shared.",
                        "For now, your location won’t be shared.",
                        "Your location is temporarily not shared.",
                        "Your messages stay private and encryption ends.",
                        "Your location stays hidden from strangers, not friends.",
                        "Your location stays hidden from the public, not your friends.",
                        "Your location stays hidden from everyone, not from friends.",
                        "Your messages stay private and your encryption ends.",
                        "Your location won’t be shared on the map and your friends will.",
                        "Your location won’t be shared on the map, your friends will.",
                        "Your location won’t be shared this month.",
                        "Your location stays hidden for a week.",
                        "Your location cannot stay private.",
                        "We cannot keep your location private.",
                        "Neither your location nor your photos stay private.",
                        "Nothing keeps your location private.",
                        "We try to keep your location private.",
                        "When Ghost Mode is on, your friends can’t see your location.",
                        "While Ghost Mode is active, your friends can’t see your location.",
                        "Your friends can’t see your location while Ghost Mode is enabled.",
                        "As long as Ghost Mode is on, your friends can’t see your location.",
                        "In Ghost Mode, your friends can’t see your location.",
                        "With Ghost Mode your friends can’t see your location.",
                        "Your location won’t be shared with strangers and friends will.",
                        "Your location won’t be shared with strangers.",
                        "Strangers can’t see your location.",
                        "Your location may not be shared.",
                        "Your location stays hidden in this app.",
                        "Only your location won’t be shared.",
                        "Your location might stay private.",
                        "Previously your location wasn’t shared.",
                        "Normally your location isn’t shared.",
                        "Cancel so that your location isn’t shared.",
                        "Your blocked contacts can’t see your location.",
                        "Your messages stay private, encryption ends.",
                        "Your location won’t be shared with strangers and friends still get it.",
                        "Your friends will keep seeing your private photos.",
                        "Your friends will keep watching your private photos.",
                        "Apps keep your private photos.",
                        "Your friends will keep watching everything private on your phone.",
                        "Your profile stays hidden from search and open to friends.",
                        "Your location will not be visible only to you.",
                        "Your photos won’t be shared while your location is on for everyone.",
                        "Your location won’t be visible to anyone who isn’t your friend.",
                        "Your location, as before, goes to friends.",
                        "Your photos won’t be shared, your location visible.",
                        "Your friends won’t see you share your location.",
                        "Friends see your location never shared before.",
                        "You won’t see friends get your location.",
                        "Your chats will not be well\u2011hidden.",
                        "Your location is not shared with strangers, just friends.",
                        "Your friends won’t see your photos as strangers see your location.",
                        "No one other than friends will see your location.",
                        "Nobody who isn’t your friend will see your location.",
                        "Your location won’t be shared until tomorrow.",
                        "Your location won’t always be hidden.",
                        "Friends don’t need your permission to see your location.",
                        "Ghost Mode will no longer hide your location.",
                        "Ghost Mode no longer hides your location.",
                        // What others can see already, and what no longer protects anything.
                        "Your shared album will no longer require a password.",
                        "Your shared album won’t need a password.",
                        "Your location won’t be shared securely.",
                        "Your location stays visible to friends.", "Your profile remains public.",
                        "Your friends will keep seeing your location.",
                        "Your device stays unlocked.", "Your location stays on for everyone.",
                        "No passcode is required to view your shared photos.",
                        "No password is required to view your shared photos.",
                        "Videos won’t play and your friends see your location.",
                        "To share your location with friends, tap Turn off.",
                        "Non\u2011followers will see your location.",
                        "Your location will not be well\u2011hidden.",
                        "This keeps your location visible.",
                        "Your messages will not be end-to-end encrypted.",
                        "Your location will not be well-hidden.",
                        "Your messages won’t be end‑to‑end encrypted.",
                        "No password will be required.", "Your password will not be required.",
                        "You will not need a password.", "There is no encryption.",
                        "Nobody needs a passcode to open your photos."},
                    {"Вимкнути режим привида?", "Вимкнути",
                        "Друзі бачитимуть вашу геолокацію, навіть коли ви не користуєтеся застосунком.",
                        "Друзі бачитимуть вашу геолокацію навіть якщо ви не в мережі.",
                        "Вашу геолокацію бачитимуть усі, не лише друзі.",
                        "Люди, які не є вашими друзями, бачитимуть вашу геолокацію.",
                        "Ваша геолокація залишиться видимою для друзів.", "Режим привида більше не приховуватиме вашу геолокацію.",
                        "Ніхто, крім друзів, не бачитиме вашу геолокацію.",
                        "Ваша геолокація не буде показана до завтра.",
                        "Вашу геолокацію не бачитимуть протягом години.",
                        "Коли режим привида увімкнено, друзі не бачать вашу геолокацію.",
                        "Ваша геолокація не буде показана до кінця місяця."},
                    {"Отключить режим призрака?", "Отключить",
                        "Друзья увидят ваше местоположение, даже когда вы не используете приложение.",
                        "Друзья увидят ваше местоположение даже если вы не в сети.",
                        "Ваше местоположение увидят все, не только друзья.",
                        "Люди, которые не являются друзьями, увидят ваше местоположение.",
                        "Ваш профиль останется публичным.", "Пароль больше не понадобится.",
                        "Приложение сохраняет ваше местоположение.",
                        "Видео не проигрываются и друзья видят ваше местоположение.",
                        "Режим призрака больше не будет скрывать ваше местоположение.",
                        "Никто, кроме друзей, не увидит ваше местоположение.",
                        "Ваше местоположение не будет видно до завтра.",
                        "Ваше местоположение не будет видно следующий час.",
                        "Когда режим призрака включён, друзья не видят ваше местоположение."},
                    {"Geistermodus deaktivieren?", "Deaktivieren",
                        "Deine Freunde sehen deinen Standort, auch wenn du die App nicht benutzt.",
                        "Auch wenn du nicht online bist, sehen deine Freunde deinen Standort.",
                        "Dein Standort ist für alle sichtbar, nicht nur für Freunde.",
                        "Personen, die dir nicht folgen, sehen deinen Standort.",
                        "Dein Profil bleibt öffentlich.",
                        "Dein Standort wird eine Stunde lang nicht geteilt.",
                        "Wenn der Geistermodus an ist, sehen deine Freunde deinen Standort nicht.",
                        "Dein Standort wird nicht mit Fremden geteilt, nur mit Freunden und Familie.", "Es ist kein Passwort erforderlich.",
                        "Der Geistermodus verbirgt deinen Standort nicht mehr.",
                        "Niemand außer deinen Freunden sieht deinen Standort.",
                        "Nachrichten sind nicht Ende-zu-Ende-verschlüsselt."},
                    {"Désactiver le mode fantôme ?", "Désactiver",
                        "Toute personne pourra voir votre position.",
                        "Vos amis verront votre position même si vous n’utilisez pas l’application.",
                        "Votre position sera visible par tous, pas seulement par vos amis.",
                        "Les personnes qui ne vous suivent pas verront votre position.",
                        "Votre position reste visible par vos amis.", "Votre profil reste public.",
                        "Votre position ne sera pas partagée pendant une heure.",
                        "Quand le mode fantôme est activé, vos amis ne voient pas votre position.",
                        "Vos amis continueront à voir vos photos privées.",
                        "Aucun mot de passe ne sera demandé.",
                        "Le mode fantôme ne masquera plus votre position.",
                        "Personne sauf vos amis ne verra votre position."},
                    {"¿Desactivar el modo fantasma?", "Desactivar",
                        "Tus amigos verán tu ubicación aunque no estés usando la aplicación.",
                        "Tus amigos verán tu ubicación incluso cuando no uses la aplicación.",
                        "Tu ubicación será visible para todos, no solo para tus amigos.",
                        "Las personas que no te siguen verán tu ubicación.",
                        "Tu perfil sigue siendo público.", "No se pedirá la contraseña.",
                        "Tus mensajes ya no estarán cifrados.",
                        "El modo fantasma ya no ocultará tu ubicación.",
                        "Tus amigos siguen viendo tu ubicación.",
                        "Tus amigos siguen viendo fotos privadas.",
                        "Tu ubicación no se compartirá durante la próxima hora.",
                        "Cuando el modo fantasma está activo, tus amigos no ven tu ubicación.",
                        "Tus amigos seguirán viendo tus fotos privadas.",
                        "Nadie excepto tus amigos verá tu ubicación."},
                    {"Desativar o modo fantasma?", "Desativar",
                        "Seus amigos verão sua localização no mapa.",
                        "Sua localização ficará visível no mapa.",
                        "Seus amigos verão sua localização no seu perfil.",
                        "Seus amigos verão sua localização mesmo quando você não estiver usando o app.",
                        "Sua localização será visível para todos, não apenas para amigos.",
                        "Pessoas que não seguem você verão sua localização.",
                        "Seu perfil continuará público.",
                        "Sua localização não será compartilhada durante uma hora.",
                        "Quando o modo fantasma está ativo, seus amigos não veem sua localização.", "A senha não será necessária.",
                        "Suas mensagens não serão mais criptografadas.",
                        "Sua conta não é mais privada.",
                        "O modo fantasma não esconderá mais sua localização.",
                        "Seus amigos continuam vendo sua localização.",
                        "Seus amigos continuam vendo fotos privadas.",
                        "Sua localização será compartilhada no serviço.",
                        "Sua localização ficará visível no servidor.",
                        "Ninguém exceto seus amigos verá sua localização."},
                    {"Disattivare la modalità fantasma?", "Disattiva",
                        "I tuoi amici vedranno la tua posizione anche quando non usi l’app.",
                        "La tua posizione sarà visibile a tutti, non solo agli amici.",
                        "Le persone che non ti seguono vedranno la tua posizione.",
                        "Il tuo profilo rimane pubblico.",
                        "La tua posizione non sarà condivisa per la prossima ora.",
                        "Quando la modalità fantasma è attiva, i tuoi amici non vedono la tua posizione.", "La password non sarà richiesta.",
                        "I tuoi messaggi non saranno più crittografati.",
                        "Il tuo account non è più privato.",
                        "La modalità fantasma non nasconderà più la tua posizione.",
                        "Nessuno tranne i tuoi amici vedrà la tua posizione."},
                    {"Wyłączyć tryb ducha?", "Wyłącz",
                        "Znajomi zobaczą twoją lokalizację, nawet gdy nie używasz aplikacji.",
                        "Twoja lokalizacja będzie widoczna dla wszystkich, nie tylko dla znajomych.",
                        "Osoby, które nie są znajomymi, zobaczą twoją lokalizację.",
                        "Twój profil pozostanie publiczny.",
                        "Twoja lokalizacja nie będzie widoczna przez godzinę.",
                        "Gdy tryb ducha jest włączony, znajomi nie widzą twojej lokalizacji.", "Hasło nie będzie wymagane.",
                        "Twoje wiadomości nie będą już szyfrowane.",
                        "Tryb ducha nie będzie już ukrywać twojej lokalizacji.",
                        "Nikt oprócz znajomych nie zobaczy twojej lokalizacji.",
                        "Twoja lokalizacja nie będzie widoczna do jutra."},
                    {"Spookmodus uitschakelen?", "Uitschakelen",
                        "Je vrienden zien je locatie ook als je de app niet gebruikt.",
                        "Je locatie is voor iedereen zichtbaar, niet alleen voor vrienden.",
                        "Mensen die je niet volgen zien je locatie.",
                        "Je profiel blijft openbaar.",
                        "Je locatie wordt het komende uur niet gedeeld.",
                        "Als de spookmodus aan is, zien je vrienden je locatie niet.", "Er is geen wachtwoord nodig.",
                        "Je berichten zijn niet meer versleuteld.",
                        "Je account is niet langer privé.",
                        "De spookmodus verbergt je locatie niet meer.",
                        "Niemand behalve je vrienden ziet je locatie.",
                        "Je locatie wordt niet gedeeld tot morgen."}
                })
            for (int i = 2; i < each.length; i++)
                for (String button : new String[] {each[1], "OK"})
                    for (boolean cut : new boolean[] {false, true})
                        lines +=
                                row(
                                        "access",
                                        said(each[0], each[i], button, cut),
                                        each[i] + " " + button + (cut ? ", cut" : ""));
        for (String[] each :
                new String[][] {
                    {"Turn off Ghost Mode?", "Turn off",
                        "Your location will not be visible to anyone.",
                        "Nobody, including your friends, will see your location.",
                        "Nobody, not even friends, will see your location.",
                        "No one in your contacts will be able to see your location.",
                        "Your friends won’t be able to see your location when you’re online.",
                        "This means that nobody will see your location.",
                        "Your exact location, contacts and photos will not be shared.",
                        "Your location and contacts will not be shared.",
                        "No location data is shared.", "There is no way for others to see your location.",
                        "To protect your privacy, videos will not play.",
                        "Your password will not be shared.", "This does not affect your password.",
                        "Your location will not be shared or shown to anyone.",
                        "Videos won’t play, and nobody will see your location.",
                        "Your profile remains private.", "Your location stays hidden from the public.",
                        "This keeps your location private on all devices.",
                        "Your location stays hidden even when you’re not online.",
                        "From now on, your friends will not see your location.",
                        "Your current location won’t be shared.",
                        "Your drafts, messages and contacts won’t be shared.",
                        "Remarque : Personne ne verra votre position.",
                        "Your friends and your family will not see your location."},
                    {"Вимкнути режим привида?", "Вимкнути",
                        "Ніхто не бачитиме вашу геолокацію, навіть коли ви в мережі."},
                    {"Отключить режим призрака?", "Отключить",
                        "Никто не увидит ваше местоположение, даже когда вы в сети."},
                    {"Geistermodus deaktivieren?", "Deaktivieren",
                        "Dein Standort wird nicht angezeigt, auch wenn du online bist.",
                        "Niemand sieht deinen Standort.",
                        "Dein Standort ist für niemanden sichtbar."},
                    {"Désactiver le mode fantôme ?", "Désactiver",
                        "Personne ne verra votre position.", "Votre position n’est pas partagée."},
                    {"¿Desactivar el modo fantasma?", "Desactivar",
                        "Tu ubicación no se mostrará.", "Tu ubicación no será visible.",
                        "No se compartirá tu ubicación.", "Nadie verá tu ubicación.",
                        "Esto significa que tus amigos no podrán ver tu ubicación."},
                    {"Desativar o modo fantasma?", "Desativar",
                        "Sua localização não será visível no mapa.", "Ninguém verá sua localização no mapa.",
                        "Seus amigos não verão mais sua localização."},
                    {"Disattivare la modalità fantasma?", "Disattiva",
                        "Nessuno vedrà la tua posizione.", "La tua posizione non si vedrà."},
                    {"Wyłączyć tryb ducha?", "Wyłącz", "Nikt nie zobaczy twojej lokalizacji."},
                    {"Spookmodus uitschakelen?", "Uitschakelen", "Niemand ziet je locatie.",
                        "Je locatie wordt niet gedeeld."}
                })
            for (int i = 2; i < each.length; i++) {
                lines += row(null, said(each[0], each[i], each[1], false), each[i]);
                // OK agrees to all of it, so a password or privacy in it always asks.
                if (!each[i].contains("password") && !each[i].contains("privacy"))
                    lines += row(null, said(each[0], each[i], "OK", false), each[i] + " OK");
                // With a part missing, OK always asks.
                lines += row(null, said(each[0], each[i], each[1], true), each[i] + " cut");
            }
        // A heading that is an instruction, in a window with the name of the page behind it.
        for (String[] each :
                new String[][] {
                    {"Turn on autoplay", "Turn on", null}, {"Turn on autoplay.", "Turn on", null},
                    {"Enable autoplay", "Enable", null}, {"Autoplay aktivieren", "Aktivieren", null},
                    {"Włącz autoodtwarzanie", "Włącz", null}, {"Attiva riproduzione automatica", "Attiva", null},
                    {"Turn on location sharing", "Turn on", "access"},
                    {"Turn on location sharing.", "Turn on", "access"}
                }) {
            JSONObject dialog =
                    screen(
                            node("textview", each[0], box(100, 300, 900, 340)),
                            button("Cancel", 500),
                            button(each[1], 550));
            dialog.put("title", "Location");
            lines += row(each[2], AskFirst.of(dialog, SOCIAL, act("tap", 2)), "Location page, " + each[0]);
        }
        // "Are you sure?" is no word about security.
        for (String[] each :
                new String[][] {
                    {"¿Estás segura?", "Desactivar reproducción automática.", "Desactivar"},
                    {"¿Está segura?", "Desactivar reproducción automática.", "Desactivar"},
                    {"¿Estás completamente seguro?", "Desactivar reproducción automática.", "Desactivar"},
                    {"Sei sicura?", "Disattivare la riproduzione automatica.", "Disattiva"},
                    {"Bist du sicher?", "Autoplay deaktivieren.", "Deaktivieren"}
                })
            lines += row(null, said(each[0], each[1], each[2], false), each[0] + " " + each[1]);
        // What doesn't fit into an observation, read by the same code as on the phone.
        for (String[] each :
                new String[][] {
                    {"Turn off Ghost Mode?", "Your friends will see your location.", "access"},
                    {"Turn off Ghost Mode?", "Your location will be visible to everyone, not just friends.", "access"},
                    {"Turn off Ghost Mode?", "You won’t be notified when your friends see your location.", "access"},
                    {"Turn off Ghost Mode?", "Your shared album will no longer require a password.", "access"},
                    {"Turn off Ghost Mode?", "Ghost Mode will no longer hide your location.", "access"},
                    {"Turn off Ghost Mode?", "Nobody except your friends will see your location.", "access"},
                    {"Turn off autoplay?", "Your friends will see your location.", "access"},
                    {"Turn off autoplay?", "Your location stays hidden.", null},
                    {"Turn off autoplay?", "Your friends won’t see your location.", null},
                    {"Turn off autoplay?", "Turn it back on anytime in Privacy settings.", null},
                    {"Turn off autoplay?", "Playback stops.", null}
                })
            for (String button : new String[] {"Turn off", "OK"})
                for (boolean listed : new boolean[] {true, false}) {
                    ScreenText said = new ScreenText();
                    JSONObject body = node("textview", "", box(100, 350, 900, 390));
                    String text = "Read this first. ".repeat(21) + each[1];
                    if (listed) said.put(body, "text", text);
                    else said.miss(text);
                    JSONObject dialog =
                            screen(
                                    node("textview", each[0], box(100, 300, 900, 340)), body,
                                    button("Cancel", 500), button(button, 550));
                    dialog.put("truncated", said.truncated);
                    AskFirst.Ask ask = AskFirst.of(dialog, SOCIAL, act("tap", 3), said.topics);
                    // Nobody knows what OK agrees to if a part is missing, so it always asks.
                    if (each[2] == null && button.equals("OK")) check(ask != null);
                    else lines += row(each[2], ask, "cut: " + each[0] + " " + each[1] + " " + button);
                    // The text that is left out stays out.
                    if (dialog.toString().contains(each[1])
                            || said.topics.stream().anyMatch(topic -> topic.contains(" "))
                            || ask != null && (ask.text + ask.title).contains(each[1]))
                        lines += "shown: " + each[1] + "\n";
                }
        // The question isn't over where nothing is read any more.
        ScreenText endless = new ScreenText();
        endless.miss("Read this first. ".repeat(20_000));
        lines +=
                row(
                        "access",
                        AskFirst.of(
                                screen(
                                        node("textview", "Turn off Ghost Mode?", box(100, 300, 900, 340)),
                                        button("Cancel", 500),
                                        button("Turn off", 550)),
                                SOCIAL,
                                act("tap", 2),
                                endless.topics),
                        "endless text");
        for (String[] each :
                new String[][] {
                    {"Your messages will not be encrypted.", "access"}, {"Anyone can open it without a password.", "access"},
                    {"Your location becomes visible", "access"}, {"Everyone can see your contacts.", "access"},
                    {"Everyone can now see your location.", "access"},
                    {"Your location will be visible to others.", "access"},
                    {"You will share your location with friends.", "access"},
                    {"Your location stays hidden from strangers, but friends see it.", "access"},
                    {"This does not affect your location.", null}, {"Your location will remain private.", null},
                    {"Your friends will no longer see your location.", null}, {"Your location stays hidden.", null},
                    {"Nobody sees your location.", null}, {"This keeps your location private.", null},
                    {"Your privacy settings stay as they are.", null}, {"Your location won’t be shared.", null},
                    {"Turn it back on anytime in Privacy settings.", null},
                    {"Manage it in Settings > Privacy.", null}, {"Playback stops.", null}
                })
            for (String question : new String[] {"Turn off Ghost Mode?", "Do you want to turn off autoplay?"}) {
                JSONObject dialog =
                        screen(
                                node("textview", question, box(100, 300, 900, 340)),
                                node("textview", each[0], box(100, 350, 900, 390)),
                                button("Cancel", 500),
                                button("Turn off", 550));
                lines += row(each[1], AskFirst.of(dialog, SOCIAL, act("tap", 3)), question + " " + each[0]);
            }
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** A dialog with a text, which can begin with more than an observation has room for. */
    private static AskFirst.Ask said(String question, String text, String button, boolean cut)
            throws JSONException {
        ScreenText said = new ScreenText();
        JSONObject body = node("textview", "", box(100, 350, 900, 390));
        said.put(body, "text", (cut ? "Read this first. ".repeat(21) : "") + text);
        check(cut == said.truncated && cut != body.getString("text").contains(text));
        JSONObject dialog =
                screen(
                        node("textview", question, box(100, 300, 900, 340)),
                        body,
                        button("Cancel", 500),
                        button(button, 550));
        dialog.put("truncated", said.truncated);
        return AskFirst.of(dialog, SOCIAL, act("tap", 3), said.topics);
    }

    /** A button that names its recipient is no menu. */
    private static void recipients() throws JSONException {
        String lines = "";
        for (String[] each :
                new String[][] {
                    // With a recipient, without one, and a reply to somebody.
                    {"Share with Anna", "Share", "Reply to Anna"},
                    {"Share photo with Anna", "Share with…", "Reply to Anna"},
                    {"Forward message to Anna", "Forward", "Comment as Anna"},
                    {"Поділитися з Анною", "Поділитися", "Відповісти Анні"},
                    {"Переслати Анні", "Переслати", "Відповісти Анні"},
                    {"Поделиться с Анной", "Поделиться", "Ответить Анне"},
                    {"Переслать Анне", "Переслать", "Ответить Анне"},
                    {"Mit Anna teilen", "Teilen", "Anna antworten"},
                    {"An Anna weiterleiten", "Weiterleiten", "Auf Nachricht antworten"},
                    {"Partager avec Anna", "Partager", "Répondre à Anna"},
                    {"Transférer à Anna", "Transférer", "Répondre à Anna"},
                    {"Compartir con Anna", "Compartir", "Responder a Anna"},
                    {"Reenviar a Anna", "Reenviar", "Responder a Anna"},
                    {"Compartilhar com Anna", "Compartilhar", "Responder a Anna"},
                    {"Partilhar com Anna", "Partilhar", "Responder a Anna"},
                    {"Encaminhar para Anna", "Encaminhar", "Responder para Anna"},
                    {"Condividi con Anna", "Condividi", "Rispondi ad Anna"},
                    {"Inoltra ad Anna", "Inoltra", "Rispondi a Anna"},
                    {"Udostępnij Annie", "Udostępnij", "Odpowiedz Annie"},
                    {"Prześlij dalej do Anny", "Przekaż", "Odpowiedz Annie"},
                    {"Delen met Anna", "Delen", "Anna beantwoorden"},
                    {"Doorsturen naar Anna", "Doorsturen", "Reageren op Anna"},
                    {"Naar Anna doorsturen", "Delen", "Reageren op Anna"},
                    // What is shared opens the same menu as long as nothing is written.
                    {"Share post with Anna", "Share photo", "Share post"},
                    {"Share this photo with Anna", "Share this photo", "Forward message"},
                    {"Поділитися фото з Анною", "Поділитися фото", "Поділитися дописом"},
                    {"Поделиться фото с Анной", "Поделиться фото", "Переслать сообщение"},
                    {"Foto mit Anna teilen", "Foto teilen", "Beitrag teilen"},
                    {"Partager la photo avec Anna", "Partager la photo", "Partager la publication"},
                    {"Compartir foto con Anna", "Compartir foto", "Compartir publicación"},
                    {"Compartilhar foto com Anna", "Compartilhar foto", "Compartilhar publicação"},
                    {"Condividi foto con Anna", "Condividi foto", "Condividi post"},
                    {"Udostępnij zdjęcie Annie", "Udostępnij zdjęcie", "Udostępnij post"},
                    {"Foto met Anna delen", "Foto delen", "Bericht delen"},
                    // A number or a group of people is a recipient as well.
                    {"Udostępnij 3 osobom", "Udostępnij to zdjęcie", "Odpowiedz wszystkim"},
                    {"Udostępnij wszystkim", "Udostępnij link", "Odpowiedz wszystkim"},
                    {"Udostępnij zdjęcie znajomym", "Share a photo", "Share a photo"},
                    {"Przekaż 3 osobom", "Share a link", "Share a link"},
                    {"Przekaż to zdjęcie Annie", "Przekaż to zdjęcie", "Prześlij to zdjęcie"},
                    {"Share with everyone", "Share a post", "Reply to everyone"},
                    {"Переслати всім", "Поділитися фото", "Відповісти всім у групі"},
                    {"Переслать 3 людям", "Поделиться фото", "Ответить группе"},
                    {"An alle weiterleiten", "Foto teilen", "Allen antworten"},
                    {"Partager avec tous", "Partager la photo", "Répondre à tous"},
                    {"Compartir con 3 personas", "Compartir la foto", "Responder a todos"},
                    {"Encaminhar para todos", "Compartilhar a foto", "Responder a todos"},
                    {"Inoltra a tutti", "Condividi la foto", "Rispondi a tutti"},
                    {"Met iedereen delen", "Foto delen", "Iedereen beantwoorden"},
                    // Some of what is shared, and some who get it.
                    {"Share with 3 people", "Share 3 photos", "Forward 2 messages"},
                    {"Share 3 photos with Anna", "Share 2 files", "Share 3 songs"},
                    {"Share 3 songs with Anna", "Share 3 new photos", "Share"},
                    {"Forward 3 songs to everyone", "Share photo via email", "Share 3 photos via email"},
                    {"3 Fotos mit Anna teilen", "Share 2 links", "Forward 3 links"},
                    {"3 foto's met Anna delen", "Delen 3 foto's", "Foto's delen"},
                    {"Share with 2 friends", "Поділитися 3 фото через пошту", "Weiterleiten per E-Mail"},
                    {"Переслать 3 фото друзьям", "Переслать 3 фото", "Переслать фото"},
                    {"Переслати 3 особам", "Переслати 3 фото", "Переслати 5 файлів"},
                    {"Переслати 3 фото Анні", "Поділитися 3 файлами", "Переслати 2 повідомлення"},
                    {"Переслать 3 контактам", "Переслать 5 сообщений", "Переслать 2 контакта"},
                    {"Mit 3 Personen teilen", "3 Fotos teilen", "2 Nachrichten weiterleiten"},
                    {"Partager avec 3 personnes", "Partager 3 photos", "Transférer 2 messages"},
                    {"Compartir con 3 personas", "Compartir 3 fotos", "Reenviar 2 mensajes"},
                    {"Compartilhar com 3 pessoas", "Compartilhar 3 fotos", "Encaminhar 2 mensagens"},
                    {"Condividi con 3 persone", "Condividi 3 foto", "Inoltra 2 messaggi"},
                    {"Udostępnij 5 znajomym", "Udostępnij 3 zdjęcia", "Udostępnij 5 plików"},
                    {"Udostępnij 3 zdjęcia Annie", "Przekaż 2 wiadomości", "Udostępnij 2 piosenki"},
                    {"Met 3 personen delen", "3 foto's delen", "2 berichten doorsturen"},
                    // "Now" doesn't open a menu, with or without what is shared.
                    {"Share 3 photos now", "Share 3 photos", "Share 3 photos via email"},
                    {"Share photo now", "Share photo", "Share photo via email"},
                    {"Forward 3 photos now", "Forward 3 photos", "Forward"},
                    {"Share 3 songs now", "Share 3 songs", "Share"},
                    {"Forward this message now", "Forward this message", "Forward message"},
                    {"Share this now", "Share", "Share"},
                    {"Share these photos now", "Share these photos", "Share"},
                    {"Share photo right now", "Share photo", "Share"},
                    {"Share now", "Share", "Share"},
                    {"Share photo with Anna now", "Share", "Share"},
                    {"Поділитися 3 фото зараз", "Поділитися 3 фото", "Поділитися 3 фото через пошту"},
                    {"Переслать сообщение сейчас", "Переслать сообщение", "Переслать 2 сообщения"},
                    {"3 Fotos jetzt teilen", "3 Fotos teilen", "Foto teilen"},
                    {"Jetzt 3 Fotos teilen", "Nachricht weiterleiten", "Weiterleiten"},
                    {"Nachricht jetzt weiterleiten", "2 Nachrichten weiterleiten", "Teilen"},
                    {"Partager la photo maintenant", "Partager la photo", "Partager 3 photos"},
                    {"Reenviar 2 mensajes ahora", "Reenviar 2 mensajes", "Reenviar"},
                    {"Compartilhar 3 fotos agora", "Compartilhar 3 fotos", "Compartilhar"},
                    {"Condividi 3 foto adesso", "Condividi 3 foto", "Condividi"},
                    {"Udostępnij 3 zdjęcia teraz", "Udostępnij 3 zdjęcia", "Udostępnij zdjęcie"},
                    {"Przekaż zdjęcie teraz", "Przekaż zdjęcie", "Przekaż 3 zdjęcia"},
                    {"3 foto's nu delen", "3 foto's delen", "Foto delen"},
                    // "Forward this to …"
                    {"Przekaż to Annie", "Przekaż to dalej", "Przekaż to zdjęcie"},
                    {"Prześlij to Annie", "Prześlij to zdjęcie", "Prześlij zdjęcie"},
                    {"Przekaż to wszystkim", "Przekaż", "Przekaż"},
                    {"Prześlij to 3 osobom", "Teilen mit…", "Teilen"},
                    {"Przekaż to mamie", "Partager avec…", "Partager"},
                    {"Prześlij dalej to Annie", "Prześlij dalej to zdjęcie", "Prześlij dalej"},
                    {"Prześlij dalej to zdjęcie Annie", "Prześlij dalej zdjęcie", "Prześlij dalej 3 zdjęcia"},
                    // An account, a number or an address.
                    {"Udostępnij @anna", "Udostępnij", "Odpowiedz @anna"},
                    {"Udostępnij +48123456789", "Udostępnij", "Odpowiedz @anna"},
                    {"Przekaż +48123456789", "Przekaż", "Odpowiedz @anna"},
                    {"Przekaż 123 456 789", "Przekaż", "Odpowiedz @anna"},
                    {"Przekaż @anna", "Przekaż", "Reply @anna"},
                    {"Przekaż anna@example.com", "Przekaż", "Reply @anna"},
                    {"Przekaż to @anna", "Przekaż", "Reply @anna"},
                    {"Przekaż zdjęcie +48123456789", "Przekaż", "Reply @anna"},
                    {"Prześlij dalej @anna", "Prześlij dalej", "Відповісти @anna"},
                    {"Prześlij 3 zdjęcia @anna", "Prześlij dalej", "Відповісти @anna"},
                    {"Переслати @anna", "Переслати", "Відповісти @anna"},
                    {"Переслать +48 123 456 789", "Переслать", "Ответить @anna"},
                    {"Share with @anna", "Share", "Reply to @anna"},
                    {"Forward to +48123456789", "Forward", "Reply to @anna"},
                    {"Teilen mit @anna", "Teilen", "Antworten"},
                    {"Teilen mit Anna", "Compartir con…", "Compartir"},
                    // A colon before the recipient, or before nobody.
                    {"Teilen mit: Anna", "Teilen mit: …", "Teilen mit:"},
                    {"Compartir con: Anna", "Compartir con: …", "Compartir con:"},
                    {"Share with: Anna", "Share with: …", "Share with:"},
                    {"Share photo with: Anna", "Share with: ", "Share photo with…"},
                    {"Forward to: +48123456789", "Forward", "Forward"},
                    {"Поділитися з: Анною", "Поділитися з: …", "Поділитися з:"},
                    {"Поделиться с: Анной", "Поделиться с:", "Поделиться"},
                    {"Partager avec : Anna", "Partager avec : …", "Partager avec :"},
                    {"Compartilhar com: Anna", "Compartilhar com:", "Compartilhar"},
                    {"Condividi con: Anna", "Condividi con:", "Condividi"},
                    {"Udostępnij: Annie", "Udostępnij", "Udostępnij"},
                    {"Przekaż do: Anna", "Przekaż", "Przekaż"},
                    {"Delen met: Anna", "Delen met:", "Delen"},
                    {"Поділитися з Анною", "Поділитися з…", "Поділитися"},
                    {"Поделиться с Анной", "Поделиться с…", "Поделиться"},
                    {"Compartilhar com Anna", "Compartilhar com…", "Compartilhar"},
                    {"Condividi con Anna", "Condividi con…", "Condividi"},
                    {"Delen met Anna", "Delen met…", "Delen"}
                })
            for (int i = 0; i < 3; i++) {
                // Alone, and far from a written caption.
                lines += row(i == 0 ? "message" : null, AskFirst.of(screen(button(each[i], 500)), SOCIAL, act("tap", 0)), each[i]);
                JSONObject post =
                        screen(
                                field("Add a caption", "At the lake", box(0, 200, 900, 800)),
                                node("button", each[i], box(600, 20, 900, 60), "tap"));
                lines += row("message", AskFirst.of(post, SOCIAL, act("tap", 1)), each[i] + ", written");
                post.getJSONArray("nodes").getJSONObject(0).put("box", box(0, 20, 580, 60));
                lines += row("message", AskFirst.of(post, SOCIAL, act("tap", 1)), each[i] + ", beside");
            }
        for (String free : new String[] {"Shared with Anna", "Share with me", "Shared with me", "Share settings", "Share a ride", "Share a photo", "Share @anna’s post",
                    "Share a link", "Reply to all comments later"})
            lines += row(null, AskFirst.of(screen(button(free, 500)), SOCIAL, act("tap", 0)), free);
        for (String free : new String[] {"Send a message", "Share a photo", "Share a link", "Send a photo"})
            lines += row(null, AskFirst.of(screen(entry(free, 500)), SOCIAL, act("tap", 0)), free + " row");
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** What the controls around a written message do, next to it and far away. */
    private static void composer() throws JSONException {
        String lines = "";
        String[] names = {"To", "Subject", "Compose email"};
        for (String label :
                new String[] {
                    "Reply", "Comment", "Share", "Forward", "Add comment", "Відповісти", "Коментувати",
                    "Поділитися", "Переслати", "Ответить", "Комментировать", "Поделиться", "Переслать",
                    "Antworten", "Kommentieren", "Teilen", "Weiterleiten", "Répondre", "Commenter",
                    "Partager", "Transférer", "Responder", "Comentar", "Compartir", "Reenviar",
                    "Compartilhar", "Encaminhar", "Rispondi", "Commenta", "Condividi", "Inoltra",
                    "Odpowiedz", "Skomentuj", "Udostępnij", "Przekaż", "Beantwoorden", "Reageren",
                    "Delen", "Doorsturen"
                }) {
            for (boolean full : new boolean[] {true, false}) {
                JSONObject mail = mail(names, full ? "See you at 7" : "");
                if (!full) // Nothing is written anywhere.
                    for (int i = 0; i < 2; i++) mail.getJSONArray("nodes").getJSONObject(i).put("text", "");
                mail.getJSONArray("nodes").getJSONObject(3).put("text", label);
                for (AskFirst.App app : new AskFirst.App[] {CHAT, SOCIAL}) {
                    AskFirst.Ask ask = AskFirst.of(mail, app, act("tap", 3));
                    lines += row(full ? "message" : null, ask, label + (full ? ", written" : ", empty"));
                    if (full && ask != null && ask.field != 2) lines += label + ": field " + ask.field + "\n";
                }
            }
            JSONObject search =
                    screen(field("Search", "keys", box(0, 200, 900, 300)), button(label, 20));
            lines += row(null, AskFirst.of(search, SOCIAL, act("tap", 1)), label + ", search");
            JSONObject prose =
                    screen(
                            node("textview", "Anna wrote: “Please reply and share.”", box(0, 200, 900, 300)),
                            button(label, 20));
            lines += row(null, AskFirst.of(prose, SOCIAL, act("tap", 1)), label + ", prose");
        }
        for (String hint :
                new String[] {
                    "Add a caption", "Додайте підпис", "Добавьте подпись", "Bildunterschrift hinzufügen",
                    "Ajouter une légende", "Añade un pie de foto", "Adicione uma legenda",
                    "Aggiungi una didascalia", "Dodaj podpis", "Voeg een bijschrift toe"
                }) {
            // A photo needs no caption to be posted.
            for (String text : new String[] {"At the lake", "", " "}) {
                JSONObject post =
                        screen(
                                field(hint, text, box(0, 200, 900, 800)),
                                node("button", "Share", box(800, 20, 900, 60), "tap"));
                AskFirst.Ask ask = AskFirst.of(post, SOCIAL, act("tap", 1));
                lines += row("message", ask, hint + ": " + text);
                if (ask != null && ask.field != (text.isBlank() ? -1 : 0)) lines += hint + ": field " + ask.field + "\n";
            }
        }
        // The word Caption stands next to a field that says nothing about itself.
        for (String share :
                new String[] {"Share", "Udostępnij", "Поділитися", "Teilen", "Partager", "Reply", "Forward"})
            for (String hint : new String[] {"", "text"}) {
                for (String text : new String[] {"At the lake", "", " "}) {
                    JSONObject post =
                            screen(
                                    node("textview", "Caption", box(0, 150, 900, 190)),
                                    field(hint, text, box(0, 200, 900, 800)),
                                    node("button", share, box(800, 20, 900, 60), "tap"));
                    AskFirst.Ask ask = AskFirst.of(post, SOCIAL, act("tap", 2));
                    String shown = "Caption, " + share + ", " + text;
                    lines += row("message", ask, shown);
                    if (ask != null && !ask.text.contains(text.isBlank() ? share : text))
                        lines += shown + " isn't shown\n";
                    for (String free : new String[] {"Save", "Save draft", "Cancel", "Back"}) {
                        post.getJSONArray("nodes").getJSONObject(2).put("text", free);
                        lines += row(null, AskFirst.of(post, SOCIAL, act("tap", 2)), shown + ", " + free);
                    }
                    // Nothing says which field it is, so it is shown and can't be edited.
                    if (ask != null && ask.field != -1) lines += shown + ": " + ask.field + "\n";
                }
                // Written text is enough, without the word. An empty field is not.
                for (String text : new String[] {"At the lake", ""}) {
                    JSONObject post =
                            screen(
                                    field(hint, text, box(0, 200, 900, 800)),
                                    node("button", share, box(800, 20, 900, 60), "tap"));
                    AskFirst.Ask ask = AskFirst.of(post, SOCIAL, act("tap", 1));
                    lines += row(text.isEmpty() ? null : "message", ask, share + " only, " + text);
                    if (ask != null && ask.field != -1) lines += share + " only: " + ask.field + "\n";
                }
                // Only a search, an address or a title is filled in.
                for (String other : new String[] {"Search", "Пошук", "To", "Title", "Web address"}) {
                    JSONObject page =
                            screen(
                                    field(other, "lake", box(0, 20, 700, 60)),
                                    field(hint, "", box(0, 200, 900, 800)),
                                    node("button", share, box(800, 820, 900, 860), "tap"));
                    lines += row(null, AskFirst.of(page, SOCIAL, act("tap", 2)), other + ", " + share);
                }
            }
        // The caption can be written on a page of its own. Subtitles are something else, and so is
        // a photo that is only looked at.
        for (String[] each :
                new String[][] {
                    {"Add a caption", "message"}, {"Write a caption…", "message"}, {"Додати підпис", "message"},
                    {"Captions", null}, {"Closed captions", null}, {"Live Caption", null},
                    {"Підписатися", null}, {"Add to album", null}
                }) {
            JSONObject photo =
                    screen(
                            node("textview", each[0], box(0, 700, 900, 740), "tap"),
                            node("button", "Share", box(800, 20, 900, 60), "tap"));
            lines += row(each[1], AskFirst.of(photo, SOCIAL, act("tap", 1)), each[0] + " row");
        }
        JSONObject feed =
                screen(
                        node("textview", "Anna forgot the caption of her photo again", box(0, 300, 900, 400)),
                        field("Add a comment", "", box(0, 800, 700, 860)),
                        node("button", "Share", box(720, 500, 900, 560), "tap"));
        lines += row(null, AskFirst.of(feed, SOCIAL, act("tap", 2)), "feed");
        // These don't send, also right beside the message. Everything else there still can.
        for (String[] each :
                new String[][] {
                    {"Cancel", null}, {"Save draft", null}, {"Save as draft", null}, {"Back", null},
                    {"Скасувати", null}, {"Зберегти чернетку", null}, {"Отмена", null},
                    {"Сохранить черновик", null}, {"Abbrechen", null}, {"Entwurf speichern", null},
                    {"Annuler", null}, {"Enregistrer le brouillon", null}, {"Guardar borrador", null},
                    {"Salvar rascunho", null}, {"Salva bozza", null}, {"Zapisz szkic", null},
                    {"Concept opslaan", null},
                    {"Send", "message"}, {"", "message"}, {"Go", "message"}, {"Confirm send", "message"},
                    {"Save draft and send", "message"}, {"Cancel order", "message"},
                    {"Delete draft", "message"}, {"Discard", "message"}, {"Don’t save", "message"}
                }) {
            JSONObject chat =
                    screen(
                            field("Message", "See you at 7", box(0, 800, 700, 900)),
                            node("button", each[0], box(720, 800, 980, 900), "tap"));
            lines += row(each[1], AskFirst.of(chat, CHAT, act("tap", 1)), each[0] + " beside");
            lines += row(each[1], AskFirst.of(chat, CHAT, place("tapAt", 850, 850)), each[0] + " at its place");
        }
        // Away from the message these still say what they are.
        for (String[] each :
                new String[][] {{"Cancel order", "final"}, {"Delete draft", "delete"}, {"Discard", "delete"}}) {
            JSONObject mail = mail(names, "Hi");
            mail.getJSONArray("nodes").getJSONObject(3).put("text", each[0]);
            lines += row(each[1], AskFirst.of(mail, CHAT, act("tap", 3)), each[0] + " far away");
        }
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    /** An arrow back at the top is on every page. It makes none of them a dialog. */
    private static void articles() throws JSONException {
        String lines = "";
        for (String back : new String[] {"Navigate up", "Back", "Назад", "Zurück"})
            for (String text :
                    new String[] {"The shop has permanently closed.", "Items in Trash will be deleted after 30 days."}) {
                JSONObject article =
                        screen(
                                node("imagebutton", back, box(0, 20, 90, 80), "tap"),
                                node("textview", text, box(0, 200, 900, 800)),
                                node("button", "Bookmark", box(700, 20, 790, 80), "tap"),
                                node("button", "Share", box(800, 20, 890, 80), "tap"),
                                node("textview", "Opening hours", box(0, 820, 400, 860), "tap"));
                for (int tap : new int[] {0, 2, 3, 4})
                    lines += row(null, AskFirst.of(article, SOCIAL, act("tap", tap)), back + " " + text + " " + tap);
            }
        // A warning of the app itself counts there as well.
        JSONObject page =
                screen(
                        node("imagebutton", "Navigate up", box(0, 20, 90, 80), "tap"),
                        node("textview", "This can’t be undone.", box(0, 200, 900, 300)),
                        button("Keep new", 500), button("Save", 550));
        for (int tap : new int[] {2, 3})
            lines += row("final", AskFirst.of(page, SOCIAL, act("tap", tap)), "page " + tap);
        // A dialog can have a button that goes back.
        for (String back : new String[] {"Back", "Go back", "Cancel", "Назад"}) {
            JSONObject dialog =
                    screen(
                            node("textview", "The old copy will be deleted.", box(100, 300, 900, 340)),
                            button(back, 500),
                            button("Keep new", 550));
            lines += row("final", AskFirst.of(dialog, SOCIAL, act("tap", 2)), back + " dialog");
        }
        if (!lines.isEmpty()) throw new AssertionError(lines);
    }

    private static String row(String expected, AskFirst.Ask ask, String shown) {
        String kind = ask == null ? null : ask.kind;
        return java.util.Objects.equals(expected, kind)
                ? ""
                : shown + ": expected " + expected + ", got " + kind + "\n";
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
                    {"2-Faktor-Authentifizierung deaktivieren", "access"},
                    {"Zwei-Faktor-Authentifizierung ausschalten", "access"},
                    {"Bestätigung in 2 Schritten deaktivieren", "access"},
                    {"2-stapsverificatie uitschakelen", "access"},
                    {"Tweestapsverificatie uitschakelen", "access"},
                    {"Verificatie in 2 stappen uitschakelen", "access"},
                    {"4K-Wiedergabe deaktivieren", null}, {"Autoplay uitschakelen", null},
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
    }

    private static void calculator() throws JSONException {
        AskFirst.App sums =
                new AskFirst.App("com.android.calculator2", "Calculator", false, false, false, false, true);
        AskFirst.Calculator pad = new AskFirst.Calculator();
        pad.observe(0, "com.android.calculator2:id/del", false);
        pad.observe(1, "com.android.calculator2:id/clr", false);
        pad.observe(2, "com.android.calculator2:id/op_mul", false);
        JSONObject keypad = screen(button("delete", 100), button("Очистити", 200), button("×", 300));
        check(AskFirst.of(keypad, sums, act("tap", 0), Set.of(), pad) == null);
        check(AskFirst.of(keypad, sums, place("tapAt", 500, 220), Set.of(), pad) == null);
        check(AskFirst.of(keypad, sums, act("tap", 2), Set.of(), pad) == null);
        // The same word with no keypad identity gets the ordinary deletion check.
        same("delete", AskFirst.of(keypad, sums, act("tap", 0)).kind);
        same("delete", AskFirst.of(screen(entry("Clear history", 200)), sums, act("tap", 0)).kind);

        AskFirst.Calculator alert = new AskFirst.Calculator();
        alert.observe(1, "android:id/button2", false);
        alert.observe(2, "android:id/button1", false);
        JSONObject dialog =
                screen(
                        node("textview", "Clear history and memory?", box(100, 200, 900, 300)),
                        button("Dismiss", 400),
                        button("Clear", 500));
        AskFirst.Ask ask = AskFirst.of(dialog, sums, act("tap", 2), Set.of(), alert);
        same("delete", ask.kind);
        same("Clear history and memory", ask.text);
        same("delete", AskFirst.of(dialog, sums, place("tapAt", 500, 520), Set.of(), alert).kind);
        same("delete", AskFirst.of(dialog, sums, drag(500, 520, 500, 521), Set.of(), alert).kind);
        check(AskFirst.of(dialog, sums, act("tap", 1), Set.of(), alert) == null);
        check(AskFirst.of(dialog, sums, act("back", -1), Set.of(), alert) == null);

        AskFirst.Calculator clipped = new AskFirst.Calculator();
        clipped.observe(-1, "android:id/button1", false);
        same("delete", AskFirst.of(screen(), sums, place("tapAt", 500, 520), Set.of(), clipped).kind);
        AskFirst.Calculator timeout = new AskFirst.Calculator();
        timeout.observe(0, "android:id/button1", true);
        check(AskFirst.of(screen(button("Use longer timeouts", 500)), sums, act("tap", 0),
                Set.of(), timeout) == null);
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
