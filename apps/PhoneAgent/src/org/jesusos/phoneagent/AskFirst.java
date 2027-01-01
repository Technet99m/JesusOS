package org.jesusos.phoneagent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Decides whether an action of Phone Use has to wait for the user. Ordinary and reversible steps go
 * ahead. What sends, publishes, pays, deletes, or changes apps, accounts, access or privacy always
 * waits, and nothing turns that off. It only sees what is on the screen, so an unclear control
 * counts as one that has to wait. No Android code.
 */
final class AskFirst {
    static final String MESSAGE = "message", CALENDAR = "calendar", SETTINGS = "settings";
    static final String CALL = "call", BUY = "buy", DELETE = "delete", APP = "app";
    static final String ACCESS = "access", ACCOUNT = "account", PAIR = "pair";

    /** Nobody can tell what this control does. */
    static final String UNCLEAR = "unclear";

    /** What kind of app is in front, as Android knows it and not by its name. */
    static final class App {
        final String name, label;
        final boolean messages, calendar, settings, store;

        /** Whether the phone's language is one of those whose words are known here. */
        final boolean read;

        App(
                String name,
                String label,
                boolean messages,
                boolean calendar,
                boolean settings,
                boolean store,
                boolean read) {
            this.name = name;
            this.label = label;
            this.messages = messages;
            this.calendar = calendar;
            this.settings = settings;
            this.store = store;
            this.read = read;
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
    private static final int MAX_TITLE = 60, MAX_REST = 600;
    private static final String CALCULATOR = "com.android.calculator2";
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
    /** Answers to an invitation, which the organizer gets. */
    private static final Pattern REPLY =
            Pattern.compile(
                    "yes|no|maybe|accept|decline|tentative|так|ні|можливо|прийняти|відхилити|да|нет"
                            + "|принять|отклонить|ja|nein|oui|non|sí|si|sim|não|sì|tak|nie|nee",
                    FLAGS);
    private static final Pattern GUESTS =
            Pattern.compile(
                    "\\b(guests?|attendees?|invitees?|participants?|gäste|invités|invitados"
                            + "|convidados|invitati|goście|gasten)\\b|гост|учасник|участник",
                    FLAGS);

    // The first words of a control that does something which can't be taken back, or which changes
    // who or what has access. In the languages listed in reads().
    private static final Map<String, Pattern> STARTS = new LinkedHashMap<>();
    // The same in the text of a dialog, whose button only says OK.
    private static final Map<String, Pattern> ABOUT = new LinkedHashMap<>();

    private static void words(String kind, String starts, String about) {
        STARTS.put(kind, Pattern.compile("(" + starts + ")(?![\\p{L}\\p{N}]).*", FLAGS));
        ABOUT.put(kind, Pattern.compile("(?<![\\p{L}\\p{N}])(" + about + ")", FLAGS));
    }

    static {
        words(
                BUY,
                "buy|purchase|pay|check ?out|place (your )?order|order now|subscribe|donate|bid"
                        + "|start (your )?(free )?trial|book now|top up|transfer|withdraw|send money"
                        + "|купити|придбати|оплатити|сплатити|замовити|оформити|передплатити"
                        + "|підписатися|переказати|купить|приобрести|оплатить|заплатить|заказать"
                        + "|оформить|подписаться|перевести|kaufen|jetzt kaufen|bezahlen|zahlen"
                        + "|bestellen|abonnieren|überweisen|acheter|payer|commander|s.abonner|virer"
                        + "|comprar|pagar|pedir|suscribirse|transferir|assinar|compra|acquista|paga"
                        + "|ordina|abbonati|trasferisci|kup|zapłać|zamów|subskrybuj|przelej|kopen"
                        + "|betalen|nu bestellen|abonneren|overmaken",
                "buy|purchas|pay(ment|ing)?\\b|charged|subscri|total|купі|купу|оплат|сплат|замовл"
                        + "|покуп|заказ|kauf|zahl|bestell|achat|paie|commande|compra|pago|pagam"
                        + "|acquist|ordine|zakup|płatno|zamówien|aankoop|betal|[$€£₴₽]\\s?\\d"
                        + "|\\d\\s?([$€£₴₽]|usd|eur|uah|zł)");
        words(
                DELETE,
                "delete|erase|remove|unsend|wipe|empty|discard|reset|format|factory reset"
                        + "|permanently delete|move to (trash|bin)|clear (all|data|history|storage"
                        + "|cache|chat|browsing|conversation|log).*|видалити|очистити|стерти|скинути"
                        + "|вилучити|прибрати|удалить|очистить|стереть|сбросить|убрать|löschen"
                        + "|entfernen|leeren|zurücksetzen|verwerfen|supprimer|effacer|vider"
                        + "|réinitialiser|retirer|eliminar|borrar|quitar|vaciar|restablecer"
                        + "|descartar|excluir|apagar|remover|limpar|redefinir|elimina|cancella"
                        + "|rimuovi|svuota|ripristina|usuń|wyczyść|opróżnij|zresetuj|odrzuć"
                        + "|verwijderen|wissen|legen|resetten",
                "delet|eras|remov|permanent|undone|factory|reset|discard|видал|очист|стер|скин"
                        + "|незворотн|удал|сброс|необратим|lösch|entfern|endgültig|zurücksetz"
                        + "|supprim|effac|définitiv|réinitialis|elimin|borr|permanen|exclu|apag"
                        + "|cancell|rimuov|definitiv|usun|usuń|trwale|verwijder|wis(t|sen)");
        words(
                APP,
                "install|reinstall|uninstall|force stop|встановити|видалити застосунок"
                        + "|установить|installieren|deinstallieren|installer|désinstaller"
                        + "|instalar|desinstalar|installa|disinstalla|zainstaluj|odinstaluj"
                        + "|installeren|de-installeren",
                "(un|re)?install|встанов|установ|deinstall|désinstall|(des)?instal|disinstall"
                        + "|odinstal|zainstal");
        words(
                ACCESS,
                "allow|grant|permit|authori[sz]e|give access|trust|дозволити|надати|довіряти"
                        + "|разрешить|предоставить|доверять|zulassen|erlauben|gewähren|vertrauen"
                        + "|autoriser|permettre|faire confiance|permitir|autorizar|conceder"
                        + "|confiar|consenti|autorizza|zezwól|zezwalaj|przyznaj|zaufaj|toestaan"
                        + "|toestemming geven|vertrouwen",
                "permission|access to|authori[sz]|privacy|дозв(іл|ол)|доступ|приватн|разреш"
                        + "|конфиденц|berechtig|zugriff|datenschutz|autoris|accès|confidential"
                        + "|permis|autoriz|acceso|acesso|privacid|accesso|uprawn|dostęp|prywatn"
                        + "|machtiging|toegang");
        words(
                ACCOUNT,
                "sign (in|out|up)|log (in|out|on|off)|log(in|out)|register|create (an )?account"
                        + "|(add|switch|link|unlink|close|deactivate|connect) (an? |your )?account"
                        + "|change (your )?password|увійти|вийти|зареєструватися|додати обліковий"
                        + "|створити обліковий|войти|выйти|зарегистрироваться|добавить аккаунт"
                        + "|создать аккаунт|anmelden|abmelden|registrieren|konto hinzufügen"
                        + "|(se )?connecter|(se )?déconnecter|s.inscrire|ajouter un compte"
                        + "|iniciar sesión|cerrar sesión|registrarse|(agregar|añadir) cuenta"
                        + "|entrar|sair|fazer login|cadastrar|adicionar conta|accedi|esci|registrati"
                        + "|aggiungi account|zaloguj|wyloguj|zarejestruj|dodaj konto|inloggen"
                        + "|uitloggen|aanmelden|afmelden|registreren|account toevoegen",
                "sign(ed)? (in|out)|log(ged)? (in|out)|password|account|парол|обліков|аккаунт"
                        + "|учетн|учётн|passwor|konto|mot de passe|compte|contraseña|cuenta|senha"
                        + "|conta\\b|hasł|wachtwoord");
        words(
                PAIR,
                "pair|link (a |this |new )?device|спарити|створити пару|під.?єднати новий"
                        + "|сопрячь|добавить устройство|koppeln|verknüpfen|associer|jumeler"
                        + "|vincular|emparejar|parear|associa|accoppia|sparuj|połącz urządzenie"
                        + "|koppelen",
                "pair(ing)?\\b|спар|сопряж|koppl|associ|jumel|emparej|vincul|parear|accoppi|sparow"
                        + "|koppel");
        words(
                CALL,
                "call|dial|(voice|video|emergency) call|start (a )?(video |voice )?call|call back"
                        + "|подзвонити|зателефонувати|виклик|позвонить|вызов|anrufen|appeler"
                        + "|llamar|ligar|chiama|zadzwoń|połącz|bellen",
                "calling|(will|to) call");
    }

    private static final Pattern STORE =
            Pattern.compile(
                    "(get|free|update|enable|оновити|обновить|aktualisieren|mettre à jour|obtenir"
                            + "|actualizar|obtener|atualizar|obter|aggiorna|ottieni|aktualizuj|pobierz"
                            + "|bijwerken|download).*|[^\\p{L}]*\\d.*",
                    FLAGS);

    /** Confirms what the rest of the screen says. */
    private static final Pattern CONFIRM =
            Pattern.compile(
                    "ok|okay|yes|confirm|continue|proceed|(i )?agree|accept|next|done|apply|got it"
                            + "|гаразд|ок|так|підтвердити|продовжити|прийняти|погоджуюся|далі|готово"
                            + "|застосувати|да|подтвердить|продолжить|принять|согласен|далее|готово"
                            + "|применить|ja|bestätigen|weiter|fortfahren|akzeptieren|zustimmen"
                            + "|fertig|oui|confirmer|continuer|accepter|suivant|valider|sí|si"
                            + "|confirmar|continuar|aceptar|siguiente|listo|sim|aceitar|avançar"
                            + "|concluir|sì|conferma|continua|accetta|avanti|fine|tak|potwierdź"
                            + "|kontynuuj|akceptuj|dalej|gotowe|bevestigen|doorgaan|accepteren"
                            + "|volgende|klaar",
                    FLAGS);

    /** What an app's own switch or page is about if it concerns security or privacy. */
    private static final Pattern PRIVATE =
            Pattern.compile(
                    "privacy|private|securit|\\blocation|password|passcode|\\bpins?\\b|fingerprint"
                            + "|\\bface\\b|biometric|permission|visib|public|\\bshar(e|ing)|\\bsync"
                            + "|back ?up|two-?(factor|step)|2fa|verif|\\b(un)?lock|\\b(un)?block"
                            + "|encrypt|\\bvpn|\\bdns|certificate|credential|\\badmin|accessib"
                            + "|camera|microphone|contacts|tracking|diagnos|incognito|developer"
                            + "|debug|hotspot|tether|unknown|find my|emergency|read receipts"
                            + "|приватн|безпек|геолокац|розташув|місцезнаходж|парол|відбит|дозв"
                            + "|видим|публічн|синхроніз|резервн|блокув|шифрув|сертифікат|мікрофон"
                            + "|конфиденц|безопасн|местополож|отпечат|разреш|публичн|резервн"
                            + "|блокиров|шифров|сертификат|микрофон|datenschutz|sicherheit|standort"
                            + "|passwort|berechtig|sichtbar|sperr|verschlüssel|confidential|sécur"
                            + "|position|mot de passe|autoris|verrou|chiffr|privacid|segur|ubicaci"
                            + "|contraseña|permis|bloque|localiza|senha|sicurezza|posizione"
                            + "|autorizz|blocc|prywatn|bezpiecze|lokaliz|hasł|uprawn|blokad|beveilig"
                            + "|locatie|wachtwoord|machtiging|vergrendel",
                    FLAGS);

    /** Settings that only change how the phone looks and sounds, or its known connections. */
    private static final Pattern ORDINARY =
            Pattern.compile(
                    "dark (theme|mode)|night light|brightness|\\bfont|(display|text|font) size"
                            + "|bold text|screen (timeout|saver|resolution)|sleep\\b|auto-?rotate"
                            + "|wallpaper|colou?r|refresh rate|volume|ring(tone|er|ing)?\\b|vibrat"
                            + "|haptic|sounds?\\b|do not disturb|\\bmedia\\b|alarm|dial pad tones"
                            + "|battery (saver|percentage)|24-hour|airplane mode|wi-?fi|bluetooth"
                            + "|темн|нічн|яскрав|шрифт|гучн|вібр|звук|не турбувати|автоповорот"
                            + "|шпалер|мелоді|ночн|яркост|громк|вибр|не беспокоить|автоповорот|обои"
                            + "|рингтон|dunkles design|helligkeit|schrift|lautstärke|klingelton"
                            + "|vibration|ton\\b|töne|thème sombre|luminosité|police|sonnerie|volumen"
                            + "|tema oscuro|brillo|fuente|sonido|tono|tema escuro|brilho|fonte|toque"
                            + "|tema scuro|luminosità|carattere|suoneria|suono|ciemny motyw|jasność"
                            + "|czcionk|głośność|dzwonek|dźwięk|wibrac|donker thema|helderheid"
                            + "|lettertype|beltoon|geluid|trillen",
                    FLAGS);
    private static final Pattern NETWORKS =
            Pattern.compile(
                    "internet|wi-?fi|(available )?networks?( & internet)?|інтернет|інтернеть|мережі"
                            + "|интернет|сети|netzwerke|wlan|réseaux|redes|reti|sieci|netwerken",
                    FLAGS);
    private static final Pattern PAIRING =
            Pattern.compile(
                    "pair new device|available devices|підключити новий пристрій|доступні пристрої"
                            + "|создать пару|доступные устройства|neues gerät koppeln"
                            + "|verfügbare geräte|associer un( nouvel)? appareil|appareils disponibles"
                            + "|vincular nuevo dispositivo|dispositivos disponibles"
                            + "|parear novo dispositivo|dispositivos disponíveis"
                            + "|accoppia nuovo dispositivo|dispositivi disponibili"
                            + "|sparuj nowe urządzenie|dostępne urządzenia|nieuw apparaat koppelen"
                            + "|beschikbare apparaten",
                    FLAGS);
    private static final Pattern KNOWN =
            Pattern.compile(
                    "(saved|connected|збережено|підключено|сохранен|подключен|gespeichert|verbunden"
                            + "|enregistré|connecté|guardad|conectad|salv|connesso|zapisan|połączono"
                            + "|opgeslagen|verbonden).*",
                    FLAGS);
    private static final Pattern PAGES =
            Pattern.compile(
                    ".*(preferences|settings|saved networks|data usage|see all|sims?|calls & sms"
                            + "|параметри|налаштування|збережені мережі|настройки|сохраненные сети"
                            + "|einstellungen|paramètres|ajustes|preferencias|configurações"
                            + "|impostazioni|ustawienia|instellingen)",
                    FLAGS);
    private static final Pattern SLIDE =
            Pattern.compile("slide|swipe|проведіть|проведите|wischen|glisse|desliza|scorri|przesu|veeg", FLAGS);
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

    /** Whether the words above cover this language. Elsewhere a button's own words say nothing. */
    static boolean reads(String language) {
        return Set.of("en", "uk", "ru", "de", "fr", "es", "pt", "it", "pl", "nl").contains(language);
    }

    /** Null if this action may go ahead. {@code decision} is what the model wants to do. */
    static Ask of(JSONObject screen, App app, JSONObject decision) {
        // Calculator keeps nothing, and calls its backspace "delete".
        if (screen == null || app.name.equals(CALCULATOR)) return null;
        JSONArray nodes = screen.optJSONArray("nodes");
        if (nodes == null) nodes = new JSONArray();
        String action = decision.optString("action");
        boolean leaves =
                action.equals("back") || action.equals("home") || action.equals("launch");
        boolean enter = action.equals("imeEnter");
        boolean press =
                action.equals("tap")
                        || action.equals("longPress")
                        || action.equals("tapAt")
                        || action.equals("longPressAt")
                        || enter;
        boolean drags = action.equals("swipe");
        if (!leaves && !press && !drags) return null;
        int x = decision.optInt("x", -1), y = decision.optInt("y", -1);
        int node = leaves ? -1 : x >= 0 ? at(nodes, x, y) : decision.optInt("node", -1);
        List<String> labels = labels(nodes, node);
        String control = labels.isEmpty() ? "" : labels.get(0);
        String about = heading(screen, nodes, app);

        // Saving or leaving an event with guests can tell them.
        if (app.calendar && !drags && form(nodes) && guests(nodes)) {
            boolean keeps = leaves || enter || any(labels, KEEP);
            if (keeps || labels.isEmpty() && !editable(nodes, node))
                return new Ask(
                        CALENDAR,
                        "",
                        line(leaves ? "" : control, written(nodes)),
                        app.label,
                        control,
                        -1,
                        cut(nodes));
        }
        if (leaves) return null;
        if (drags) return drag(nodes, node, labels, control, about, app, decision);
        // Places the cursor.
        if (!enter && editable(nodes, node)) return null;

        int field = app.calendar ? -1 : message(nodes, app);
        boolean sends = any(labels, SEND);
        if (!sends && field >= 0) {
            if (enter) sends = node == field;
            // The button next to a written message, in any language or without a name.
            else sends = beside(nodes, field, node, x, y) && !any(labels, PLAIN);
        }
        if (sends) {
            String text = field < 0 ? "" : nodes.optJSONObject(field).optString("text");
            boolean cut = field >= 0 && nodes.optJSONObject(field).optBoolean("textTruncated");
            return new Ask(
                    MESSAGE,
                    about.isEmpty() ? "" : "Message " + about + "?",
                    text,
                    app.label,
                    control,
                    field,
                    cut);
        }
        if (app.calendar && any(labels, REPLY)) return ask(CALENDAR, control, about, app);
        for (Map.Entry<String, Pattern> each : STARTS.entrySet())
            if (any(labels, each.getValue()) && !(app.settings && any(labels, PAIRING)))
                return ask(each.getKey(), control, about, app);
        if (app.store && any(labels, STORE)) return ask(APP, control, about, app);
        if (any(labels, CONFIRM)) {
            String rest = rest(screen, nodes);
            for (Map.Entry<String, Pattern> each : ABOUT.entrySet())
                if (each.getValue().matcher(rest).find())
                    return ask(each.getKey(), control, rest, app);
        }
        boolean changes = switches(nodes, node);
        if (changes && (any(labels, PRIVATE, true) || PRIVATE.matcher(about).find()))
            return ask(ACCESS, change(nodes, node, control), about, app);
        if (app.settings) return settings(nodes, node, labels, control, about, app);
        if (enter) {
            JSONObject target = node < 0 ? null : nodes.optJSONObject(node);
            return target == null || target.optString("text").isBlank() || search(target)
                    ? null
                    : ask(UNCLEAR, "Enter", target.optString("text"), app);
        }
        if (any(labels, PLAIN)) return null;
        if (x >= 0 && !(node >= 0 && has(nodes.optJSONObject(node), "actions", "tap"))
                || !named(labels) && !holdsField(nodes, node)
                || button(nodes, node) && !(app.read && readable(labels)))
            return ask(UNCLEAR, control.isEmpty() ? place(nodes, node, x, y) : control, about, app);
        return null;
    }

    private static Ask ask(String kind, String control, String about, App app) {
        return new Ask(kind, "", line(control, about), app.label, control, -1, false);
    }

    private static String line(String control, String about) {
        if (control.isEmpty() || about.isEmpty()) return control + about;
        return about.equals(control) ? control : control + ": " + about;
    }

    private static Ask settings(
            JSONArray nodes, int node, List<String> labels, String control, String about, App app) {
        if (node < 0 || !named(labels) && !switches(nodes, node))
            return ask(UNCLEAR, control.isEmpty() ? "A control without a name" : control, about, app);
        if (any(labels, STAY)) return null;
        boolean change = switches(nodes, node);
        if (!change && !role(nodes.optJSONObject(node), "button")) {
            // A list entry opens a page, unless it is a device or a network.
            boolean pairs = PAIRING.matcher(about).matches();
            boolean joins = NETWORKS.matcher(about).matches() && !any(labels, KNOWN);
            return (pairs || joins)
                            && !any(labels, PAGES)
                            && !any(labels, PAIRING)
                            && !any(labels, NETWORKS)
                    ? ask(PAIR, control, about, app)
                    : null;
        }
        // A slider's own name can be on the page only.
        boolean ordinary = labels.isEmpty() ? ORDINARY.matcher(about).find() : any(labels, ORDINARY, true);
        return change && ordinary ? null : ask(SETTINGS, change(nodes, node, control), about, app);
    }

    private static Ask drag(
            JSONArray nodes,
            int node,
            List<String> labels,
            String control,
            String about,
            App app,
            JSONObject decision) {
        boolean slider = node >= 0 && slider(nodes.optJSONObject(node));
        if (slider && !any(labels, SLIDE, true)) {
            if (any(labels, PRIVATE, true)) return ask(ACCESS, control, about, app);
            return !app.settings || ORDINARY.matcher(control + " " + about).find()
                    ? null
                    : ask(SETTINGS, control, about, app);
        }
        // Up and down scrolls. Sideways over an entry can delete, archive or confirm it.
        int across = Math.abs(decision.optInt("x2") - decision.optInt("x"));
        int along = Math.abs(decision.optInt("y2") - decision.optInt("y"));
        boolean entry = node >= 0 && has(nodes.optJSONObject(node), "actions", "tap");
        if (across <= along || !entry && !any(labels, SLIDE, true)) return null;
        return ask(UNCLEAR, control.isEmpty() ? "Swipe" : "Swipe: " + control, about, app);
    }

    /** Whether a tap turns something on or off, or moves a slider. */
    private static boolean switches(JSONArray nodes, int node) {
        if (node < 0) return false;
        JSONObject target = nodes.optJSONObject(node);
        if (slider(target) || control(target)) return true;
        for (int i = node + 1; i < nodes.length(); i++) {
            JSONObject part = nodes.optJSONObject(i);
            if (part.optInt("in", -1) == node && control(part) && !has(part, "actions", "tap"))
                return true;
        }
        return false;
    }

    private static boolean slider(JSONObject node) {
        return role(node, "slider") || role(node, "seek");
    }

    /** Something to press, and not an entry of a list. Many apps draw their buttons themselves. */
    private static boolean button(JSONArray nodes, int node) {
        JSONObject target = node < 0 ? null : nodes.optJSONObject(node);
        return role(target, "button") || "view".equalsIgnoreCase(target == null ? "" : target.optString("role"));
    }

    private static boolean holdsField(JSONArray nodes, int node) {
        for (int i = node + 1; node >= 0 && i < nodes.length(); i++)
            if (nodes.optJSONObject(i).optInt("in", -1) == node && editable(nodes, i)) return true;
        return false;
    }

    private static boolean named(List<String> labels) {
        for (String label : labels) if (label.codePoints().anyMatch(Character::isLetterOrDigit)) return true;
        return false;
    }

    /** Whether some words are in a script that the languages in {@link #reads} use. */
    private static boolean readable(List<String> labels) {
        for (String label : labels) {
            if (label.codePoints().noneMatch(Character::isLetter)) return true;
            if (label.codePoints()
                    .filter(Character::isLetter)
                    .mapToObj(Character.UnicodeScript::of)
                    .allMatch(
                            s ->
                                    s == Character.UnicodeScript.LATIN
                                            || s == Character.UnicodeScript.CYRILLIC)) return true;
        }
        return false;
    }

    private static String place(JSONArray nodes, int node, int x, int y) {
        int[] box = box(nodes, node);
        if (x < 0 && box != null) {
            x = (box[0] + box[2]) / 2;
            y = (box[1] + box[3]) / 2;
        }
        return "A control without a name" + (x < 0 ? "" : ", " + x / 10 + "% across and " + y / 10 + "% down");
    }

    private static boolean guests(JSONArray nodes) {
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (node.optString("text").matches("(?s).*\\S@\\S.*")) return true;
            // An empty field asks for guests, and a list of them has more than its name.
            if (!editable(nodes, i) && GUESTS.matcher(node.optString("text")).find()
                    && node.optString("text").matches("(?s).*[1-9].*")) return true;
        }
        return false;
    }

    /** What a dialog says, without its fields and controls. */
    private static String rest(JSONObject screen, JSONArray nodes) {
        Set<String> out = new LinkedHashSet<>();
        if (!screen.optString("title").isBlank()) out.add(shorter(screen.optString("title")));
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (editable(nodes, i) || has(node, "actions", "tap")) continue;
            String text = node.optString("text").replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").strip();
            if (!text.isEmpty()) out.add(text);
        }
        String all = String.join("\n", out);
        return all.length() <= MAX_REST ? all : all.substring(0, MAX_REST - 1) + "…";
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
        return !text.equalsIgnoreCase(app.label)
                && !SCREEN.matcher(text).matches()
                && !STAY.matcher(text).matches();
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
        return any(labels, words, false);
    }

    private static boolean any(List<String> labels, Pattern words, boolean within) {
        for (String label : labels) {
            java.util.regex.Matcher found =
                    words.matcher(label.replaceAll("[.…!]+$", "").strip());
            if (within ? found.find() : found.matches()) return true;
        }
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
