package org.jesusos.phoneagent;

import android.content.Context;
import android.content.Intent;

final class Access {
    static final String ASSISTANT = "org.jesusos.assistant";

    static boolean builtIn(Context context) {
        return true;
    }

    static Intent launch(Context context, String name) {
        throw new AssertionError("fixture list in the product");
    }
}
