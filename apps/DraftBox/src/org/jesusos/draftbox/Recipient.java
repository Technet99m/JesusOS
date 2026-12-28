package org.jesusos.draftbox;

/** The fictional people in the fixture. Two share a first name on purpose. */
enum Recipient {
    MAYA_REYES("maya_reyes", "Maya Reyes"),
    MAYA_REED("maya_reed", "Maya Reed"),
    JONAH_PIKE("jonah_pike", "Jonah Pike");

    final String id;
    final String label;

    Recipient(String id, String label) {
        this.id = id;
        this.label = label;
    }

    static Recipient find(String id) {
        for (Recipient recipient : values()) if (recipient.id.equals(id)) return recipient;
        return null;
    }
}
