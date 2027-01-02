package android.app;

import android.os.State;

public final class KeyguardManager {
    public boolean isKeyguardLocked() {
        return State.is("locked");
    }
}
