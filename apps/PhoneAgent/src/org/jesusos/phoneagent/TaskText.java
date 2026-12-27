package org.jesusos.phoneagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text rules for tasks in ordinary apps. English only, like the development image. */
final class TaskText {
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern PHONE =
            Pattern.compile("(?<![\\p{L}\\p{N}])\\+?\\(?[0-9][0-9 ().\\-\\u00a0\\u2010\\u2011]*");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{1,2}-[0-9]{1,2}");
    private static final Pattern EMAIL =
            Pattern.compile("[\\p{L}\\p{N}._%+\\-]+@[\\p{L}\\p{N}\\-]+(\\.[\\p{L}\\p{N}\\-]+)+");
    // Steps that reach other people, spend money, give access or lose data stay with the user.
    private static final Pattern USER_ONLY =
            Pattern.compile(
                    "\\b(send|resend|reply|share|forward|upload|invite|join|follow|archive|merge|ok|yes|post|publish|submit|dial|answer|donate"
                            + "|call(?! (log|history|settings))"
                            + "|delete|remove|discard|erase|uninstall|trash|reset|wipe|unlink"
                            + "|pay|buy|purchase|subscribe|checkout|check out|transfer"
                            + "|(place|confirm) order|order now|book now|add to cart"
                            + "|allow|authori[sz]e|approve|accept|agree|confirm|permissions?"
                            + "|(grant|give) (access|permission)"
                            + "|(sign|log)[ -]?(in|on|up|out|off)|login|logout|register"
                            + "|(add|create|switch|remove|choose|use) (an? |another )?account"
                            + "|continue (with|as)|verify|unlock|install"
                            + "|block|report|export|clear (all|data|history|storage|cache)"
                            + "|empty|format (sd|card|storage|drive))\\b"
                            + "|[$€£¥₹]\\s?[0-9]",
                    FLAGS);
    private static final Pattern REFUSAL =
            Pattern.compile(
                    "(don[’']t|do not|never) (allow|accept|agree|sign in|share|send)", FLAGS);
    // Part of signing in. Fields already covers passwords, codes and card numbers.
    private static final Pattern PRIVATE_FIELD = Pattern.compile("\\buser ?(name|id)\\b", FLAGS);
    private static final Pattern SAVE = Pattern.compile("(save|done|create|update)", FLAGS);
    private static final Pattern CHANGE =
            Pattern.compile(
                    "\\b(create|add|save|store|make|set|change|edit|update|rename|write|type"
                            + "|enter|record|note|put|turn|start a|play|search|calculate)\\b",
                    FLAGS);
    private static final Pattern KEEP =
            Pattern.compile("\\b(create|add|save|store|make)\\b", FLAGS);
    private static final Pattern CONTACT =
            Pattern.compile("\\b(contacts?|phone number|address book)\\b", FLAGS);

    /** Whether the user's request contains this value as whole words or a whole phone number. */
    static boolean supplied(String task, String value) {
        if (value.isBlank()) return false;
        if (phone(value).length() >= 7) {
            for (String number : phones(task)) if (phone(number).equals(phone(value))) return true;
            return false;
        }
        return words(task, value);
    }

    /** Whether shown text has the value, allowing for a phone number the app has formatted. */
    static boolean shows(String shown, String value) {
        if (words(shown, value)) return true;
        String wanted = phone(value);
        if (wanted.length() < 7) return false;
        for (String number : phones(shown)) if (phone(number).equals(wanted)) return true;
        return false;
    }

    /** Phone numbers and email addresses in the request, which a saved contact must show. */
    static List<String> details(String task) {
        List<String> found = new ArrayList<>();
        for (String number : phones(task)) {
            if (phone(number).length() >= 7 && !DATE.matcher(number.trim()).matches())
                found.add(number);
        }
        Matcher email = EMAIL.matcher(task);
        while (email.find()) found.add(email.group());
        return found;
    }

    /** Suggest a single app by whole label. Ambiguous requests require an explicit choice. */
    static String namedApp(String task, Map<String, String> apps) {
        String found = null;
        for (Map.Entry<String, String> entry : apps.entrySet()) {
            String label = entry.getValue();
            String term =
                    label.length() > 3 && label.endsWith("s")
                            ? Pattern.quote(label.substring(0, label.length() - 1)) + "s?"
                            : Pattern.quote(label);
            if (!Pattern.compile("(?<![\\p{L}\\p{N}])" + term + "(?![\\p{L}\\p{N}])", FLAGS)
                    .matcher(task)
                    .find()) continue;
            if (found != null) return null;
            found = entry.getKey();
        }
        return found;
    }

    /** Search the full control label, including long confirmation buttons. */
    static boolean userOnly(String label) {
        String plain = label.trim().replaceAll("[\\s\\u00a0_]+", " ");
        if (REFUSAL.matcher(plain).matches()) return false;
        return USER_ONLY.matcher(plain).find();
    }

    /** A bare number outside a field usually starts a call. */
    static boolean number(String label) {
        return phone(label).length() >= 7;
    }

    static boolean privateField(String label) {
        return PRIVATE_FIELD.matcher(label.replaceAll("[\\s_-]+", " ")).find();
    }

    static boolean save(String label) {
        return SAVE.matcher(label.trim()).matches();
    }

    /** The request asks for more than opening or reading something. */
    static boolean changes(String task) {
        return CHANGE.matcher(task).find();
    }

    static boolean savesContact(String task) {
        return KEEP.matcher(task).find() && CONTACT.matcher(task).find();
    }

    static boolean saves(String task) {
        return savesContact(task) || task.toLowerCase(Locale.ROOT).matches("(?s).*\\bsave\\b.*");
    }

    private static List<String> phones(String text) {
        List<String> found = new ArrayList<>();
        Matcher match = PHONE.matcher(text);
        while (match.find()) found.add(match.group());
        return found;
    }

    /** Digits with any leading plus, or an empty string for anything but a phone number. */
    private static String phone(String value) {
        String plain = value.trim();
        if (!PHONE.matcher(plain).matches()) return "";
        return (plain.startsWith("+") ? "+" : "") + plain.replaceAll("[^0-9]", "");
    }

    private static boolean words(String text, String value) {
        if (value.isBlank()) return false;
        for (int at = text.indexOf(value); at >= 0; at = text.indexOf(value, at + 1)) {
            int end = at + value.length();
            if ((at == 0 || !joined(text.codePointBefore(at), value.codePointAt(0)))
                    && (end == text.length()
                            || !joined(
                                    value.codePointBefore(value.length()), text.codePointAt(end))))
                return true;
        }
        return false;
    }

    private static boolean joined(int left, int right) {
        return Character.isLetterOrDigit(left) && Character.isLetterOrDigit(right);
    }
}
