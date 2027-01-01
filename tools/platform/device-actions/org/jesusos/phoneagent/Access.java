package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalSocket;
import android.os.State;

/** The host has no SELinux labels, so the peer check is a switch. */
final class Access {
    static boolean runtime(Context context, LocalSocket peer) {
        return State.is("trusted_runtime");
    }
}
