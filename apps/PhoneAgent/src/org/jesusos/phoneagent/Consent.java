package org.jesusos.phoneagent;

import java.util.function.BooleanSupplier;

/** Access that only the user can give, on a page or in a dialog of Android or this app. */
final class Consent {
    final String name, how;
    final BooleanSupplier granted;

    /** Opens the page. It must never grant anything by itself. */
    final Runnable open;

    /** {@code how} tells the user what to turn on. The model passes it on. */
    Consent(String name, String how, BooleanSupplier granted, Runnable open) {
        this.name = name;
        this.how = how;
        this.granted = granted;
        this.open = open;
    }
}
