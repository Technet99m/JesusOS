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
import java.util.regex.Matcher;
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

    /** Overwrites something, or the app says that there is no way back. */
    static final String FINAL = "final";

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

    /** Local view identities, never supplied by the model or sent in the observation. */
    static final class Calculator {
        private static final Pattern KEY = Pattern.compile(
                "com\\.android\\.calculator2:id/(del|clr|eq|paren|dec_point|digit_[0-9]"
                        + "|op_(add|sub|mul|div|pct|sqrt|sqr|pow|fact)|const_(pi|e)"
                        + "|fun_(arcsin|arccos|arctan|sin|cos|tan|ln|exp|log|10pow)|toggle_(inv|mode))");
        private final Set<Integer> keys = new LinkedHashSet<>();
        private int dismiss = -1;
        private boolean clearing;

        void observe(int index, String id, boolean timeout) {
            // A positive button can still receive coordinates if the node list is full.
            if ("android:id/button1".equals(id) && !timeout) clearing = true;
            if (index < 0) return;
            if ("android:id/button2".equals(id)) dismiss = index;
            if (KEY.matcher(id).matches()) keys.add(index);
        }
    }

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
                        + "|betalen|nu bestellen|abonneren|overmaken"
                        + "|(\\p{L}+ ){1,3}(kaufen|bezahlen|bestellen|überweisen|kopen|betalen)",
                "buy|purchas|pay(ment|ing)?\\b|charged|subscri|total|\\border\\b|checkout|donat|\\bmoney\\b"
                        + "|грош|деньг|\\bgeld\\b|dinero|dinheiro|denaro|pieniąd"
                        + "|\\btransfer|купі|купу|оплат|сплат|замовл"
                        + "|покуп|заказ|kauf|zahl|bestell|achat|paie|commande|compra|pago|pagam"
                        + "|acquist|ordine|zakup|płatno|zamówien|aankoop|betal|\\p{Sc}\\s?\\d"
                        + "|\\d\\s?(\\p{Sc}|usd|eur|uah|zł)");
        words(
                DELETE,
                "delete|erase|remove|unsend|wipe|empty|discard|reset|format|factory reset"
                        + "|don.t (save|keep)|leave without saving"
                        + "|permanently delete|move to (trash|bin)|clear (all|data|history|storage"
                        + "|cache|chat|browsing|conversation|log).*|видалити|очистити|стерти|скинути"
                        + "|вилучити|прибрати|удалить|очистить|стереть|сбросить|убрать|löschen"
                        + "|entfernen|leeren|zurücksetzen|verwerfen|supprimer|effacer|vider"
                        + "|réinitialiser|retirer|eliminar|borrar|quitar|vaciar|restablecer"
                        + "|descartar|excluir|apagar|remover|limpar|redefinir|elimina|cancella"
                        + "|rimuovi|svuota|ripristina|usuń|wyczyść|opróżnij|zresetuj|odrzuć"
                        + "|verwijderen|wissen|legen|resetten|не (зберігати|сохранять)|nicht speichern"
                        + "|ne pas enregistrer|no guardar|não salvar|non salvare|nie zapisuj"
                        + "|niet opslaan|(\\p{L}+ ){1,3}(löschen|entfernen|zurücksetzen|verwerfen"
                        + "|leeren|verwijderen|wissen)",
                "delet|eras|remov|factory|reset|discard|видал|очист|стер|скин"
                        + "|удал|сброс|lösch|entfern|zurücksetz"
                        + "|supprim|effac|réinitialis|elimin|borr|exclu|apag"
                        + "|cancell|rimuov|usun|usuń|verwijder|wis(t|sen)");
        words(
                FINAL,
                "overwrite|replace|save over|write over|revert|перезаписати|замінити"
                        + "|перезаписать|заменить|überschreiben|ersetzen|écraser|remplacer"
                        + "|sobrescribir|sobreescribir|reemplazar|sustituir|sobrescrever"
                        + "|substituir|sovrascrivi|sostituisci|nadpisz|zastąp|overschrijven"
                        + "|vervangen|(\\p{L}+ ){1,3}(überschreiben|ersetzen|overschrijven"
                        + "|vervangen)",
                "undone|permanen|irreversib|overwrit|replac|already exists|will be lost"
                        + "|незворотн|перезапис|замін|буд(е|уть) втрачен|необратим|безвозвратн"
                        + "|замен|перезапис|будут? (потерян|утерян)|endgültig|unwiderruflich"
                        + "|überschr|ersetz|verloren|définitiv|irréversib|écras|remplac|perdu"
                        + "|definitiv|sobr?escri|sobreescri|reemplaz|substitu|perder|perdid"
                        + "|sovrascri|sostitu|trwale|nieodwracaln|nadpis|zastąp|utracon"
                        + "|onomkeerbaar|overschr|vervang");
        words(
                APP,
                "install|reinstall|uninstall|force stop|встановити|видалити застосунок"
                        + "|установить|installieren|deinstallieren|installer|désinstaller"
                        + "|instalar|desinstalar|installa|disinstalla|zainstaluj|odinstaluj"
                        + "|installeren|de-installeren"
                        + "|(\\p{L}+ ){1,3}(installieren|deinstallieren|installeren)",
                "(un|re)?install|встанов|установ|deinstall|désinstall|(des)?instal|disinstall"
                        + "|odinstal|zainstal");
        words(
                ACCESS,
                "allow|grant|permit|revoke|make (\\p{L}+ ){0,3}(public|private|visible)"
                        + "|відкликати|зробити (загальнодоступн|публічн|відкрит)\\p{L}*|отозвать"
                        + "|сделать (общедоступн|публичн|открыт)\\p{L}*|widerrufen|öffentlich machen"
                        + "|révoquer|rendre publi\\p{L}*|revocar|hacer públic\\p{L}*|revogar"
                        + "|tornar públic\\p{L}*|revoca|rendi pubblic\\p{L}*|cofnij dostęp|upublicznij"
                        + "|intrekken|openbaar maken|(\\p{L}+ ){1,3}(widerrufen|intrekken)|authori[sz]e|give access|trust|дозволити|надати|довіряти"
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
                        + "|uitloggen|aanmelden|afmelden|registreren|account toevoegen"
                        + "|(konto|account) (anlegen|erstellen|aanmaken)",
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

    // The first words of a control that confirms something and also says what. The first ones agree
    // to all that the screen says, the others only to what they name themselves.
    private static final Pattern AGREES =
            Pattern.compile(
                    "(confirm|complete|yes|ok|okay|(i )?(agree|accept|confirm)|approve"
                    + "|finish|finali[sz]e|process|підтвер\\p{L}*|так|завершити|погодити\\p{L}*"
                    + "|погоджуюся?|прийняти|подтвер\\p{L}*|да|завершить|принять|согла\\p{L}*"
                    + "|bestätigen|ja|abschließen|akzeptieren|zustimmen|confirmer|oui"
                    + "|accepter|terminer|finaliser|valider|confirmar|sí|si|aceptar|completar"
                    + "|finalizar|sim|aceitar|concluir|conferma\\p{L}*|sì|accetta|completa"
                    + "|potwier\\p{L}*|tak|akceptuj|zakończ|bevestig\\p{L}*|accepteren"
                    + "|voltooi\\p{L}*|afronden|(\\p{L}+ ){1,3}(bestätigen|abschließen"
                    + "|akzeptieren|bevestigen|accepteren|afronden))(?![\\p{L}\\p{N}]).*",
                    FLAGS);
    private static final Pattern APPLIES =
            Pattern.compile(
                    "(save|change|update|continue|proceed|apply|submit|set|next|go to|done"
                    + "|use|зберегти|змінити|оновити|продовжити|застосувати|далі|перейти"
                    + "|сохранить|изменить|обновить|продолжить|применить|далее|перейти"
                    + "|speichern|ändern|aktualisieren|weiter|fortfahren|anwenden|enregistrer"
                    + "|modifier|changer|continuer|appliquer|guardar|cambiar|actualizar"
                    + "|continuar|aplicar|salvar|alterar|atualizar|avançar|salva|cambia"
                    + "|modifica|aggiorna|continua|applica|zapisz|zmień|zaktualizuj|kontynuuj"
                    + "|dalej|zastosuj|opslaan|wijzigen|bijwerken|doorgaan|toepassen"
                    + "|(\\p{L}+ ){1,3}(speichern|ändern|aktualisieren|opslaan|wijzigen))(?![\\p{L}\\p{N}]).*",
                    FLAGS);
    private static final Pattern SECRET =
            Pattern.compile(
                    "password|passcode|passphrase|passkey|\\bpins?\\b|security (code"
                    + "|question)|two-?(factor|step)|2fa|recovery (email|phone|code)|парол"
                    + "|код безпеки|двоетапн|двофактор|код безопасности|двухэтап|двухфактор"
                    + "|passwor|kennwort|mot de passe|contraseña|senha\\b|hasł|wachtwoord",
                    FLAGS);

    /** The app itself says that there is no way back. */
    private static final Pattern WARNS =
            Pattern.compile(
                    "can.?t be (undone|reversed|restored|recovered|changed back)"
                            + "|can ?not be (undone|reversed|restored|recovered|changed back)|(can.?t"
                            + "|can ?not|won.t be able to|no way to) (undo|reverse|restore|recover"
                            + "|get (it|them|this) back)|no undo|irreversib|irrevocab|already exists"
                            + "|will (also )?(overwrite|replace)|will be (\\p{L}+ )?(lost|overwritten"
                            + "|replaced|discarded)|(overwrite|replace)[^.\\n]{0,300}\\?"
                            + "|не(можливо| можна)( буде)? (скасувати|відмінити|повернути|відновити)"
                            + "|незворотн|безповоротн|(вже|уже) існує|буд(е|уть) (\\p{L}+ )?(втрачен"
                            + "|замінен|перезаписан)|(перезаписати|замінити)[^.\\n]{0,300}\\?"
                            + "|не(возможно|льзя)( будет)? (отменить|восстановить|вернуть)|необратим"
                            + "|безвозвратн|уже существует|буд(ет|ут) (\\p{L}+ )?(потерян|утерян"
                            + "|замен[её]н|перезаписан)|(перезаписать|заменить)[^.\\n]{0,300}\\?"
                            + "|nicht (mehr )?(rückgängig|wiederherge|widerruf)|unwiderruflich"
                            + "|(existiert|vorhanden|gibt es) bereits|bereits (vorhanden|existiert)"
                            + "|(wird|werden|gehen|geht) [^.\\n]{0,200}(überschrieben|ersetzt|verloren)"
                            + "|(überschreiben|ersetzen)[^.\\n]{0,300}\\?"
                            + "|irréversib|irrévocab|ne (peut|pourra|pourrez|pouvez"
                            + "|peuvent)[^.\\n]{0,40}(annul|récupér|restaur)|existe déjà|(sera"
                            + "|seront) [^.\\n]{0,30}(perdu|écrasé|remplacé)|(écraser"
                            + "|remplacer)[^.\\n]{0,300}\\?"
                            + "|no se (puede|podrá|pueden|podrán) (deshacer|revertir|recuperar)"
                            + "|ya existe|se (perder|sobrescribir|sobreescribir|reemplazar)(á|án)"
                            + "|(sobrescribir|reemplazar|sustituir)[^.\\n]{0,300}\\?"
                            + "|irreversív|irrevogáv|não (pode|poderá|podem"
                            + "|é possível)[^.\\n]{0,30}(desf|revert|recuper)|já existe|(será"
                            + "|serão) [^.\\n]{0,30}(perdid|substituíd|sobrescrit)|(sobrescrever"
                            + "|substituir)[^.\\n]{0,300}\\?"
                            + "|non (può|possono|potrà|potranno|è possibile)[^.\\n]{0,30}(annull"
                            + "|ripristin|recuper)|esiste già|(verrà|verranno|sarà"
                            + "|saranno) [^.\\n]{0,30}(pers[oaie]|sovrascritt|sostituit)"
                            + "|(sovrascrivere|sostituire)[^.\\n]{0,300}\\?"
                            + "|nieodwracaln|nieodwołaln|nie (można|będzie można"
                            + "|da się)[^.\\n]{0,30}(cofn|odzysk|przywr)|już istnieje|zostan(ie"
                            + "|ą) [^.\\n]{0,30}(utracon|nadpisan|zastąpion)|(nadpisać"
                            + "|zastąpić)[^.\\n]{0,300}\\?"
                            + "|onomkeerbaar|onherroepelijk|niet (meer )?(ongedaan|herstel|terug)"
                            + "|bestaat al|(wordt|worden|gaat|gaan) [^.\\n]{0,30}(overschreven"
                            + "|vervangen|verloren)|(overschrijven|vervangen)[^.\\n]{0,300}\\?",
                    FLAGS);

    /** Says it less clearly. Ordinary messages do too, so this counts only in a dialog. */
    private static final Pattern HINTS =
            Pattern.compile(
                    "permanently|for good|forever|will (also )?(erase|delete|remove|wipe)"
                            + "|will be (\\p{L}+ )?(deleted|erased|removed|wiped)|назавжди|остаточно"
                            + "|буд(е|уть) (\\p{L}+ )?(видален|стерт)|навсегда|буд(ет"
                            + "|ут) (\\p{L}+ )?(удал[её]н|ст[её]рт)|endgültig|dauerhaft|(wird"
                            + "|werden) [^.\\n]{0,40}(gelöscht|entfernt)|définitivement|(sera"
                            + "|seront) [^.\\n]{0,30}(supprimé|effacé)|permanentemente|definitivamente"
                            + "|para siempre|se (eliminar|borrar)(á|án)|para sempre|(será"
                            + "|serão) [^.\\n]{0,30}(excluíd|apagad)|per sempre|(verrà|verranno|sarà"
                            + "|saranno) [^.\\n]{0,30}(eliminat|cancellat)|trwale|na zawsze|zostan(ie"
                            + "|ą) [^.\\n]{0,30}usunięt|definitief|(wordt"
                            + "|worden) [^.\\n]{0,30}(verwijderd|gewist)",
                    FLAGS);

    /** A dialog that asks whether to send something. {@link #find} prepares the text. */
    private static final Pattern SENT =
            Pattern.compile(
                    "(send|publish|submit|share|forward)[^.\\n]{0,300}\\?|post (this|it|your"
                            + "|now|to)[^.\\n]{0,300}\\?|will (now )?be (sent|published|posted"
                            + "|shared)|(надіслати|відправити|опублікувати|переслати|отправить"
                            + "|опубликовать|переслать|senden|abschicken|veröffentlichen"
                            + "|weiterleiten|envoyer|publier|transférer|enviar|publicar|reenviar"
                            + "|encaminhar|inviare|\\binvia\\b|pubblicare|inoltrare|wysłać"
                            + "|\\bwyślij\\b|opublikować|verzenden|versturen|publiceren"
                            + "|doorsturen)[^.\\n]{0,300}\\?|буд(е|уть|ет|ут) (надіслан"
                            + "|відправлен|опублікован|отправлен|опубликован)|(wird"
                            + "|werden) [^.\\n]{0,200}(gesendet|veröffentlicht)|(sera"
                            + "|seront) [^.\\n]{0,200}(envoyé|publié)|se (enviar|publicar)(á|án)"
                            + "|(será|serão) [^.\\n]{0,200}(enviad|publicad)|(verrà|verranno|sarà"
                            + "|saranno) [^.\\n]{0,200}(inviat|pubblicat)|zostan(ie"
                            + "|ą) [^.\\n]{0,200}(wysłan|opublikowan)|(wordt"
                            + "|worden) [^.\\n]{0,200}(verzonden|verstuurd|gepubliceerd)",
                    FLAGS);

    /** A dot that ends no sentence, as in an address or the name of a file. */
    private static final Pattern DOT =
            Pattern.compile("\\.(?![\"'”’»)\\]]*([\\s\\u00a0\\u202f]|$))");

    /** The same after an initial or a title. */
    private static final Pattern TITLE =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}'’])(\\p{L}|dr|mr|ms|mrs|prof|st|jr|sr|sra|hr|fr|mme|dott|sig"
                            + "|dhr|mevr)\\.",
                    FLAGS);

    /** What somebody said, next to other words. A dialog can show a message this way. */
    private static final Pattern QUOTE =
            Pattern.compile(
                    "“[^”\\n]{1,500}”|«[^»\\n]{1,500}»|„[^“”\\n]{1,500}[“”]"
                            + "|(?<![\\p{L}\\p{N}])\"[^\"\\n]{1,500}\"(?![\\p{L}\\p{N}])");

    // The title of a dialog that sends something, without a question. Only whole lines count, and
    // only the names of things that are sent: "Send me the keys" is what somebody wrote.
    private static final String VERB =
            "(send|post|publish|submit|share|forward|надіслати|відправити|опублікувати|переслати"
                    + "|поділитися|отправить|опубликовать|переслать|поделиться|envoyer|publier"
                    + "|partager|transférer|enviar|publicar|compartir|compartilhar|reenviar"
                    + "|encaminhar|inviare|invia|pubblicare|pubblica|condividi|inoltra|wyślij"
                    + "|wysłać|opublikuj|udostępnij|przekaż|prześlij( dalej)?|partilhar"
                    + "|faire suivre)";
    private static final String SENT_THING =
            "(messages?|texts?|sms|mms|e-?mails?|mails?|reply|comments?|posts?|photos?|pictures?"
                    + "|images?|videos?|files?|documents?|attachments?|invitations?|invites?|forms?"
                    + "|links?|contacts?|location|повідомлення|лист|коментар|відповідь|фото|відео"
                    + "|файли?|допис|запрошення|документи?|посилання|сообщение|письмо|комментарий"
                    + "|ответ|видео|файлы?|документы?|приглашение|ссылку|courriel|réponse"
                    + "|commentaire|fichiers?|publication|invitation|mensajes?|correo|respuesta"
                    + "|comentario|fotos?|archivos?|mensage(m|ns)|resposta|comentário|arquivos?"
                    + "|messaggi(o)?|risposta|commento|wiadomość|odpowiedź|komentarz|zdjęci[ea]"
                    + "|дописом|публікацію|публікацією|пост|постом|запись|записью|сообщением"
                    + "|publicación|publicação|vidéo|vídeo|wpis|pliki?|nachricht(en)?|antwort|kommentar|beitrag|bild(er)?|datei(en)?"
                    + "|einladung|standort|bericht(en)?|antwoord|reactie|bestand(en)?|locatie)";
    private static final String WHICH =
            "((this|these|the|your|a|an|new|my|selected|\\d+|це|цей|это|le|la|les|ce|cette|el|este|esta"
                    + "|o|il|lo|questo|tę|ten|to) ){0,2}";

    /** Any counted things, such as "3 new songs" or "3 foto's". */
    private static final String SOME = "\\d+ [\\p{L}'’]+( \\p{L}+)?";

    /** An account, a telephone number or an address, but not "@anna's post". */
    private static final String ADDRESSEE =
            "(?!\\S*['’]s )(\\S*@[\\p{L}\\p{N}]|[+(]?\\d[\\d ()-]{6,}).*";

    /** Whom something is for, after what it is: "with Anna", "Анні". Not "with me". */
    private static final String FOR_WHOM =
            "( ((?<!(udostępnij|prześlij|przekaż|wyślij|dalej) )to|with|до|на|для|з|зі|із"
                    + "|с|со|à|aux?|avec|al|ad|alla|para|con|com|do|op"
                    // "Share a photo" is English and names nobody.
                    + "|(?<!(send|post|publish|submit|share|forward|reply|comment) )a"
                    + "(?! " + SENT_THING + "$))"
                    + " (?!(me|us)(?!\\p{L}))[\\p{L}\\p{N}+@].*| (?-i:[А-ЯІЇЄҐ]).*"
                    // "3 особам" gets it, and "3 фото" is what is shared.
                    + "| (\\d+ (\\p{L}+[ая]м|особі|людині|другу|человеку)(?!\\p{L})|(всім|усім|друзям"
                    + "|друзьям|підписникам|групі|контактам|всем"
                    + "|подписчикам|группе|wszystkim|znajomym|obserwującym|grupie|kontaktom)"
                    + "(?!\\p{L})).*| " + ADDRESSEE + ")";
    private static final String POLISH_PEOPLE =
            "(\\p{L}+(om|ym|im)|osobie|znajomemu|kontaktowi)(?!\\p{L})";

    /** Some things, and not "3 osobom", who would get them. */
    private static final String COUNTED =
            "\\d+ (?!" + POLISH_PEOPLE + ")((nowe|nowych|wybrane|wybranych) )?\\p{L}+";
    private static final String LAST_VERB =
            "(senden|schicken|teilen|weiterleiten|verzenden|versturen|sturen|delen|doorsturen)";

    /** The name of a control that shares something with somebody, in the order of any language. */
    private static final Pattern SHARES_WITH =
            Pattern.compile(
                    VERB + "( " + WHICH + SENT_THING + "| " + SOME + ")?" + FOR_WHOM
                            // Without a preposition, all but what is shared can be a recipient.
                            + "|udostępnij (?!" + WHICH + SENT_THING + "$|" + COUNTED + "$)"
                            + "[\\p{L}\\p{N}@+].*"
                            + "|(prześlij( dalej)?|przekaż|wyślij) ((" + WHICH + SENT_THING + "|"
                            + COUNTED + ") [\\p{L}\\p{N}@+]|(?-i:\\p{Lu})|\\d+ " + POLISH_PEOPLE
                            // "Forward this to …"
                            + "|to (?!(" + WHICH + SENT_THING + "|dalej)$)[\\p{L}\\p{N}@+]).*"
                            + "|([\\p{L}\\p{N}'’]+ ){0,3}(an|mit|aan|naar|met) .+ " + LAST_VERB
                            + "|(teilen|delen|weiterleiten|doorsturen) (mit|met|an|naar|aan) .+"
                            // At once, and so without a menu.
                            + "|" + VERB + "( [\\p{L}\\p{N}'’]+){0,4}"
                            + " (now|teraz|зараз|сейчас|maintenant|ahora|agora|ora|adesso)"
                            + "|([\\p{L}\\p{N}'’]+ ){0,3}(jetzt|nu) ([\\p{L}\\p{N}'’]+ ){0,3}"
                            + LAST_VERB,
                    FLAGS);

    private static final Pattern COLON =
            Pattern.compile(
                    "(?<!\\p{L})(to|with|via|з|із|с|до|для|на|mit|an|avec|à|con|a|com|para|ad|z|do|dla"
                            + "|met|aan|naar|udostępnij|przekaż|prześlij) ?: ?",
                    FLAGS);

    private static final Pattern TITLED =
            Pattern.compile(
                    VERB
                            + "( (this|the|your|a|an|new|my|selected|\\d+|це|цей|это|le|la|les|ce"
                            + "|cette|el|este|esta|o|il|lo|questo|tę|ten|to)){0,2} "
                            + SENT_THING
                            + "(:.*| (to|with|via|as|now|anyway|до|на|для|з|через|с|à|aux?|avec|par"
                            + "|al?|ad|alla|para|con|com|por|do|przez) .+| (now|anyway)"
                            + "| (?-i:[А-ЯІЇЄҐ]).*)?"
                            // Straight to whom, or to what the message says.
                            + "|"
                            + VERB
                            + "( "
                            + SENT_THING
                            + ")?( (to|with|via|до|на|для|з|с|à|aux?|avec|al|ad|alla|para|con|com"
                            + "|do|(?<!(send|post|publish|submit|share|forward) )a)"
                            + "( (?!(me|us)(?!\\p{L})).+)?| (?-i:[А-ЯІЇЄҐ]).*| “”.*)"
                            + "|(“” )?(an|mit|aan|naar|met) .+ (senden|schicken|teilen|weiterleiten"
                            + "|verzenden|versturen|sturen|delen|doorsturen)"
                            + "|((\\p{L}+ ){0,2}"
                            + SENT_THING
                            + "( (an|mit|per|aan|naar|met|via) .+)? (senden|absenden|abschicken"
                            + "|verschicken|versenden|veröffentlichen|teilen|weiterleiten|posten"
                            + "|verzenden|versturen|sturen|plaatsen|publiceren|delen|doorsturen))"
                            + "|(you.re |you are )?(ready|about) to (send|post|publish|submit|share"
                            + "|forward)( .+)?|confirm (send|sending|post|posting|publishing)"
                            + "|(готово до|підтвердити|підтвердження) (надсилання|відправлення)"
                            + "|(готово к|подтвердить|подтверждение) отправк[еуи]"
                            + "|(senden|versand) bestätigen|bereit zum senden|prêt à envoyer"
                            + "|confirmer l.envoi|listo para enviar|pronto para enviar"
                            + "|confirmar (el )?(envío|envio)|pronto (per l.invio|da inviare)"
                            + "|conferma(re)? (l.)?invio|gotowe do wysłania"
                            + "|(potwierdź|potwierdzenie) (wysłani[ea]|wysyłki)"
                            + "|klaar om te (verzenden|versturen)|(verzenden|verzending) bevestigen",
                    FLAGS);

    /** The same without saying what, and a line that begins with it but is said to somebody. */
    private static final Pattern VERBS =
            Pattern.compile(VERB + "|senden|teilen|verzenden|versturen|delen", FLAGS);
    private static final Pattern VERB_FIRST =
            Pattern.compile(VERB + " (?!(me|us|him|her|them|it)(?!\\p{L})).+", FLAGS);

    /** Any things between a verb and whom they are for. */
    private static final String WHAT = "([^ ]+ ){1,12}?";

    /** After these comes what it is about or where it is from. */
    private static final String OF = "(про|із|зі|из|від|от|о|об|за|по|над|при|через|od|ze|przez)";

    /** People without a name. */
    private static final String PEOPLE =
            "((?!" + OF + " )[^ ]+ ){0,3}?(everyone|everybody|anyone|friends?|family"
                    + "|contacts?|followers?|subscribers?"
                    + "|people|others|groups?|team|members|guests|participants|colleagues?|wife"
                    + "|partner|parents|sister|brother|daughter|son"
                    + "|husband|mom|mum|dad|mother|father|boss|всім|усім|друз\\p{L}+|контакт\\p{L}*"
                    + "|груп\\p{L}*|родин\\p{L}*|підписник\\p{L}*|людям|всем|подписчик\\p{L}*|семь\\p{L}+"
                    + "|freund\\p{L}*|familie|kontakt\\p{L}*|gruppen?|allen?|leuten?|tous|amie?s?|famille"
                    + "|groupe|abonnés|todos|amig[oa]s?|familia|contactos?|grupo|seguidores|família"
                    + "|contatos?|tutti|amic[oai]|amiche|famiglia|contatti|gruppo|wszystkim|znajom\\p{L}+"
                    + "|rodzin\\p{L}*|grup\\p{L}*|obserwującym|iedereen|vrienden|contacten|groep"
                    + "|volgers)(?!\\p{L}).*";

    /** Somebody by name, by number or by address. */
    private static final String SOMEBODY =
            "((?!" + OF + " )[^ ]+ ){0,2}?((?-i:\\p{Lu})|@[\\p{L}\\p{N}]|[+(]?\\d[\\d ()-]{6,}).*";

    /** Parts of a phone and other devices. What goes there is a setting. */
    private static final String PLACES =
            "((the|your|this|my|der|den|dem|dein\\p{L}*|het|de) )?(bluetooth|tv|fernseher|watch"
                    + "|(lock|home) ?screen|sperrbildschirm|startbildschirm|voicemail|mailbox"
                    + "|speakers?|lautsprecher|headphones|kopfhörer|printer|drucker|clipboard"
                    + "|zwischenablage|notifications?|spam|trash|bin|papierkorb|drafts?|archive|archiv"
                    + "|phone|tablet|computer|sd card)";

    /**
     * A whole line that says what goes to whom, such as "Send the keys to Anna". In a dialog that is
     * a question, with or without its mark. "Send me the keys" is what somebody wrote, and so are
     * the words of somebody who says "I".
     */
    private static Pattern hands(String whom) {
        return Pattern.compile(
                "(?!.* (?-i:I)([ '’]|$))(?!.* (me|us)[?!]?$)(?!.* set to )("
                        + "((send|publish|submit|share|forward) (?!(me|us) )"
                        // These are nouns as well: "Email signature with logo".
                        + "|(post|email|text|message) (?=(the|this|these|that|those|it|your|my|a|an"
                        + "|all|\\d+|“”) ))"
                        + WHAT + "(to|with) (?!" + PLACES + "$)" + whom
                        + "|(envoyer|publier|partager|transférer|faire suivre|enviar|publicar|compartir"
                        + "|compartilhar|partilhar|reenviar|encaminhar|inviare|invia|pubblicare"
                        + "|pubblica|condividere|condividi|inoltrare|inoltra) " + WHAT
                        + "(à|aux?|avec|al?|ad|all[aeo]|ai|agli|para|con|com|aos?|às) (?!" + PLACES
                        + "$)" + whom
                        // These need no word before a recipient, but have some for what it is about.
                        + "|(надіслати|відправити|опублікувати|переслати|поділитися|отправить"
                        + "|опубликовать|переслать|поделиться|wyślij|wysłać|opublikuj|opublikować"
                        + "|udostępnij|udostępnić|przekaż|przekazać|prześlij|przesłać) " + WHAT
                        + "(?<!(^| )" + OF + " )"
                        + "(?!" + PLACES + "$)" + whom
                        + "|(?!(ich|du|wir|bitte|ik|wij|kun|kan|kannst|kann) )" + WHAT
                        + "(an|mit|aan|naar|met) (?!" + PLACES + " " + LAST_VERB + "$)" + whom
                        + "(?<= " + LAST_VERB + "[?]?)"
                        + "|(sende|schicke?|teile|leite|stuur|verstuur|verzend|deel) " + WHAT
                        + "(an|mit|aan|naar|met) (?!" + PLACES + "$)" + whom + ")",
                FLAGS);
    }

    private static final Pattern HANDS_TO = hands(SOMEBODY), HANDS_OUT = hands(PEOPLE);

    /** "Send Anna the keys". */
    private static final Pattern GIVES =
            Pattern.compile(
                    "(send|forward)( (?!(about|at|by|for|from|in|on|to|via|when|with) )"
                            + "(?-i:\\p{Lu})[^ ]*){1,3} (the|a|an|your|my|this|these|that|those|\\d+) .+",
                    FLAGS);

    private static final Pattern ADDRESS =
            Pattern.compile("[\\p{L}\\p{N}]@[\\p{L}\\p{N}]|^[+(]?\\d[\\d ()-]{6,}$");
    /** The same within a title, as in "Send to Anna". */
    private static final Pattern TO_WHOM =
            Pattern.compile(
                    "(?<!\\p{L})(to|with|an|mit|до|з|с|à|avec|al?|ad|alla|para|con|com|do|aan|naar"
                            + "|met) (?-i:[\\p{Lu}\\d+])",
                    FLAGS);
    private static final Pattern WHERE_TO =
            Pattern.compile(
                    "(to|recipients?|кому|до|одержувач\\p{L}*|отримувач\\p{L}*|получател\\p{L}*|an"
                            + "|empfänger|à|destinataires?|para|destinatari\\p{L}*|a|do|odbiorc\\p{L}*"
                            + "|aan|ontvangers?)( ?:.*| (?-i:\\p{Lu}).*)?",
                    FLAGS);

    /** A button that begins with this sends, whatever follows. */
    private static final Pattern SENDS =
            Pattern.compile(
                    "(send|post|publish|submit|tweet|надіслати|надсилання|відправити"
                            + "|опублікувати|отправить|отправк\\p{L}*|опубликовать|senden|absenden"
                            + "|abschicken|verschicken|posten|veröffentlichen|envoyer|envoi|publier"
                            + "|enviar|envío|envio|publicar|invia|inviare|invio|pubblica|pubblicare"
                            + "|wyślij|wysłać|opublikuj|verzenden|versturen|plaatsen|publiceren"
                            + "|(\\p{L}+ ){1,3}(senden|absenden|abschicken|verschicken|posten"
                            + "|veröffentlichen|verzenden|versturen|plaatsen"
                            + "|publiceren))(?![\\p{L}\\p{N}]).*",
                    FLAGS);
    private static final Pattern SENDS_TO =
            Pattern.compile(
                    "((send|post|publish|submit|share|forward) (to|now|via|as|anyway)|надіслати"
                            + "|відправити|опублікувати|отправить|опубликовать|envoyer|publier"
                            + "|enviar|publicar|invia|pubblica|wyślij|opublikuj|verzenden"
                            + "|versturen|plaatsen)(?![\\p{L}\\p{N}]).*",
                    FLAGS);
    /** These only open something, unless a message is written. Then they can send it. */
    private static final Pattern SHARES =
            Pattern.compile(
                    "(reply|((add|leave|post) (a )?)?comment|share|forward|відповісти"
                            + "|(про)?коментувати|додати коментар|поділитися|поширити|переслати"
                            + "|ответить|(про)?комментировать|добавить комментарий|поделиться"
                            + "|переслать|antworten|kommentieren|teilen|weiterleiten|répondre"
                            + "|commenter|partager|transférer|faire suivre|responder|contestar"
                            + "|comentar|compartir|reenviar|compartilhar|partilhar|encaminhar"
                            + "|rispondi|commenta|condividi|inoltra|odpowiedz|(s)?komentuj|dodaj komentarz"
                            + "|udostępnij|przekaż|prześlij( dalej)?|beantwoorden|antwoorden|reageren"
                            + "|delen|doorsturen)( " + WHICH + SENT_THING
                            + "| " + SOME + "| to dalej)?(" + FOR_WHOM
                            + "| (as|via|через|per|par|por|przez|an|mit|aan|naar|met) .+"
                            + "| (with|to|з|с|avec|con|com|mit|met))?"
                            + "|(odpowiedz|udostępnij|przekaż)( " + SENT_THING + ")? (?-i:\\p{Lu}).*"
                            + "|([\\p{L}\\p{N}][^ ]* ){1,3}(antworten|kommentieren|beantwoorden|teilen"
                            + "|weiterleiten|delen|doorsturen)",
                    FLAGS);
    private static final Pattern SENDING =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])(send|post|publish|submit|tweet|надіслати|надсилання"
                            + "|відправити|опублікувати|отправить|отправк\\p{L}*|опубликовать|senden"
                            + "|absenden|abschicken|verschicken|posten|veröffentlichen|envoyer|envoi"
                            + "|publier|enviar|envío|envio|publicar|invia|inviare|invio|pubblica"
                            + "|pubblicare|wyślij|wysłać|opublikuj|verzenden|versturen|plaatsen"
                            + "|publiceren)(?![\\p{L}\\p{N}])",
                    FLAGS);
    private static final Pattern AND_SENDS =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])(and|&|та|і|и|und|et|y|e|i|en) (send|post|publish|submit|tweet"
                            + "|надіслати|надсилання|відправити|опублікувати|отправить|отправк\\p{L}*"
                            + "|опубликовать|senden|absenden|abschicken|verschicken|posten"
                            + "|veröffentlichen|envoyer|envoi|publier|enviar|envío|envio|publicar"
                            + "|invia|inviare|invio|pubblica|pubblicare|wyślij|wysłać|opublikuj"
                            + "|verzenden|versturen|plaatsen|publiceren)(?![\\p{L}\\p{N}])",
                    FLAGS);

    /** Ends something that was ordered or agreed. A plain Cancel only closes a dialog. */
    private static final Pattern CANCELS =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])((cancel|end)( (your|my|this|the))? (subscription|membership|plan"
                            + "|order|booking|reservation|trip|ride|appointment|purchase|payment"
                            + "|transfer|trial|delivery|ticket)s?|скасувати (\\p{L}+ )?(підписк"
                            + "|замовлен|бронюван|оплат|поїздк|запис|переказ)\\p{L}*"
                            + "|отменить (\\p{L}+ )?(подписк|заказ|бронирован|оплат|поездк|запись"
                            + "|перевод)\\p{L}*|(abo|abonnement|bestellung|buchung|mitgliedschaft"
                            + "|reservierung) (kündigen|stornieren|abbrechen|beenden)|(annuler"
                            + "|résilier) (l.|la |le |mon |ma |votre )?(abonnement|commande"
                            + "|réservation)|cancelar (la |el |mi |tu |su |a |o |sua )?(suscripción"
                            + "|pedido|reserva|assinatura|compra)|(annulla|disdici|annullare) (l.|la "
                            + "|il )?(abbonamento|ordine|prenotazione)|(anuluj"
                            + "|anulować) (\\p{L}+ )?(subskrypcj|zamówieni|rezerwacj)\\p{L}*"
                            + "|(abonnement|bestelling|reservering) (annuleren|opzeggen))(?!\\p{L})",
                    FLAGS);

    private static final Pattern TOGGLES =
            Pattern.compile(
                    "((turn|switch) ((it|this|that|them) )?(on|off)|disable|enable|deactivate"
                            + "|activate|stop|remove|вимкнути|увімкнути|відключити|деактивувати"
                            + "|отключить|выключить|включить|деактивировать|désactiver|activer"
                            + "|desactivar|activar|desativar|ativar|disattiva(re)?|attiva(re)?"
                            + "|(wy|w)łącz(yć)?)(?![\\p{L}\\p{N}]).*|([\\p{L}\\p{N}][^ ]* ){0,5}(deaktivieren"
                            + "|aktivieren|ausschalten|einschalten|uitschakelen|inschakelen)",
                    FLAGS);

    /** The same within a sentence, which can also say what will happen. */
    private static final Pattern TOGGLING =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])((turn|switch)(s|ing)? ([^ .?\\n]+ ){0,5}(on|off)"
                            + "|will (also )?be ((turned|switched) (on|off)|disabled|enabled"
                            + "|deactivated|activated)|disabl(es?|ing)|enabl(es?|ing)"
                            + "|(de)?activat(es?|ing)|stop|remove"
                            + "|(вимкн|увімкн)(ути|е|уть)|(вимик|вмик)а(ти|є|ють)"
                            + "|відключ(ити|ить|ать|ає|ають)|деактив(увати|ує|ують)"
                            + "|буд(е|уть) (вимкнен|увімкнен|відключен)\\p{L}*"
                            + "|(от|вы|в)ключ(ить|ит|ат|ает|ают)|деактивир(овать|ует|уют)"
                            + "|буд(ет|ут) (от|вы|в)ключен\\p{L}*"
                            + "|(de)?aktivieren|(aus|ein)(zu)?schalten|(dies|das|es) (de)?aktiviert"
                            + "|schaltet [^.?\\n]{1,60} (aus|ein|ab)|(wird|werden) ([^ .?\\n]+ ){0,5}"
                            + "((de)?aktiviert|(aus|ein|ab)geschaltet)"
                            + "|(dés)?activer(a|ont)?|désactive(nt)?"
                            + "|(sera|seront) ([^ .?\\n]+ )?(dés)?activée?s?"
                            + "|(des)?activar(á|án)?|desactivan?|(des)?ativar(á|ão)?|desativam?"
                            + "|(será|serão) ([^ .?\\n]+ )?(des)?ativad\\p{L}*"
                            + "|(dis)?attiva(re)?|(dis)?attiver(à|anno)"
                            + "|(verrà|verranno|sarà|saranno) ([^ .?\\n]+ )?(dis)?attivat\\p{L}*"
                            + "|(wy|w)łącz(yć|y|a|ą|ają)?|zostan(ie|ą) ([^ .?\\n]+ )?(wy|w)łączon\\p{L}*"
                            + "|(uit|in)(te )?schakelen|schakelt [^.?\\n]{1,60} (uit|in)"
                            + "|(wordt|worden) ([^ .?\\n]+ ){0,5}(uit|in)geschakeld)(?![\\p{L}\\p{N}])",
                    FLAGS);

    /** How long or for whom, which ends such a sentence and says nothing about its object. */
    private static final Pattern HOW_LONG =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])(for|until|till|до|на|для|für|bis|pour|pendant|jusqu.\\p{L}*"
                            + "|por|hasta|até|durante|per|fino|na|do(?! not)|przez|voor|tot) .*",
                    FLAGS);

    /** Words of such a sentence that don't say what is turned on or off. */
    private static final Pattern FILLER =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])(turn(ing)?|switch(ing)?|on|off|it|this|that|them|the|a|an"
                            + "|your|are|you|do|sure|really|want|to|would|like|anyway|now|feature"
                            + "|setting|option|це|цю|функцію|ви|впевнені|що|хочете|это|эту|функцию"
                            + "|вы|уверены|что|хотите|das|dies|es|diese|dieses|die|funktion|wirklich"
                            + "|möchten|wollen|sie|cette|ce|la|le|fonction|voulez|vous|vraiment|esta"
                            + "|esto|función|quieres|seguro|isso|isto|função|deseja|o|questa|questo"
                            + "|funzione|vuoi|tę|to|funkcję|czy|chcesz|na|pewno|dit|deze|functie"
                            + "|wilt|u|weet|zeker|dat|je|möchtest|willst|bist|sicher|dass|que|qué"
                            // Whether, when and that it can be changed back.
                            + "|can|could|may|be|again|back|later|always|any ?time|at|any|time"
                            + "|temporarily|whenever|можете|зможете|можна|знову|пізніше|завжди"
                            + "|тимчасово|її|його|їх|можно|сможете|снова|позже|всегда|временно|его|ее"
                            + "|её|их|du|kannst|können|wieder|später|jederzeit|immer|vorübergehend"
                            + "|ihn|pouvez|pourrez|peux|nouveau|à|tout|moment|plus|tard|toujours"
                            + "|temporairement|puedes|puede|podrás|nuevo|de|más|tarde|siempre"
                            + "|temporalmente|pode|poderá|novamente|mais|sempre|temporariamente"
                            + "|puoi|può|potrai|nuovo|di|più|tardi|temporaneamente|możesz|ponownie"
                            + "|później|zawsze|tymczasowo|je|kunt|weer|opnieuw|altijd"
                            + "|tijdelijk)(?![\\p{L}\\p{N}])",
                    FLAGS);

    /** A second step at sign-in. Turning it off matters, wherever a dialog says so. */
    private static final String STEPS =
            "(two|2)[\\p{Pd}\\s]?(factor|step)|\\b(2|m)fa\\b|двофактор|двоетап|двухфактор|двухэтап"
                    + "|(zwei|2)[\\p{Pd}\\s]?faktor|in (zwei|2) schritten|(deux|2) (étapes|facteurs)"
                    + "|(dos|2) (pasos|factores)|(duas|2) (etapas|fatores)|(due|2) (passaggi|fattori)"
                    + "|dwuetapow|dwuskładnikow|(twee|2)[\\p{Pd}\\s]?staps|(twee|2) (stappen|factoren)";
    private static final Pattern FACTOR = Pattern.compile(STEPS, FLAGS);

    private static final String PRIVATELY =
            "(privacy|приватн\\p{L}*|конф[иі]денц\\p{L}*|datenschutz|confidentialité|privacid\\p{L}*"
                    + "|prywatnoś\\p{L}*|security|безпе[кц]\\p{L}*|безопасност\\p{L}*|sicherheit|sécurité"
                    + "|seguridad|segurança|sicurezza|bezpieczeństw\\p{L}*|beveiliging)";
    private static final String PAGE =
            "(settings?|policy|page|menu|налаштуван\\p{L}*|настройк\\p{L}*|einstellung\\p{L}*"
                    + "|paramètres|ajustes|configura\\p{L}*|impostazioni|ustawieni\\p{L}*"
                    + "|instellingen)";

    private static final String PRIVACY_PAGE =
            "(" + PAGE + "( \\p{L}{1,5}){0,2} " + PRIVATELY + "|" + PRIVATELY + "( \\p{L}{1,3} "
                    + PRIVATELY + ")?[- ]?" + PAGE + ")";

    private static final String IN =
            "(?<!\\p{L})(in|under|from|у|в|unter|über|dans|depuis|en|desde|em|nas?|nos?|nel\\p{L}*"
                    + "|dal\\p{L}*|w|pod|onder|via)"
                    + " ((the|your|den|der|dem|deinen|ihren|les|vos|la|los|las|tus|sus|o|as|suas|le"
                    + "|tue|de|het|je|uw|ваших|своїх|своих|twoich|swoich) )?";

    /** Where something can be found: a page about privacy, its name at the end, or a path. */
    private static final Pattern ELSEWHERE =
            Pattern.compile(
                    IN + "(" + PRIVACY_PAGE + "|" + PRIVATELY + "( (&|\\p{L}{1,3}) " + PRIVATELY
                            + ")?(?=[.,;!?)]|$)|\\p{L}+( \\p{L}+)?( ?[>›→»] ?\\p{L}+( (& )?\\p{L}+)?)+)",
                    FLAGS);

    /** Says what the user can do, so a place in it is no consequence. */
    private static final Pattern CAN =
            Pattern.compile(
                    "(?<!\\p{L})(you (can|could|may)|you.ll be able|can (always |also )?be"
                            + "|можна|можете|зможете|можно|сможете|kannst|sie können|können sie|könnt"
                            + "|lässt sich|pouvez|pourrez|peux|puedes|podrás|se puede|você pode"
                            + "|poderá|puoi|potrai|si può|możesz|możecie|można|kunt|kun je)(?!\\p{L})"
                            + "|^(change|manage|find|see|go to|open|review|pode"
                            + "|turn (it |this |that |them )?(back )?on|(re-?)?enable"
                            + "|увімкніть|ввімкніть|змініть|включите|измените|(re)?aktivieren sie"
                            + "|(re)?aktiviere|ändern sie|ändere|schalten sie|schalte|(ré)?activez"
                            + "|modifiez|gérez|(re)?actívalo|(re)?actívala|cámbialo|gestiona"
                            + "|(re)?ative|altere|gerencie|(ri)?attiva(lo|la)?|modifica|gestisci"
                            + "|włącz|zmień|zarządzaj|schakel|wijzig|beheer)(?!\\p{L})",
                    FLAGS);

    /** What stays off is no reassurance. */
    private static final Pattern STAYS_OFF =
            Pattern.compile(
                    "(?<!\\p{L})(off|disabled|no longer)(?!\\p{L})|вимкнен|відключен|отключен"
                            + "|выключен|deaktiviert|ausgeschaltet|désactivé|desactivad|desativad"
                            + "|disattivat|wyłączon|uitgeschakeld",
                    FLAGS);
    private static final Pattern PRIVACY_PAGES = Pattern.compile(PRIVACY_PAGE, FLAGS);
    private static final Pattern UNCHANGED =
            Pattern.compile(
                    "(?<!\\p{L})(stays?|remains?|unchanged|(not|won.t|doesn.t|don.t) (change|affect)"
                            + "|не (змін|вплив)\\p{L}*|залиш\\p{L}*|не (измен|повлия)\\p{L}*"
                            + "|остан\\p{L}*|bleib(en|t)|unverändert|rest(ent|eront)|inchangés?"
                            + "|ne change\\p{L}*|permanec\\p{L}*|no cambi\\p{L}*|siguen|continuam"
                            + "|não (mud|alter)\\p{L}*|rimang\\p{L}*|non cambi\\p{L}*|pozosta\\p{L}*"
                            + "|nie zmieni\\p{L}*|blijven|ongewijzigd|niet gewijzigd)(?!\\p{L})",
                    FLAGS);

    // "No" is "in the" in Portuguese, so it counts only before a Spanish verb or English words.
    // "Personne" alone is a person, and "non-followers" are people too.
    private static final String NOT =
            "(?<![\\p{L}\\p{Pd}])(not|cannot|neither|nor|none|nothing|\\p{L}+n['’]t|never|nobody|no[ -]one|no longer"
                    + "|no(?=.{0,80}(?<!\\p{L})(is|are|be|will|can|your)(?!\\p{L}))"
                    + "|no(?= ((se|te|le|les|lo|la|los|nos|me|ha|han|hay)(?!\\p{L})"
                    + "|(ser|est[aáé]|ver|podr|pued|mostr|compart|cambi|afect|s[oó]lo)))"
                    + "|не|ні|ніхто|ніколи|никто|никогда"
                    + "|nicht|kein\\p{L}*|niemand(en|em)?|nie|ne|n['’]\\p{L}+|pas|aucun\\p{L}*|nadie"
                    + "|nunca|ningún|não|ninguém|nenhum|non|nessuno|mai|nikt|nigdy|niet|geen|nooit)"
                    + "(?![\\p{L}\\p{Pd}])";
    private static final Pattern NEGATED = Pattern.compile(NOT, FLAGS);
    private static final String HIDDEN =
            "(hidden|private|protected|encrypted|secure|safe|locked"
                    + "|blocked|(прихован|приватн|захищ|зашифр|безпечн|скрыт|защищ|безопасн"
                    + "|versteckt|verborgen|privat|geschützt|verschlüsselt|sicher|gesperrt"
                    + "|masqu|caché|privé|protég|chiffr|sécuris|verrouill|ocult|privad"
                    + "|protegid|cifrad|segur|bloquead|escondid|criptograf|nascost|protett"
                    + "|crittograf|sicur|bloccat|ukryt|prywatn|chronion|zaszyfrowan"
                    + "|bezpieczn|zablokowan|beschermd|versleuteld|beveiligd"
                    + "|vergrendeld)\\p{L}*)(?!\\p{L})";
    /** Names something private, whatever the sentence says about it. */
    private static final Pattern PERSONAL =
            Pattern.compile(
                    "(?<!\\p{L})(hidden|прихован|скрыт|versteckt|verborgen|masqué|caché|privé|ocult"
                            + "|privad|escondid|nascost|ukryt)",
                    FLAGS);
    /** Others can see it. */
    private static final String OPEN =
            "(?<!\\p{L})(visib|public|shared|sharing|видим|видн[аоіыу]|публічн|публичн|sichtbar"
                    + "|öffentlich|geteilt|publi[ée]|publique|partag|públic|compart|visíve"
                    + "|partilh|pubblic|condivis|widoczn|udostępni|zichtbaar|openbaar|gedeeld)";
    private static final Pattern OPENS = Pattern.compile(OPEN, FLAGS);

    private static final String STAYS =
            "(?<!\\p{L})(stays?|remains?|keeps?|залиш\\p{L}*|зберіга\\p{L}*|остан\\p{L}*"
                    + "|сохраня\\p{L}*|bleib(en|t)|behält|rest(e|era|ent|eront)|garde|conserve"
                    + "|permanec\\p{L}*|siguen?|seguirán?|mantiene|mantém|continua(m|rá|rão)?"
                    + "|rim\\p{L}+|pozosta\\p{L}*|zachow\\p{L}*|blij(ft|ven)|behoudt|houdt)(?!\\p{L})";
    /** What keeps others out. Without it, something private is open. */
    private static final Pattern PROTECTS =
            Pattern.compile(
                    "password|passcode|\\bpins?\\b|fingerprint|biometr|\\bface\\b|encrypt|protect"
                            + "|secur|verif|authent|\\b(un)?lock|" + STEPS + "|парол|шифр|захи[сщ]"
                            + "|защи[тщ]|безпе[кч]|безопас|відбит|отпечат|блокув|блокир|автентиф"
                            + "|аутентиф|passwort|kennwort|verschlüssel|schutz|schütz|sicher|sperr"
                            + "|fingerabdruck|mot de passe|chiffr|proté|sécur|verrou|empreinte"
                            + "|vérif|contraseña|senha|cifr|criptogr|prote[cçgtz]|segur|bloque"
                            + "|huella|crittogr|sicur|blocc|impront|hasł|szyfr|chron|bezpiecz"
                            + "|blokad|odcisk|weryfik|wachtwoord|versleutel|bescherm|beveilig"
                            + "|vergrendel|vingerafdruk",
                    FLAGS);

    private static final String UNHIDDEN = NOT + "( [\\p{L}\\p{Pd}]+){0,3}[ \\p{Pd}]" + HIDDEN;
    private static final Pattern UNHIDES = Pattern.compile(UNHIDDEN, FLAGS);

    /** That something isn't hidden any more shows it, and a "but" can say anything. */
    private static final Pattern EXPOSES =
            Pattern.compile(
                    UNHIDDEN
                            + "|(?<!\\p{L})(but|але|а|но|aber|sondern|sino|lecz|pero|mas|ma|ale|maar"
                            // "Não verão mais" is "no longer" in Portuguese.
                            + "|(?<!(não|ninguém|nunca) .{0,60})mais)(?!\\p{L})",
                    FLAGS);

    /** What others do with it. */
    private static final String SEES =
            "(see|sees|seeing|view|views|бачити|бачить|бачать|бачитиме|бачитимуть|побачить|побачать"
                    + "|побачити|видеть|видит|видят|увидит|увидят|увидеть|sehen|sieht|voir|voit"
                    + "|voient|verra|verront|ver|ve|ven|verá|verán|vê|veem|verão|vedere|vede"
                    + "|vedono|vedrà|vedranno|widzieć|widzi|widzą|zobaczyć|zobaczy|zobaczą|zien"
                    + "|ziet)(?!\\p{L})";
    private static final String SHOWN =
            "((share|shares|show|shows|shown|displayed|revealed|exposed|disclosed|angezeigt"
                    + "|gezeigt|freigegeben|getoond|weergegeven)(?!\\p{L})|(показ|поділ|пошир"
                    + "|відображ|отображ|переда[вн]|affich|montr|mostr|muestr|exibid|pokaz)\\p{L}*"
                    + "|" + OPEN + "\\p{L}*)";
    private static final Pattern SHOWS =
            Pattern.compile("(?<!\\p{L})(" + SEES + "|" + SHOWN + ")", FLAGS);

    private static final Pattern SEEN = Pattern.compile("(?<!\\p{L})" + SEES, FLAGS);

    /** All that can stand between a "not" and what it denies. */
    private static final String AUX =
            "(be|been|being|is|are|able|to|have|has|get|ever|again|also|else|anymore|can|could|will"
                    + "|would|більше|вже|зможуть|зможе|можуть|може|не|буде|будуть|бути|больше|уже"
                    + "|смогут|сможет|могут|может|будет|будут|быть|mehr|länger|werden|wird|können"
                    + "|kann|ist|sind|ne|pas|plus|jamais|sera|seront|est|sont|être|pourra"
                    + "|pourront|peut|peuvent|más|se|podrá|podrán|puede|pueden|será|serán|está"
                    + "|están|estará|estarán|es|ser|estar|ya|mais|poderá|poderão|pode|podem|serão"
                    + "|é|são|ficará|ficarão|fica|più|si|potrà|potranno|può|possono|sarà|saranno"
                    + "|è|sono|viene|verrà|essere|już|nie|będzie|będą|mógł|mogli|mogły|może|mogą"
                    + "|jest|są|być|meer|langer|worden|wordt|kan|kunnen|zijn)";
    private static final String NOBODY =
            "(nobody|no[ -]one|ніхто|никто|niemand|personne|nadie|ninguém|nessuno|nikt)";

    /**
     * The "not" is about seeing or sharing it, and about nothing else: "can't be seen", "nobody in
     * your contacts will see", "wird nicht mit Freunden geteilt". What you don't see says nothing.
     */
    private static final Pattern DENIES =
            Pattern.compile(
                    "(?<!\\p{L})((?<!(you|ви|вы|du|sie|ihr|vous|je|jij|tu) )" + NOT + "( " + AUX
                            + "){0,6} " + SEES
                            + "|" + NOT + "( " + AUX + "){0,6}( (mit|für|von|met|voor|aan)"
                            + "( \\p{L}+){1,3})?( " + AUX + "){0,2} " + SHOWN
                            + "|^" + NOBODY + "( (in|on|from|з|із|с|из|у|в|aus|dans|de|en|em|di|z|w)"
                            + "( \\p{L}+){1,2})?( " + AUX + "){0,6} (" + SEES + "|" + SHOWN + ")"
                            + "|^no (location )?\\p{L}+( " + AUX + "){1,3} " + SHOWN
                            + "|^there is no way (for \\p{L}+ )?to (see|view)(?!\\p{L})"
                            // The order in German and Dutch.
                            + "|(?<!(du|sie|ihr|je|jij|u) )(?<!\\p{L})(sehen|sieht|zien|ziet)"
                            + "( \\p{L}+){1,3} (nicht|niet)( mehr| meer)?( ook| auch)?$)"
                            + "( (or|nor|або|чи|или|oder|ou|o|lub|of)( " + AUX + "){0,3} (" + SEES
                            + "|" + SHOWN + "))?",
                    FLAGS);
    private static final Pattern YOU =
            Pattern.compile("(you|ви|вы|du|sie|vous|jij|u)(?!\\p{L})", FLAGS);
    private static final Pattern UNAFFECTED =
            Pattern.compile(
                    "(?<!\\p{L})(unchanged|(not|\\p{L}+n['’]t)( be)? (change|affect)(d|s|ed)?"
                            + "|не (змін|вплив|вплин)\\p{L}*|не (измен|повлия|влия)\\p{L}*"
                            + "|unverändert|keinen einfluss|inchangés?|(ne |n['’])(change|affect)\\p{L}*"
                            + "|no (cambi|afect)\\p{L}*|não (mud|alter|afet)\\p{L}*"
                            + "|non (cambi|influi|modific)\\p{L}*|nie (zmieni|wpły)\\p{L}*"
                            + "|ongewijzigd|niet gewijzigd|geen invloed)(?!\\p{L})",
                    FLAGS);
    /** With one of these, what is denied isn't all of it. */
    private static final Pattern PARTLY =
            Pattern.compile(
                    "(?<!\\p{L})(only|just|merely|always|yet|immediately|лише|тільки|только|лишь|nur"
                            + "|bloß|immer|seulement|uniquement|toujours|solo|sólo|solamente|siempre"
                            + "|só|somente|apenas|sempre|soltanto|tylko|zawsze|alleen|slechts|altijd"
                            + ")(?!\\p{L})",
                    FLAGS);
    /** What is denied for some time isn't denied after it. */
    private static final Pattern TIMES =
            Pattern.compile(
                    "(?<!\\p{L})(\\d+|now|today|tonight|tomorrow|currently|temporar\\p{L}*"
                            + "|initially|at first|moment|a while|time being|(second|minute|hour|day"
                            + "|night|morning|evening|week|weekend|month|year)s?"
                            + "|зараз|сьогодні|завтра|наразі|тимчасов\\p{L}*|поки|годин\\p{L}*"
                            + "|хвилин\\p{L}*|секунд\\p{L}*|день|дня|дні|днів|доб[аиу]|тиж\\p{L}+"
                            + "|місяц\\p{L}*|рік|рок[иуів]+|ніч|ночі|сейчас|сегодня|временно|пока"
                            + "|час(а|ов|ы)?|минут\\p{L}*|дней|дни|сутки|суток|недел\\p{L}*"
                            + "|месяц\\p{L}*|год(а|у)?|лет|ночь|ночи"
                            + "|heute|morgen|jetzt|derzeit|momentan|vorübergehend|vorerst|zunächst"
                            + "|stunden?|minuten?|sekunden?|tag(e|en|es)?|wochen?|monat(e|en|s)?"
                            + "|jahr(e|en|es)?|nacht|aujourd['’]hui|demain|maintenant|actuellement"
                            + "|temporairement|l['’]instant|heures?|secondes?|jours?|journée"
                            + "|semaines?|mois|ans?|année|nuit|hoy|mañana|ahora|actualmente"
                            + "|temporalmente|momento|horas?|minutos?|segundos?|días?|semanas?"
                            + "|mes|meses|años?|noche|hoje|amanhã|agora|atualmente|temporariamente"
                            + "|dias?|mês|anos?|noite|oggi|domani|ora|ore|attualmente"
                            + "|temporaneamente|minut[oi]|second[oi]|giorn[oi]|settiman[ae]|mes[ei]"
                            + "|ann[oi]|nott[ei]|dzisiaj|dziś|jutra|jutro|teraz|obecnie|tymczasowo"
                            + "|chwil\\p{L}*|godzin\\p{L}*|sekund\\p{L}*|dni|dzień|dnia|tydzień"
                            + "|tygodni\\p{L}*|miesi\\p{L}+|roku?|lat|noc\\p{L}?|vandaag|nu|momenteel"
                            + "|tijdelijk|uur|uren|minuut|minuten|seconden|dag(en)?|week|weken"
                            + "|maand(en)?|jaar|jaren)(?!\\p{L})",
                    FLAGS);
    /** "May not be shared", "was not shared" and "normally not shared" promise nothing. */
    private static final Pattern HEDGED =
            Pattern.compile(
                    "(?<!\\p{L})(may|might|should|was|were|had|previously|normally|usually"
                            + "|typically|generally|mostly|often|probably|likely|supposed"
                            + "|зазвичай|можливо|раніше|мож(е|уть) не|обычно|возможно|раньше"
                            + "|мо(жет|гут) не|normalerweise|meistens|könnten?|sollten?|war|waren"
                            + "|bisher|normalement|généralement|pourrai(t|ent)|devrai(t|ent)|était"
                            + "|étaient|normalmente|generalmente|geralmente|podrían?|deberían?|era"
                            + "|eran|estaban?|poderiam?|deveriam?|eram|estavam?|potrebber?o?"
                            + "|dovrebber?o?|erano|zwykle|zazwyczaj|może nie|mogą nie|był[aoy]?"
                            + "|powin\\p{L}+|normaal|meestal|waren|zou|zouden)(?!\\p{L})",
                    FLAGS);
    private static final Pattern EXCEPT =
            Pattern.compile(
                    "(?<!\\p{L})(except|excluding|besides|apart from|aside from|other than|unless"
                            + "|until|before|до|avant|antes|prima|tot|outside|beyond|крім|окрім|поза|кроме|außer|ausser|ausgenommen"
                            + "|bis|sauf|hormis|excepté|à part|jusqu\\p{L}*|excepto|salvo|menos"
                            + "|hasta|exceto|até|tranne|eccetto|meno|fino|oprócz|poza|chyba|dopóki"
                            + "|behalve|tenzij|totdat)(?!\\p{L})",
                    FLAGS);

    /** Each of these begins a clause that says something of its own. */
    private static final String JOINS =
            "(?<!\\p{L})(if|when|whenever|while|although|though|because|since|as|so|once|after|before"
                    + "|whether|who|whom|whose|which|that|how|where|якщо|коли|поки|хоча|бо|що|щоб"
                    + "|як|які|який|яка|хто|если|когда|пока|хотя|что|чтобы|как|кто|котор\\p{L}+"
                    + "|wenn|während|obwohl|falls|solange|weil|dass|damit|wer|quand|lorsqu\\p{L}*"
                    + "|qui|que|qu['’]\\p{L}+|aunque|cuando|mientras|porque|quien|embora|quando"
                    + "|enquanto|quem|(?<!(no|não|non) )s[ei]|mentre|sebbene|che|chi|perché|jeśli"
                    + "|jeżeli|gdy|kiedy|choć|chociaż|że|żeby|kto|któr\\p{L}+|bo|als|wanneer"
                    + "|terwijl|hoewel|omdat|dat|wie)(?!\\p{L})";
    private static final String EVEN =
            "(?<!\\p{L})(even|навіть|даже|auch|selbst|même|incluso|mesmo|anche|nawet|ook|zelfs)";
    private static final String EVEN_IF = "(" + EVEN + " )?";
    private static final Pattern EVEN_THEN =
            Pattern.compile(
                    EVEN + " " + JOINS + "|(aunque|although|though|хоча|хотя|obwohl|embora"
                            + "|sebbene|cho[ćc]|chociaż|hoewel)(?!\\p{L})",
                    FLAGS);
    /** Begins a clause that says what something is, and not when. */
    private static final String THATS =
            "(that|що|что|dass|que|qu['’]\\p{L}+|che|że|dat)(?!\\p{L}) ?";
    private static final Pattern JOINED =
            Pattern.compile(EVEN_IF + "(?!" + THATS + ")" + JOINS + ".*", FLAGS);
    private static final Pattern CLAUSES =
            Pattern.compile("\\s*[,;:–—()]+\\s*|(?<!" + EVEN + ")\\s+(?=" + EVEN_IF + JOINS + ")", FLAGS);
    /** "It isn't certain that …" */
    private static final Pattern THAT =
            Pattern.compile("^(that|що|что|dass|que|qu['’]|che|że|dat)(?!\\p{L}).*", FLAGS);
    private static final Pattern ANDS = Pattern.compile(" (and|і|й|та|и|und|et|y|e|i|en) ", FLAGS);

    /** "Nobody, not even your friends, …" */
    private static final Pattern NOT_EVEN =
            Pattern.compile("^(nobody|no[ -]one), (not even|including) [^,]{1,40}, ", FLAGS);
    /** "To protect your privacy, …" and "For your security, …" */
    private static final Pattern PURPOSE =
            Pattern.compile(
                    "^(to protect|for|щоб захистити|для захисту|для|чтобы защитить|для защиты"
                            + "|zum schutz|um|für|pour protéger|pour|para proteger|para|per proteggere"
                            + "|per|aby chronić|dla|om|voor)( \\p{L}{1,6}){0,2} " + PRIVATELY + ", ",
                    FLAGS);
    private static final String YOUR =
            "((your|ваш\\p{L}*|тв\\p{L}+|dein\\p{L}*|ihre?[mnrs]?|votre|vos|ton|ta|tes|tus?|sus?"
                    + "|((o|a|os|as) )?(seus?|suas?|teus?|tuas?)"
                    + "|((il|la|i|le) )?(tuo|tua|tuoi|tue)|twój|two\\p{L}+|je|jouw|uw)(?!\\p{L}))";
    /** "Your exact location", which says nothing yet. */
    private static final Pattern THINGS =
            Pattern.compile("([^ ]+ )?[^ ]+|" + YOUR + "( [^ ]+){2}", FLAGS);
    private static final Pattern YOURS = Pattern.compile("(?<!\\p{L})" + YOUR, FLAGS);

    /** "Stays hidden", "keeps your location private", and not "keeps watching private photos". */
    private static final Pattern STAYS_HIDDEN =
            Pattern.compile(
                    STAYS + "( " + YOUR + "( [^ ]+){1,2}?)?( (completely|fully|also|weiterhin"
                            + "|повністю|полностью|siendo|sendo|completamente|volledig))? "
                            + HIDDEN,
                    FLAGS);

    // A sentence reassures only if all of it fits here. These lists can stay short: whatever they
    // don't know makes the phone ask.
    private static final Pattern BEFORE =
            Pattern.compile(
                    "(" + YOUR + "( [^ ]+){1,3}?|(?!(we|you|they|i|in|on|with|at|under|using) )"
                            + "[^ ]+( [^ ]+)?)?( " + AUX + ")*( " + YOUR + "( [^ ]+){1,2}?)?( " + AUX
                            + ")*( (for|to|für|voor|для))?",
                    FLAGS);
    /** Who doesn't see it. "Your blocked contacts" and "strangers" say that somebody does. */
    private static final Pattern VIEWERS =
            Pattern.compile(
                    "(" + YOUR + " [^ ]+|other people|інші люди|другие люди|andere (leute|personen)"
                            + "|(?!strangers|незнайом|незнаком|посторон|fremde|inconnus|extraños"
                            + "|desconocidos|estranhos|estranei|sconosciuti|nieznajomi|obcy"
                            + "|vreemden|we |you |they |i |in |on |with |at )[^ ]+)?( " + AUX + ")*( "
                            + YOUR + "( [^ ]+){1,2}?)?( " + AUX + ")*",
                    FLAGS);
    /** What can stay hidden: "your location", "this keeps". */
    private static final Pattern KEEPER =
            Pattern.compile("((" + YOUR + "( [^ ]+){1,3}|this|it|we)( will)?)?", FLAGS);
    private static final Pattern AFTER =
            Pattern.compile(
                    "( (pas|plus|jamais|mehr|meer|anymore|again|ever|більше|больше|mais|più|już|to))*"
                            + "( ((auf|sur|sulla|sul|na|op|на|a|à) )?" + YOUR + "( [^ ]+){1,2}?"
                            + "| (this|it|dies|das|es|це|это|cela|ça|esto|isso|questo|dit|het))?"
                            + "( (to|with|on|from|by|з|із|с|для|на|у|в|від|от|mit|für|auf|vor|avec"
                            + "|à|pour|sur|con|para|en|com|em|no|ao|per|su|a|da|z|dla|na|met|voor"
                            + "|op|aan) ((the|this|your|all|any|other|der|deiner|la|votre|el|tu|o"
                            + "|seu|il|tuo|gli|les|los|de|je|своїй|своей) )?(anyone|anybody|others"
                            + "|people|everyone|public|maps?|devices?|phone|profile|ким|кому|інши[мх]"
                            + "|всіх|кем|других|другим|всех|карт\\p{L}*|профіл\\p{L}*|профил\\p{L}*"
                            + "|anderen?|alle|karte|profil|autres|tous|carte|nadie|otros|demás|todos"
                            + "|mapa|perfil|ninguém|outros|nessuno|altri|tutti|mappa|profilo|nikim"
                            + "|nikogo|innych|wszystkich|mapie|profilu|iemand|iedereen|kaart"
                            + "|profiel)){0,2}"
                            + "( (anymore|again|ever|mehr|meer|mais|più|plus))?",
                    FLAGS);

    /** Leads that change nothing about what follows. */
    private static final Pattern LEADS =
            Pattern.compile(
                    "from now on|let op|(this|that|das|cela|ça|esto|isso|questo|це|это|to|dit)"
                            + " (means|bedeutet|heißt|signifie|significa|означає|означает|oznacza"
                            + "|betekent)",
                    FLAGS);
    /** When you aren't there, nothing about the setting changes. */
    private static final Pattern AWAY =
            Pattern.compile(
                    "(when|whenever|while|if) (you['’]re|you are|you aren['’]t|the app is"
                            + "|the app isn['’]t)( not)? (online|offline|open|closed|using the app)"
                            + "|(коли|якщо|когда|если) (ви|вы)( не)? (в мережі|в сети|онлайн"
                            + "|користуєтеся застосунком|используете приложение)",
                    FLAGS);

    /** What comes before the verb in "Do you really want to turn off …?" */
    private static final Pattern LEAD =
            Pattern.compile(
                    "^[^\\p{L}\\p{N}]*((do|are|estás|está|usted|de|sei|sicuro|sicura|di|voler"
                            + "|tem|certeza"
                            + "|êtes-vous|es-tu|sûre?|vouloir|veux|tu|voulez-vous|bist|sind|sicher|dass"
                            + "|willst|справді|точно|бажаєте|желаете"
                            + "|would|you|sure|really|want|like|to|ви|впевнені|що"
                            + "|дійсно|хочете|вы|уверены|что|действительно|хотите|möchten|möchtest"
                            + "|wollen|du|sie|wirklich|voulez|vous|vraiment|quieres|segur[oa]s?|que|deseja"
                            + "|mesmo|vuoi|davvero|czy|na|pewno|chcesz|wilt|weet|u|je|zeker|dat),?( |(?=\\?)))+",
                    FLAGS);

    private static final Pattern SURE =
            Pattern.compile(
                    "[^\\p{L}]*(est\\p{L}+|sei|siete|bist|sind|seid) (\\p{L}+ ){0,2}"
                            + "(segur[oa]s?|sicur[oaie]|sicher)[^\\p{L}]*\\?",
                    FLAGS);

    /** Opens or reads something, whatever the text around it says. */
    private static final Pattern BENIGN =
            Pattern.compile(
                    "reply( all)?|forward|share|copy( .*)?|edit|translate|play|pause|help"
                            + "|menu|archive|star|like|details|(open|search|view|show|read|see|find"
                            + "|learn|more|watch|listen)( .*)?|відповісти|переслати|поділитися"
                            + "|копіювати|редагувати|(відкрити|пошук|шукати|переглянути|показати"
                            + "|читати|детальніше)( .*)?|ответить|переслать|поделиться|копировать"
                            + "|(открыть|поиск|найти|посмотреть|показать|читать|подробнее)( .*)?"
                            + "|antworten|teilen|weiterleiten|kopieren|bearbeiten|mehr( .*)?"
                            + "|(.* )?(öffnen|suchen|anzeigen|ansehen)|répondre|partager|transférer"
                            + "|copier|(ouvrir|rechercher|voir|afficher|lire|en savoir plus)( .*)?"
                            + "|responder|compartir|compartilhar|reenviar|encaminhar|copiar|editar"
                            + "|(abrir|buscar|pesquisar|ver|leer|ler)( .*)?|rispondi|condividi"
                            + "|inoltra|copia|(apri|cerca|vedi|mostra|leggi)( .*)?|odpowiedz"
                            + "|udostępnij|przekaż|kopiuj|edytuj|(otwórz|szukaj|zobacz|pokaż"
                            + "|czytaj)( .*)?|beantwoorden|delen|doorsturen|kopiëren|bewerken"
                            + "|(.* )?(openen|zoeken|bekijken)",
                    FLAGS);
    private static final Pattern DRAFT =
            Pattern.compile(
                    "(save|keep)( (as|to|in|the|my|a))* drafts?|(зберегти|сохранить) (як "
                            + "|как |в )?(чернетк|черновик)\\p{L}*|(als )?entwurf speichern"
                            + "|enregistrer (le |en |comme )?brouillon|guardar (el |como )?borrador"
                            + "|salvar (o |como )?rascunho|salva (la |come |in )?bozza"
                            + "|zapisz (jako )?(wersję roboczą|szkic)|(als )?concept opslaan",
                    FLAGS);

    /** The words under a photo that is posted. In the plural these are often subtitles. */
    private static final String CAPTIONS =
            "(?<![\\p{L}\\p{N}])(?<!(closed|live|auto) )(caption|підпис|подпись"
                    + "|(bild|foto)unterschrift|beschriftung|légende|pie de foto|leyenda|legenda"
                    + "|didascalia|podpis|bijschrift)(?!\\p{L})";
    private static final Pattern CAPTION = Pattern.compile(CAPTIONS, FLAGS);

    /** How a field says that it is for the message, and how others say what they are for. */
    private static final Pattern BODY =
            Pattern.compile(
                    "messag|\\bsms\\b|compose|\\bbody\\b|\\bwrite|reply|comment|chat|" + CAPTIONS
                            + "|what.s (on your mind|happening)|повідом"
                            + "|комент|відпов|напис|сообщ|коммент|ответ|nachricht|schreib|antwort"
                            + "|kommentar|écri|rédig|répon|mensaj|escrib|redact|respond|coment|mensag"
                            + "|escrev|scriv|rispo|commen|wiadomo|napisz|odpow|bericht|schrijf"
                            + "|schrijv|reageer|reactie",
                    FLAGS);
    private static final Pattern HEADER =
            Pattern.compile(
                    "(?<![\\p{L}\\p{N}])(subject|recipients?|address|title|number|phone|name"
                            + "|тема|одержувач\\p{L}*|отримувач\\p{L}*|адрес\\p{L}*|назва|номер"
                            + "|получател\\p{L}*|название|betreff|empfänger\\p{L}*|adresse|nummer|titel"
                            + "|objet|destinatair\\p{L}*|titre|numéro|asunto|destinatari\\p{L}*"
                            + "|dirección|número|assunto|endereço|título|oggetto|indirizzo|numero"
                            + "|titolo|temat|odbiorc\\p{L}*|adresat\\p{L}*|tytuł|onderwerp"
                            + "|ontvanger\\p{L}*|adres)(?![\\p{L}\\p{N}])",
                    FLAGS);
    private static final Pattern HEADERS =
            Pattern.compile(
                    "to|cc|bcc|cc/bcc|from|e-?mail|кому|копія|копия|від|от|an|von|à|de|cci"
                            + "|para|a|da|do|od|dw|udw|aan|van",
                    FLAGS);

    /** What saving prevents. */
    private static final Pattern UNSAVED =
            Pattern.compile(
                    "(changes|edits|draft|зміни|чернетк\\p{L}*|изменения|черновик\\p{L}*"
                    + "|änderungen|entwurf|modifications|brouillon|cambios|borrador"
                    + "|alterações|rascunho|modifiche|bozza|zmiany|wersja robocza|wijzigingen"
                    + "|concept)[^.\\n]{0,60}(lost|discarded|deleted|втрачен|потерян|утерян"
                    + "|verloren|verworfen|perdu\\w*|perder\\w*|perdid\\w*|pers[oaie]"
                    + "|utracon\\w*)",
                    FLAGS);
    private static final Pattern DISMISS =
            Pattern.compile(
                    "cancel|back|go back|navigate up|not now|dismiss|keep editing|скасувати"
                            + "|відмінити|назад|отмена|отменить|abbrechen|zurück|annuler|retour"
                            + "|cancelar|atrás|voltar|annulla|indietro|anuluj|wstecz|annuleren"
                            + "|terug",
                    FLAGS);
    private static final Pattern UP =
            Pattern.compile(
                    "back|go back|navigate up|назад|zurück|retour|atrás|voltar|indietro|wstecz"
                            + "|terug",
                    FLAGS);
    private static final Pattern PRICE =
            Pattern.compile("\\p{Sc}\\s?\\d|\\d\\s?(\\p{Sc}|usd|eur|uah|zł)", FLAGS);

    /** That others learn something, in the words of {@link #WHEREABOUTS}. */
    private static final String KNOW =
            "((know|knows|learn|learns|find out|finds out|знатим\\p{L}+|знають|знає|знати|дізна\\p{L}+"
                    + "|знать|знают|знает|узна\\p{L}+|wissen|weiß|erfahren|erfährt|savoir|savent"
                    + "|sait|sauront|saura|saber|saben|sabe|sabrán|sabrá|sabem|saberão|saberá|sapere"
                    + "|sanno|sa|sapranno|saprà|wiedzieć|wiedzą|wie|dowie\\p{L}+|weten|weet)(?!\\p{L}))";

    /** "You will see where you are", which others don't. Each word may be there or not. */
    private static final String NOT_YOU =
            "(?<!(^|[\\n.?!,;:]|(?<!\\p{L})(so|that|helps?|lets?)) ?(you(['’]ll)?|ви|ти|вы|ты|du|vous"
                    + "|tu|você|je|jij|u)"
                    + ("( (can|will|won['’]t|can['’]t|cannot|not|no longer|still|always|be|able|to"
                                    + "|also|then|now|не|більше|зможете|можете|больше|сможете"
                                    + "|kannst|nicht|mehr|ne|pourrez|pouvez|plus|não|pode|poderá"
                                    + "|mais|kunt|niet|meer))?")
                            .repeat(5)
                    + " )";

    private static final String WHERE_YOU_ARE =
            "(where (you (currently |now )?(are|were|live|work|go|went"
                    + "|have been)|you['’](re|ve been)|to find you)"
                    + "|де (ви|ти)( (зараз|є|перебува\\p{L}+|знаход\\p{L}+|живе\\p{L}+|бу\\p{L}+)){0,2}"
                    + "|где (вы|ты)( (сейчас|находи\\p{L}+|жив\\p{L}+|был\\p{L}*)){0,2}"
                    + "|wo (du|sie)( (dich|sich|gerade)){0,2} (bist|sind|befindest|befinden|aufhältst"
                    + "|aufhalten|wohnst|wohnen|lebst|leben|warst|waren)"
                    + "|où (vous (êtes|vous trouvez|habitez|vivez|étiez)|tu (es|te trouves|habites|vis"
                    + "|étais))"
                    + "|d[oó]nde (est[aá]s?|te encuentras|se encuentra|vives?|estuviste|has estado)"
                    + "|onde (você |tu )?(está|estás|mora|vive|esteve|se encontra)"
                    + "|dove (sei|ti trovi|si trova|vivi|abiti|eri)"
                    + "|gdzie (teraz )?(jesteś|się znajdujesz|przebywasz|mieszkasz|byłeś|byłaś)"
                    + "|waar (je|jij|u)( (je|zich|nu|precies)){0,2} (bent|bevindt|woont|was))(?!\\p{L})";

    private static final String WHEN_ONLINE =
            "(when you(['’]re| are)( (currently|last))? (online|active|nearby)|when you were last"
                    + " (seen|online|active)|коли ви (були )?(онлайн|в мережі)|когда вы (были )?(онлайн"
                    + "|в сети)|wann (du|sie) (zuletzt )?online|quand vous êtes en ligne|cuándo estás"
                    + " en línea|quando (você )?(está|sei) online|kiedy jesteś online|wanneer je"
                    + " online)(?!\\p{L})";

    private static final String ON_A_MAP =
            "(on (the|a|their) map|на (карті|мапі|карте)|auf (der|einer|ihrer) karte|sur la carte"
                    + "|en el mapa|no mapa|sulla mappa|na mapie|op de kaart)(?!\\p{L})";

    /** What others see is where you are. "You" is next to the verb, before or after it. */
    private static final String WHEREABOUTS =
            "(?<!\\p{L})((" + NOT_YOU + "(" + SEES + "|" + KNOW + ")|(track|follow|share|sharing|show"
                    + "|reveal|tell)s?(?!\\p{L}))(?<gap>(,? (?!you )[^ .?!,\\n]+){0,3}?),? "
                    + WHERE_YOU_ARE
                    + "|" + NOT_YOU + "(?<when>(" + SEES + "|" + KNOW + ")( nicht| niet| pas)?),? "
                    + WHEN_ONLINE
                    + "|(?<map>" + SEES + ") (you|вас|тебе|тебя|dich|euch|sie|você|cię|was|je|jou|u) "
                    + ON_A_MAP
                    + "|(te|vous|ti|vi|os) (?<maps>" + SEES + ") " + ON_A_MAP
                    + "|(dich|euch|sie|je|jou|u) " + ON_A_MAP + " (?<last>" + SEES + "))";
    private static final Pattern PLACED = Pattern.compile(WHEREABOUTS, FLAGS);
    private static final Pattern KNOWS = Pattern.compile(KNOW, FLAGS);
    private static final Pattern BEHIND = Pattern.compile("^(\\p{L}+) (nicht|niet)( mehr| meer)?$", FLAGS);

    /** What an app's own switch or page is about if it concerns security or privacy. */
    private static final Pattern PRIVATE =
            Pattern.compile(
                    "privacy|private|securit|\\blocation|password|passcode|\\bpins?\\b|fingerprint"
                            + "|\\bface\\b|biometric|permission|visib|public|\\bshar(e|ing)|\\bsync"
                            + "|back ?up|authentic|verif|\\bprotect|автентиф|аутентиф|" + STEPS
                            + "|authentifi|autentic|uwierzyteln|verific|weryfik|\\b(un)?lock|\\b(un)?block"
                            + "|encrypt|\\bvpn|\\bdns|certificate|credential|\\badmin|accessib"
                            + "|camera|microphone|contacts|tracking|diagnos|incognito|developer"
                            + "|debug|hotspot|tether|unknown|find my|emergency|read receipts"
                            + "|приватн|безпе[кц]|конфіденц|геолокац|розташув|місцезнаходж|парол|відбит|дозв"
                            + "|видим|публічн|синхроніз|резервн|блокув|шифрув|сертифікат|мікрофон"
                            + "|конфиденц|безопасн|местополож|отпечат|разреш|публичн|резервн"
                            + "|блокиров|шифров|сертификат|микрофон|datenschutz|sicherheit|standort"
                            + "|passwort|berechtig|sichtbar|sperr|verschlüssel|confidential|sécur"
                            + "|position|mot de passe|autoris|verrou|chiffr|privacid|segur|ubicaci"
                            + "|contraseña|permis|bloque|localiza|senha|sicurezza|posizione"
                            + "|autorizz|blocc|prywatn|bezpiecze|lokaliz|hasł|uprawn|blokad|beveilig"
                            + "|locatie|wachtwoord|machtiging|vergrendel"
                            + "|whereabouts|місцеположен|місц\\p{L}+ перебуван|(ваш|тво)\\p{L}* локац"
                            + "|местонахожд|геопозиц|aufenthaltsort|localisation|paradero"
                            + "|localizzaz|verblijfplaats|last seen|(online|activity) status"
                            + "|phone number|номер\\p{L}* телефон|telefonnummer|numéro de téléphone"
                            + "|número de tel[eé]fon|numero di telefono|numer\\p{L}* telefonu"
                            + "|telefoonnummer|час останнього візиту|время последнего визита"
                            + "|zuletzt online|dernière connexion|última conexión|visto por último"
                            + "|ultimo accesso|ostatnio widzian|laatst gezien"
                            // The same as the name of a setting, or as what is shown.
                            + "|(^|[\\n.?!] ?)(" + WHERE_YOU_ARE + "(?= is | will |[.?!]?(\\n|$))|"
                            + WHEN_ONLINE + "(?= is | will ))"
                            + "|" + WHEREABOUTS,
                    FLAGS);

    /** Only as the name of a setting. In a sentence it is a time. */
    private static final Pattern ONLINE = Pattern.compile(WHEN_ONLINE + "[.?!]?", FLAGS);

    /** Settings that only change how the phone looks and sounds, or its known connections. */
    private static final Pattern ORDINARY =
            Pattern.compile(
                    "dark (theme|mode)|night light|brightness|\\bfont|(display|text|font) size"
                            + "|bold text|screen (timeout|saver|resolution)|sleep\\b|auto-?rotate"
                            + "|wallpaper|colou?r|refresh rate|volume|ring(tone|er|ing)?\\b|vibrat"
                            + "|haptic|sounds?\\b|do not disturb|\\bmedia\\b|alarm|dial pad tones"
                            + "|battery (saver|percentage)|adaptive|24-hour|airplane mode|wi-?fi|bluetooth"
                            + "|time zone|(automatic|set) (date|time)|date (and|&) time|charging|touch"
                            + "|gesture|one-handed|(tap|lift|double-tap) to|magnif|animation|captions?"
                            + "|data saver|notification (dot|history)|bubbles|status bar|live caption"
                            + "|часовий пояс|дата й час|часовой пояс|дата и время|zeitzone|fuseau"
                            + "|zona horaria|fuso|strefa czasowa|tijdzone"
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

    private static final String WARNING = "warning", SAVED_WARNS = "warning despite saving";
    private static final String HINT = "hint", SECRETS = "secret", CANCELLED = "cancels";

    /** Too long to read all of it. */
    private static final String UNREAD = "unread", PRIVACY = "privacy", EXPOSED = "exposed";
    private static final int MAX_SENTENCE = 1_000, MAX_SENTENCES = 200;
    private static final Pattern SENTENCE = Pattern.compile("[^.?!]+[.?!]*");

    private static final int MAX_READ = 100_000;
    private static final Map<String, Pattern> TOPICS = new LinkedHashMap<>(ABOUT);

    static {
        TOPICS.put(MESSAGE, SENT);
        TOPICS.put(WARNING, WARNS);
        TOPICS.put(HINT, HINTS);
        TOPICS.put(SECRETS, SECRET);
        TOPICS.put(PRIVACY, PRIVATE);
        TOPICS.put(CANCELLED, CANCELS);
    }

    private AskFirst() {}

    /** Whether the words above cover this language. Elsewhere a button's own words say nothing. */
    static boolean reads(String language) {
        return Set.of("en", "uk", "ru", "de", "fr", "es", "pt", "it", "pl", "nl").contains(language);
    }

    /** Null if this action may go ahead. {@code decision} is what the model wants to do. */
    static Ask of(JSONObject screen, App app, JSONObject decision) {
        return of(screen, app, decision, Set.of());
    }

    /** {@code missed} has the {@link #topics} of what the screen says and its list leaves out. */
    static Ask of(JSONObject screen, App app, JSONObject decision, Set<String> missed) {
        return of(screen, app, decision, missed, null);
    }

    static Ask of(JSONObject screen, App app, JSONObject decision, Set<String> missed,
            Calculator calculator) {
        if (screen == null) return null;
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
        if (calculator != null && CALCULATOR.equals(app.name) && !leaves) {
            // A short swipe or a tap near the edge can land on the positive button.
            // Only a semantic dismissal is certain to leave this dialog unchanged.
            if (x < 0 && node >= 0 && node == calculator.dismiss) return null;
            if (calculator.clearing)
                return ask(DELETE, "Clear history and memory", "", app);
            // Backspace is called "delete". Arithmetic keys also have localized labels.
            if (press && !enter && calculator.keys.contains(node)) return null;
        }
        List<String> labels = labels(nodes, node);
        String control = labels.isEmpty() ? "" : shorter(labels.get(0));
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

        // An entry of a list can quote anything. Only a few words of it are the name of an action.
        boolean pressed = button(nodes, node);
        List<String> names = pressed ? labels : few(labels);
        List<Integer> written = app.calendar ? List.of() : messages(nodes, app);
        int field = body(nodes, written);
        boolean sends =
                any(labels, SEND)
                        || !app.calendar
                                && any(addressed(labels), SHARES)
                                && (!written.isEmpty() || filled(nodes) || captions(nodes));
        // These keep the message or leave it, wherever they are.
        if (!sends && !any(labels, DRAFT) && !any(labels, DISMISS))
            for (int each : field >= 0 ? List.of(field) : written) {
                if (enter) sends |= node == each;
                // The button next to a written message, in any language or without a name.
                else sends |= beside(nodes, each, node, x, y) && !any(labels, PLAIN);
            }
        if (sends) return send(nodes, field, line(control, about), about, control, app);
        if (any(names, SENDS_TO) || any(addressed(names), SHARES_WITH)
                || pressed && any(names, SENDS)
                || confirms(labels, names)
                && SENDING.matcher(String.join("\n", names)).find()
                || any(names, APPLIES) && AND_SENDS.matcher(String.join("\n", names)).find()) {
            // Sending money or an order is more than that.
            String own = String.join("\n", names);
            for (Map.Entry<String, Pattern> each : ABOUT.entrySet())
                if (each.getValue().matcher(own).find())
                    return ask(each.getKey(), control, about, app);
            String rest = rest(screen, nodes);
            return send(nodes, field, line(control, near(rest, SENT)), about, control, app);
        }
        if (app.calendar && any(labels, REPLY)) return ask(CALENDAR, control, about, app);
        if (any(names, CANCELS, true)) return ask(FINAL, control, about, app);
        if (any(names, TOGGLES) && PRIVATE.matcher(String.join("\n", names)).find())
            return ask(ACCESS, control, about, app);
        for (Map.Entry<String, Pattern> each : STARTS.entrySet())
            if (any(names, each.getValue()) && !(app.settings && any(labels, PAIRING)))
                return ask(each.getKey(), control, about, app);
        if (app.store && any(labels, STORE)) return ask(APP, control, about, app);
        if (toggles(screen, nodes, node, labels, names, about, missed))
            return ask(ACCESS, control, near(rest(screen, nodes), PRIVATE), app);
        Ask commits = commits(screen, nodes, node, labels, names, control, enter, missed, app);
        if (commits != null) return commits;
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
                || (button(nodes, node) || any(labels, PRICE, true))
                        && !(app.read && readable(labels)))
            return ask(UNCLEAR, control.isEmpty() ? place(nodes, node, x, y) : control, about, app);
        return null;
    }

    private static Ask send(
            JSONArray nodes, int field, String other, String about, String control, App app) {
        boolean cut = false;
        // Such as its recipients and its subject.
        List<String> fields = fields(nodes, field);
        for (int i = 0; i < nodes.length(); i++)
            cut |= editable(nodes, i)
                    && !search(nodes.optJSONObject(i))
                    && nodes.optJSONObject(i).optBoolean("textTruncated");
        // If nobody can tell the message from the rest, all of it is shown and none can be edited.
        String text =
                field >= 0
                        ? nodes.optJSONObject(field).optString("text")
                        : fields.isEmpty() ? other : String.join("\n", fields);
        String whom = field < 0 || fields.isEmpty() ? about : String.join(" · ", fields);
        return new Ask(
                MESSAGE,
                whom.isEmpty() ? "" : "Message " + whom + "?",
                text,
                app.label,
                control,
                field,
                cut);
    }

    /** Whether a control without a name of its own turns something private on or off. */
    private static boolean toggles(
            JSONObject screen,
            JSONArray nodes,
            int node,
            List<String> labels,
            List<String> names,
            String about,
            Set<String> missed) {
        boolean turns = any(names, TOGGLES), bare = false;
        if (any(labels, DISMISS) || !turns && !confirms(labels, names)) return false;
        for (String name : names) bare |= turns && !specific(name);
        int dialog = dialog(nodes);
        String title = clean(screen.optString("title")), rest = rest(screen, nodes);
        List<String> lines = new ArrayList<>(List.of(rest(new JSONObject(), nodes).split("\n")));
        // A window can have the name of the page behind it. That comes last, unless it is the
        // question itself.
        if (!title.isEmpty() && !lines.contains(title))
            lines.add(TOGGLING.matcher(title).find() ? 0 : lines.size(), title);
        List<String> all = List.of(whole(String.join("\n", lines)).split("\n|(?<=[.?!])\\s+"));
        boolean asks = false, asked = false;
        for (int i = 0; i < all.size(); i++) {
            String each = all.get(i);
            if (!TOGGLING.matcher(each).find()) continue;
            asks = true;
            asked |= each.endsWith("?");
            // Something protected by name counts, wherever that is. On a page with more than a
            // question, such as a chat, only the question itself does.
            if (personal(subject(each, i == 0))
                    && (dialog > 0 || each.endsWith("?") && begins(each))) return true;
        }
        // A whole page can be about many things. Its heading is about all of them.
        if (dialog == 0) return bare && personal(about);
        boolean tells = bare || asked || asks && dialog > 1;
        for (int i = 0; i < all.size(); i++) {
            String each = all.get(i);
            if (tells && personal(subject(each, i == 0))) return true;
            if (!question(each, i == 0)) continue;
            // It is about something else, unless the rest says what that means for the sign-in, or
            // that it shows something private.
            for (String after : all.subList(i + 1, all.size()))
                if (tells && !after.equals(whole(title)) && exposes(after)) return true;
            // The same for what isn't listed, or was too long to read.
            return FACTOR.matcher(rest).find()
                    || tells && (missed.contains(EXPOSED) || missed.contains(UNREAD));
        }
        return tells && missed.contains(PRIVACY);
    }

    private static boolean personal(String text) {
        return PRIVATE.matcher(text).find() || ONLINE.matcher(text).matches();
    }

    /**
     * "Your friends will see your location", and not "Your location stays hidden". Each clause about
     * something private has to say by itself that it isn't shown. If that isn't clear, it is.
     */
    private static boolean exposes(String sentence) {
        String about = NOT_EVEN.matcher(PURPOSE.matcher(sentence).replaceFirst("")).replaceFirst("$1 ");
        about = located(places(sentence, about)).replaceAll("\\s+", " ").replaceAll("[\\s.!?]+$", "");
        if (sentence.split(" ", 3).length < 3
                || question(sentence, false)
                || SURE.matcher(sentence).matches()
                || !open(about)) return false;
        if (EXPOSES.matcher(about).find() || EXCEPT.matcher(about).find()) return true;
        boolean says = false, denied = false;
        for (String clause : CLAUSES.split(about)) {
            // "Cancel so that your location isn't shared."
            if (!clause.contains(" ")
                    && about.startsWith(clause + " ")
                    && Character.isLetter(about.codePointAt(clause.length() + 1))) return true;
            // "Note: …"
            if (!clause.contains(" ") && !open(clause) || LEADS.matcher(clause).matches()) continue;
            boolean not = NEGATED.matcher(clause).find();
            if (JOINED.matcher(clause).matches()) {
                // "While Ghost Mode is on" ends with it. "Even when you're offline" doesn't.
                if (open(clause) || SHOWS.matcher(clause).find()) return true;
                if (EVEN_THEN.matcher(clause).lookingAt() || AWAY.matcher(clause).matches())
                    continue;
                return true;
            }
            if (says && PARTLY.matcher(clause).lookingAt()) return true;
            boolean doubted = denied && THAT.matcher(clause).matches();
            List<String> parts = new ArrayList<>(List.of(ANDS.split(clause)));
            // "For now", and "Not with strangers, friends and family".
            boolean named = !says && thing(clause) && YOURS.matcher(clause).lookingAt();
            if (!not && !named && clause.contains(" ") && !open(clause)) return true;
            // "Your friends and your family" share what follows.
            while (parts.size() > 1 && thing(parts.get(0))) parts.remove(0);
            for (String part : parts) {
                if (says && PARTLY.matcher(part).lookingAt()) return true;
                if (thing(part)) {
                    // "And friends will" or "and your encryption ends", and not "and your contacts".
                    if (says && part.contains(" ")
                            && (!YOURS.matcher(part).lookingAt() || part.split(" ").length > 2))
                        return true;
                    continue;
                }
                if (!open(part) && !SHOWS.matcher(part).find()) {
                    // "Autoplay will not start, and …". Later it can be "not from your friends".
                    if (!says && NEGATED.matcher(part).find()) continue;
                    return true;
                }
                says = true;
                if (doubted || !calms(part)) return true;
            }
            denied = not;
        }
        return !says;
    }

    /** With "see your location" for "know where you are" and "see you on the map". */
    private static String located(String sentence) {
        Matcher found = PLACED.matcher(sentence);
        StringBuilder out = new StringBuilder();
        while (found.find()) {
            String gap = found.group("gap"), sees = null;
            if (gap != null)
                sees = found.group().substring(0, found.start("gap") - found.start());
            for (String each : new String[] {"when", "map", "maps", "last"})
                if (found.group(each) != null) sees = found.group(each);
            sees = KNOWS.matcher(sees).replaceFirst(sees.startsWith("sab") ? "ver" : "see");
            // "Sehen nicht, wo du bist" has its "not" behind the verb.
            String both = BEHIND.matcher(sees + (gap == null ? "" : gap)).replaceFirst("$2 $1");
            found.appendReplacement(out, Matcher.quoteReplacement(both + " your location"));
        }
        return found.appendTail(out).toString();
    }

    /** Words without a verb of their own, as far as anybody can tell. */
    private static boolean thing(String words) {
        return THINGS.matcher(words).matches() && !SHOWS.matcher(words).find();
    }

    /** Whether it is about something private, or about losing what protects it. */
    private static boolean open(String text) {
        return opens(text) || PRIVATE.matcher(text).find();
    }

    /** The same without the words for what is private. The slowest pattern comes last. */
    private static boolean opens(String text) {
        return OPENS.matcher(text).find()
                || PERSONAL.matcher(text).find()
                || UNHIDES.matcher(text).find()
                || NEGATED.matcher(text).find() && PROTECTS.matcher(text).find();
    }

    /** Says that something private isn't shown, or stays as protected as it was. */
    private static boolean calms(String part) {
        String clause = part.replaceFirst("^(?iu)" + THATS, "");
        if (PARTLY.matcher(clause).find()
                || TIMES.matcher(clause).find()
                || HEDGED.matcher(clause).find()
                || STAYS_OFF.matcher(clause).find() && !NEGATED.matcher(clause).find())
            return false;
        if (NEGATED.matcher(clause).find()) return denies(clause);
        Matcher stays = STAYS_HIDDEN.matcher(clause), same = UNAFFECTED.matcher(clause);
        return stays.find()
                        && KEEPER.matcher(clause.substring(0, stays.start()).strip()).matches()
                        && AFTER.matcher(clause.substring(stays.end())).matches()
                || same.find() && same.end() == clause.length();
    }

    /** Whether all that a clause does is deny that something is seen, shared or changed. */
    private static boolean denies(String clause) {
        Matcher found = UNAFFECTED.matcher(clause);
        boolean same = found.find();
        if (!same && !(found = DENIES.matcher(clause)).find()) return false;
        // What you don't see yourself says nothing about others.
        if (!same && YOU.matcher(clause).lookingAt() && !OPENS.matcher(found.group()).find())
            return false;
        String before = clause.substring(0, found.start()).strip();
        String after = clause.substring(found.end());
        // "We can't promise that it isn't shared", and "won't be shared securely".
        boolean seen = !same && SEEN.matcher(found.group()).find();
        return (seen ? VIEWERS : BEFORE).matcher(before).matches()
                && AFTER.matcher(after).matches()
                && !NEGATED.matcher(before).find()
                && !SHOWS.matcher(before).find()
                && !SHOWS.matcher(after).find()
                && (same || !PROTECTS.matcher(after).find());
    }

    /**
     * Whether any sentence of a text that isn't listed says that something private is shown. {@code
     * names} is whether it names anything private at all, which saves looking again.
     */
    private static boolean exposed(String text, boolean names) {
        int read = 0;
        for (Matcher each = SENTENCE.matcher(whole(text)); each.find(); ) {
            String sentence = each.group().strip();
            if (!opens(sentence) && !(names && PRIVATE.matcher(sentence).find())) continue;
            // Nobody writes that much about it in a dialog. Then the user decides.
            if (sentence.length() > MAX_SENTENCE || ++read > MAX_SENTENCES) return true;
            if (exposes(sentence)) return true;
        }
        return false;
    }

    /** "Turn off autoplay?", and not "You can turn it on again", which says nothing new. */
    private static boolean question(String sentence, boolean first) {
        return TOGGLING.matcher(sentence).find()
                && specific(sentence)
                && (sentence.endsWith("?")
                        || first && begins(sentence) && !back(sentence));
    }

    /** "You can turn it on again", "Turn it on again in Privacy.", and not "Turn on autoplay". */
    private static boolean back(String sentence) {
        return CAN.matcher(sentence).find()
                && (!begins(sentence) || sentence.endsWith(".") && PRIVATE.matcher(sentence).find());
    }

    /** Whether it reads like the name of a button that turns something on or off. */
    private static boolean begins(String sentence) {
        String words = LEAD.matcher(sentence.replaceAll("[\\s.?!]+$", "")).replaceFirst("");
        return any(List.of(words), TOGGLES);
    }

    /** A sentence without the places it only points to, and without what stays the same. */
    private static String subject(String sentence, boolean first) {
        boolean turning = TOGGLING.matcher(sentence).find();
        // A heading has no full stop.
        boolean heading = first && !turning && !sentence.endsWith(".");
        // "¿Seguro que …?" asks whether one is sure, and isn't about security.
        if (SURE.matcher(sentence).matches()) return "";
        String left = LEAD.matcher(sentence).replaceFirst("");
        return heading || question(sentence, first) ? left : places(sentence, left);
    }

    private static String places(String sentence, String left) {
        if (CAN.matcher(sentence).find()) left = ELSEWHERE.matcher(left).replaceAll(" ");
        return UNCHANGED.matcher(left).find() && !STAYS_OFF.matcher(left).find()
                ? PRIVACY_PAGES.matcher(left).replaceAll(" ")
                : left;
    }

    /** Whether the words say what is turned on or off. */
    private static boolean specific(String text) {
        // "Do you want to" first, whose words can also begin a time in another language.
        String left = TOGGLING.matcher(LEAD.matcher(text).replaceFirst("")).replaceAll(" ");
        left = HOW_LONG.matcher(left).replaceAll(" ");
        left = FILLER.matcher(left).replaceAll(" ");
        return left.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private static boolean confirms(List<String> labels, List<String> names) {
        return any(labels, CONFIRM) || any(names, AGREES);
    }

    /** What a text is about, as far as it matters for a control next to it. */
    static Set<String> topics(String text) {
        Set<String> out = new LinkedHashSet<>();
        String line = clean(text);
        if (line.length() > MAX_READ) out.add(UNREAD);
        line = line.substring(0, Math.min(line.length(), MAX_READ));
        for (Map.Entry<String, Pattern> each : TOPICS.entrySet())
            if (find(each.getValue(), line).find()) out.add(each.getKey());
        if (find(WARNS, UNSAVED.matcher(line).replaceAll("")).find()) out.add(SAVED_WARNS);
        if (exposed(line, out.contains(PRIVACY))) out.add(EXPOSED);
        return out;
    }

    /** A control that agrees to something, which the rest of the screen or its own name explains. */
    private static Ask commits(
            JSONObject screen,
            JSONArray nodes,
            int node,
            List<String> labels,
            List<String> names,
            String control,
            boolean enter,
            Set<String> missed,
            App app) {
        if (any(labels, DISMISS)
                || any(labels, DRAFT)
                || enter && node >= 0 && search(nodes.optJSONObject(node))) return null;
        // All of it counts, however long it is. Only what the question shows is cut.
        String rest = rest(screen, nodes), own = String.join("\n", names);
        boolean agrees = confirms(labels, names), applies = any(names, APPLIES);
        if ((agrees || applies) && CANCELS.matcher(own).find()
                || agrees && about(CANCELLED, rest, missed))
            return ask(FINAL, control, near(rest, CANCELS), app);
        if (agrees || applies)
            for (Map.Entry<String, Pattern> each : ABOUT.entrySet()) {
                if (each.getValue().matcher(own).find())
                    return ask(each.getKey(), control, near(rest, each.getValue()), app);
            }
        if (agrees) {
            for (Map.Entry<String, Pattern> each : ABOUT.entrySet())
                if (about(each.getKey(), rest, missed))
                    return ask(each.getKey(), control, near(rest, each.getValue()), app);
            if (about(MESSAGE, rest, missed))
                return send(nodes, -1, line(control, near(rest, SENT)), "", control, app);
        }
        String title = agrees ? sending(screen, nodes, applies) : "";
        if (!title.isEmpty()) {
            Pattern here = Pattern.compile(Pattern.quote(title));
            return send(nodes, -1, line(control, near(rest, here)), "", control, app);
        }
        if (applies && about(SECRETS, rest, missed))
            return ask(ACCOUNT, control, near(rest, SECRET), app);
        // Other buttons count only in a dialog. Elsewhere the text can be about anything.
        int dialog = dialog(nodes);
        boolean other =
                dialog > 0 && !any(labels, BENIGN) && (enter || button(nodes, node))
                        || dialog > 1 && !names.isEmpty() && !any(labels, BENIGN);
        if (agrees || applies || other) {
            // Saving a draft is what keeps the changes.
            boolean saves = applies && !agrees;
            boolean warns =
                    saves
                            ? missed.contains(SAVED_WARNS)
                                    || find(WARNS, UNSAVED.matcher(rest).replaceAll("")).find()
                            : about(WARNING, rest, missed);
            boolean hints = dialog > 1 && about(HINT, rest, missed);
            if (warns || hints)
                return ask(
                        FINAL,
                        control.isEmpty() ? "A control without a name" : control,
                        near(rest, warns ? WARNS : HINTS),
                        app);
        }
        // Nobody can say what this agrees to if a part of it is missing here.
        return agrees && screen.optBoolean("truncated")
                        || (agrees || applies) && missed.contains(UNREAD)
                ? ask(UNCLEAR, control, near(rest, null), app)
                : null;
    }

    /** Looks for it as in {@code text}, whose dots end a sentence or not. Offsets stay the same. */
    private static Matcher find(Pattern pattern, String text) {
        if (pattern != SENT && pattern != WARNS && pattern != HINTS) return pattern.matcher(text);
        String line = whole(text);
        return pattern.matcher(pattern == SENT ? unquoted(line) : line);
    }

    /** With "·" for each dot that doesn't end a sentence. */
    private static String whole(String text) {
        return TITLE.matcher(DOT.matcher(text).replaceAll("·")).replaceAll("$1·");
    }

    /** Without quoted sentences. What somebody wrote asks nothing, and doesn't end the question. */
    private static String unquoted(String text) {
        StringBuilder out = new StringBuilder(text);
        for (Matcher quote = QUOTE.matcher(text); quote.find(); ) {
            int from = quote.start(), to = quote.end();
            boolean line =
                    (from == 0 || text.charAt(from - 1) == '\n')
                            && (to == text.length() || text.charAt(to) == '\n');
            if (line || !quote.group().matches("(?s).*[.?!…].*")) continue;
            for (int i = from; i < to; i++) out.setCharAt(i, '·');
        }
        return out.toString();
    }

    /**
     * The line that says that a dialog sends something, or "". Only the short lines of an
     * observation are looked at, so long texts cost nothing. {@code step} is for a button such as
     * Next, which can also lead to the choice of a recipient.
     */
    private static String sending(JSONObject screen, JSONArray nodes, boolean step) {
        List<String> lines = new ArrayList<>();
        add(lines, screen.optString("title"));
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            // A link or a button of that name is another choice.
            if (editable(nodes, i) || has(node, "actions", "tap")) continue;
            add(lines, node.optString("text"));
            add(lines, node.optString("label"));
        }
        String title = "", verb = "";
        boolean where = false, asks = dialog(nodes) > 0;
        for (String each : lines) {
            String line = whole(each);
            // A quoted message can say anything. A line that is only a quote is nobody's title.
            line = QUOTE.matcher(line).replaceAll("“”").replaceAll("[.…!]+$", "");
            if (line.indexOf('.') >= 0) continue; // Sentences.
            boolean address = ADDRESS.matcher(line).find();
            if (address && VERB_FIRST.matcher(line).matches()) return each;
            where |= address || WHERE_TO.matcher(line).matches();
            if (TITLED.matcher(line).matches()) {
                title = each;
                where |= TO_WHOM.matcher(line).find();
            } else if (asks
                    && (HANDS_TO.matcher(addressed(List.of(line)).get(0)).matches()
                            || GIVES.matcher(line).matches())) {
                title = each;
                where = true;
            } else if (asks && HANDS_OUT.matcher(line).matches()) {
                title = each;
            } else if (VERBS.matcher(line).matches()) verb = each;
        }
        if (!title.isEmpty()) return !step || where ? title : "";
        return where ? verb : "";
    }

    private static boolean about(String topic, String text, Set<String> missed) {
        return missed.contains(topic) || find(TOPICS.get(topic), text).find();
    }

    /** 2 for a few controls with one that leaves, 1 for a few controls, and 0 for a whole page. */
    private static int dialog(JSONArray nodes) {
        int controls = 0;
        boolean leaves = false;
        for (int i = 0; i < nodes.length(); i++) {
            if (editable(nodes, i) || !has(nodes.optJSONObject(i), "actions", "tap")) continue;
            controls++;
            leaves |= any(labels(nodes, i), DISMISS) && !toolbar(nodes, i);
        }
        return controls > 4 ? 0 : leaves ? 2 : 1;
    }

    /** The arrow at the top of a page, which is no answer to a question. */
    private static boolean toolbar(JSONArray nodes, int node) {
        int[] box = box(nodes, node);
        return any(labels(nodes, node), UP)
                && (role(nodes.optJSONObject(node), "image") || box == null || box[1] < 150);
    }

    private static List<String> few(List<String> labels) {
        List<String> out = new ArrayList<>();
        for (String label : labels)
            if (label.split(" ").length <= 4 || PRICE.matcher(label).find()) out.add(label);
        return out;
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

    /** Whether all words are in a script that the languages in {@link #reads} use. Numbers are. */
    private static boolean readable(List<String> labels) {
        for (String label : labels)
            if (!label.codePoints()
                    .filter(Character::isLetter)
                    .mapToObj(Character.UnicodeScript::of)
                    .allMatch(
                            s ->
                                    s == Character.UnicodeScript.LATIN
                                            || s == Character.UnicodeScript.CYRILLIC)) return false;
        return true;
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

    /** All that a dialog says, without what is written in its fields and the names of its controls. */
    private static String rest(JSONObject screen, JSONArray nodes) {
        Set<String> out = new LinkedHashSet<>();
        add(out, screen.optString("title"));
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            add(out, node.optString("error"));
            if (editable(nodes, i)) {
                add(out, node.optString("hint"));
                add(out, node.optString("label"));
            } else if (!has(node, "actions", "tap") || role(node, "textview")) {
                add(out, node.optString("text"));
                add(out, node.optString("label"));
            }
        }
        return String.join("\n", out);
    }

    private static void add(java.util.Collection<String> out, String text) {
        String line = clean(text);
        if (!line.isEmpty()) out.add(line);
    }

    private static String clean(String text) {
        return text.replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").strip();
    }

    /** As much of a long text as a question can show, with what it is about. */
    private static String near(String all, Pattern about) {
        if (all.length() <= MAX_REST) return all;
        Matcher found = about == null ? null : find(about, all);
        int from = found != null && found.find() ? Math.max(0, found.start() - MAX_REST / 2) : 0;
        int to = Math.min(all.length(), from + MAX_REST - 2);
        return (from > 0 ? "…" : "") + all.substring(from, to) + (to < all.length() ? "…" : "");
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

    /** The fields that can hold a written message. */
    private static List<Integer> messages(JSONArray nodes, App app) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (!editable(nodes, i) || node.optString("text").isBlank() || search(node)) continue;
            String about = node.optString("hint") + "\n" + node.optString("label");
            if ((app.messages || BODY.matcher(about).find()) && !header(node)) out.add(i);
        }
        return out;
    }

    /** Whether something is written that can be a message, though its field doesn't say so. */
    private static boolean filled(JSONArray nodes) {
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (editable(nodes, i)
                    && !node.optString("text").isBlank()
                    && !search(node)
                    && !header(node)) return true;
        }
        return false;
    }

    /** Whether the page is for posting a photo. Its caption can be empty, or have its own page. */
    private static boolean captions(JSONArray nodes) {
        boolean field = false, label = false;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            boolean edits = editable(nodes, i) && !search(node) && !header(node);
            field |= edits;
            for (String key : new String[] {"text", "label", "hint"}) {
                String line = clean(node.optString(key));
                // Not what somebody wrote, there or anywhere else.
                if (editable(nodes, i) && key.equals("text")
                        || line.split(" ").length > 6
                        || !CAPTION.matcher(line).find()) continue;
                if (edits || has(node, "actions", "tap")) return true;
                label = true;
            }
        }
        return field && label;
    }

    /** The one field that says it is the message, or -1. Its length or place says nothing. */
    private static int body(JSONArray nodes, List<Integer> written) {
        int found = -1;
        for (int i : written) {
            JSONObject node = nodes.optJSONObject(i);
            if (!BODY.matcher(node.optString("hint") + "\n" + node.optString("label")).find())
                continue;
            if (found >= 0) return -1;
            found = i;
        }
        return found;
    }

    /** A recipient, a subject, or another field around a message. */
    private static boolean header(JSONObject node) {
        if (Set.of("email", "phone", "number", "url").contains(node.optString("input"))) return true;
        for (String key : new String[] {"hint", "label"}) {
            String name = clean(node.optString(key)).replaceAll("[:*\\s]+$", "");
            if (HEADER.matcher(name).find() || HEADERS.matcher(name).matches()) return true;
        }
        return false;
    }

    /** What was entered besides the message. */
    private static List<String> fields(JSONArray nodes, int message) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            String text = node.optString("text").replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").strip();
            if (i != message && editable(nodes, i) && !text.isEmpty() && !search(node)) out.add(text);
        }
        return out;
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
                add(found, node.optString(key));
            }
        }
        return found;
    }

    /** "Share with: Anna" is "Share with Anna". */
    private static List<String> addressed(List<String> labels) {
        List<String> out = new ArrayList<>();
        for (String label : labels) out.add(COLON.matcher(label).replaceAll("$1 ").strip());
        return out;
    }

    private static boolean any(List<String> labels, Pattern words) {
        return any(labels, words, false);
    }

    private static boolean any(List<String> labels, Pattern words, boolean within) {
        for (String label : labels) {
            Matcher found =
                    words.matcher(
                            label.replaceAll("^[^\\p{L}\\p{N}\\p{Sc}]+|[.…!]+$", "").strip());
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
