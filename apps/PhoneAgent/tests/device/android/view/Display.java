package android.view;

import android.os.State;

public final class Display {
    public static final int DEFAULT_DISPLAY = 0;

    public int getRotation() {
        return State.get("display_rotation");
    }
}
