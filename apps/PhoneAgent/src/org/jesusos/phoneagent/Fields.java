package org.jesusos.phoneagent;

import java.util.Locale;
import java.util.regex.Pattern;

/** Text rules for input fields. No Android runtime calls, so the JVM checks can cover them. */
final class Fields {
    // InputType values, which are part of Android's stable API.
    private static final int CLASS = 0xf, VARIATION = 0xff0;
    private static final int TEXT = 1, NUMBER = 2, PHONE = 3, DATETIME = 4;

    private static final Pattern CREDENTIAL =
            Pattern.compile(
                    "passw|passcode|passphrase|passkey|\\b(pass|pin|otp|totp|2fa|mfa|cvv|cvc)\\b"
                            + "|one time (code|pass)"
                            + "|(verification|security|recovery|login|sign in|sms|access|backup"
                            + "|auth|authentication|authenticator|authorization|confirmation"
                            + "|two factor|2 step) code"
                            + "|(card|account|routing|social security) (number|no)\\b"
                            + "|\\b(ssn|iban)\\b|security (answer|question)"
                            + "|(seed|recovery) phrase"
                            + "|(api|secret|private|recovery|access) (key|token)");
    private static final Pattern DIAL = Pattern.compile("\\+?[0-9 ().\\-/\u00a0\u2010-\u2015]+");
    private static final Pattern GROUPED =
            Pattern.compile("-?[0-9]{1,3}([,'\u2019 \u00a0\u202f][0-9]{3})+(\\.[0-9]+)?");
    private static final int MIN_PHONE_DIGITS = 7;

    static boolean password(int type) {
        int variation = type & VARIATION;
        switch (type & CLASS) {
            case TEXT:
                return variation == 0x80 || variation == 0x90 || variation == 0xe0;
            case NUMBER:
                return variation == 0x10;
            default:
                return false;
        }
    }

    /** Whether any name of a field suggests a secret. Splits loginPin and card_number. */
    static boolean credential(String... names) {
        return CREDENTIAL.matcher(words(String.join(" . ", names))).find();
    }

    /** The first usable name of a field. A view ID is a last resort before the input type. */
    static String hint(String hint, String description, String label, String viewId, int type) {
        for (String name : new String[] {hint, description, label}) {
            String value = clean(name).trim();
            if (!value.isEmpty()) return value;
        }
        String id = words(viewId.substring(viewId.indexOf('/') + 1)).trim();
        // Contacts and other apps generate numeric IDs, which have no name.
        if (id.matches("[a-z][a-z0-9 ]{2,39}")
                && !id.matches("(edit ?text|text|input|field|view|edit)[ 0-9]*")) return id;
        return kind(type);
    }

    static boolean visible(String value) {
        return value.codePoints()
                .anyMatch(
                        c ->
                                !Character.isWhitespace(c)
                                        && !Character.isSpaceChar(c)
                                        && Character.getType(c) != Character.FORMAT
                                        && Character.getType(c) != Character.CONTROL);
    }

    private static String resource(String name) {
        int at = name.indexOf(":id/");
        return at < 0 ? name : name.substring(at + 4);
    }

    /** A conversation title or addressee, never a generic toolbar action or field label. */
    static boolean conversation(String viewId, String title) {
        // Accessibility headings also include date separators, in any locale. Require
        // the app to identify this view as a recipient or conversation title.
        String name = words(resource(viewId));
        if (!name.matches(
                "(recipient|contact|conversation|thread|chat|participant|addressee|to)"
                        + "( display)?( name| title| header| heading| label)?( text)?"))
            return false;
        String value = words(title).trim();
        return visible(value)
                && !value.matches(
                        "back|send|mic|microphone|more|message(s)?|reply|draft(s)?|compose|chat(s)?|new"
                                + " message|conversation|cancel|search|subject|to:?|today|yesterday|tomorrow");
    }

    /**
     * Only text composition controls. Single-line fields need a message hint or input variation.
     */
    static boolean draft(int type, boolean multiline, String... names) {
        if ((type & CLASS) != TEXT || password(type)) return false;
        int variation = type & VARIATION;
        if (variation != 0 && variation != 0x40 && variation != 0x50) return false;
        StringBuilder labels = new StringBuilder();
        for (String name : names) labels.append(resource(name)).append(' ');
        String words = words(labels.toString());
        if (words.matches("(?s).*\\b(search|subject|query|filter|title|recipient|address)\\b.*"))
            return false;
        return multiline
                || variation == 0x40
                || variation == 0x50
                || words.matches("(?s).*\\b(message|reply|compose|comment|body|draft)\\b.*");
    }

    static String kind(int type) {
        switch (type & CLASS) {
            case TEXT:
                int variation = type & VARIATION;
                if (variation == 0x20 || variation == 0xd0) return "email";
                return variation == 0x10 ? "url" : "text";
            case NUMBER:
                return "number";
            case PHONE:
                return "phone";
            case DATETIME:
                return "date or time";
            default:
                return "text";
        }
    }

    /** Whether a field shows the entered text, allowing only the formatting its type adds. */
    static boolean entered(String typed, String shown, int type) {
        String a = clean(typed), b = clean(shown);
        if (a.isBlank()) return false;
        if (a.equals(b)) return true;
        switch (type & CLASS) {
            case PHONE:
                return dial(a, b, 1);
            case NUMBER:
                return GROUPED.matcher(b).matches()
                        && a.matches("-?[0-9]+(\\.[0-9]+)?")
                        && a.equals(b.replaceAll("[,'\u2019 \u00a0\u202f]", ""));
            default:
                return false;
        }
    }

    /** Whether read-only text is the same full phone number, however it is formatted. */
    static boolean samePhone(String typed, String shown) {
        return dial(clean(typed).trim(), clean(shown).trim(), MIN_PHONE_DIGITS);
    }

    // The country prefix must match too. Never treat a decimal or a shorter number as equal.
    private static boolean dial(String a, String b, int minimum) {
        if (!DIAL.matcher(a).matches() || !DIAL.matcher(b).matches()) return false;
        String digits = a.replaceAll("[^0-9+]", "");
        return digits.replace("+", "").length() >= minimum
                && digits.equals(b.replaceAll("[^0-9+]", ""));
    }

    private static String words(String names) {
        return names.replaceAll("([a-z])([A-Z])", "$1 $2")
                .replaceAll("[_\\s-]+", " ")
                .toLowerCase(Locale.ROOT);
    }

    /** Preserve multi-line text and script joiners without accepting hidden control codes. */
    static boolean input(String value) {
        return value.codePoints()
                .allMatch(
                        c -> {
                            if (c == '\n' || c == '\t' || c == 0x200c || c == 0x200d) return true;
                            switch (Character.getType(c)) {
                                case Character.CONTROL:
                                case Character.FORMAT:
                                case Character.PRIVATE_USE:
                                case Character.LINE_SEPARATOR:
                                case Character.PARAGRAPH_SEPARATOR:
                                case Character.SURROGATE:
                                    return false;
                                default:
                                    return true;
                            }
                        });
    }

    static boolean range(String value, int start, int end) {
        return start >= 0
                && start <= end
                && end <= value.length()
                && (start == value.length() || !Character.isLowSurrogate(value.charAt(start)))
                && (end == value.length() || !Character.isLowSurrogate(value.charAt(end)));
    }

    /**
     * The start of an editable text, with every UTF-16 offset unchanged. Spaces, line breaks and
     * script joiners stay. Each unit of a hidden character that {@link #clean} would drop becomes
     * U+FFFD.
     */
    static String editable(String value, int limit) {
        int end = Math.min(value.length(), Math.max(0, limit));
        if (end > 0
                && end < value.length()
                && Character.isHighSurrogate(value.charAt(end - 1))
                && Character.isLowSurrogate(value.charAt(end))) end--;
        StringBuilder out = new StringBuilder(end);
        for (int i = 0; i < end; ) {
            int c = value.codePointAt(i);
            int size = Character.charCount(c);
            int type = Character.getType(c);
            boolean joiner = c == 0x200c || c == 0x200d;
            boolean hidden =
                    c != '\n'
                            && c != '\t'
                            && !joiner
                            && (type == Character.CONTROL
                                    || type == Character.FORMAT
                                    || type == Character.SURROGATE);
            if (hidden) for (int unit = 0; unit < size; unit++) out.append('\ufffd');
            else out.appendCodePoint(c);
            i += size;
        }
        return out.toString();
    }

    /** Drops control characters, invisible direction marks and broken surrogate pairs. */
    static String clean(String value) {
        StringBuilder out = new StringBuilder(value.length());
        value.codePoints()
                .filter(
                        c ->
                                c == '\n'
                                        || c == '\t'
                                        || c == 0x200d // Joins emoji and some scripts.
                                        || !(Character.isISOControl(c)
                                                || Character.getType(c) == Character.FORMAT
                                                || Character.getType(c) == Character.SURROGATE))
                .forEach(out::appendCodePoint);
        return out.toString();
    }
}
