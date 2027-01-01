package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalSocket;

/** The kernel's answer about the peer. The real check needs Android. */
final class Access {
    static volatile boolean trusted;

    static boolean runtime(Context context, LocalSocket peer) {
        return trusted;
    }
}
