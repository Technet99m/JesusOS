package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalSocket;
import android.os.State;

/**
 * The host has no SELinux labels, so the peer check is a switch. It deliberately has no enabled():
 * system controls that start to depend on Phone Use no longer compile here.
 */
final class Access {
    static boolean runtime(Context context, LocalSocket peer) {
        System.out.println("request");
        return State.is("trusted_runtime");
    }
}
