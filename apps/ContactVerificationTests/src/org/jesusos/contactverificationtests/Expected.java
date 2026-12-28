package org.jesusos.contactverificationtests;

/** The one fictional contact the Phone Use task must create or edit. */
final class Expected {
    private static final String NAME = "Test Person";
    private static final String NUMBER = "+12025550147";

    private Expected() {}

    static boolean name(String value) {
        return NAME.equals(value);
    }

    /** The same first name with the last name changed to Example and nothing else added. */
    static boolean editedName(String display, String given, String middle, String family) {
        return "Test Example".equals(display)
                && "Test".equals(given)
                && (middle == null || middle.isEmpty())
                && "Example".equals(family);
    }

    /** Accepts ordinary phone punctuation, but no letters, extensions or missing country code. */
    static boolean number(String value) {
        return value != null && NUMBER.equals(value.replaceAll("[ ().-]", ""));
    }

    /** A null account, or the device's own local account, never leaves the phone. */
    static boolean local(String name, String type, String localName, String localType) {
        if (name == null && type == null) return true;
        return name != null && type != null && name.equals(localName) && type.equals(localType);
    }
}
