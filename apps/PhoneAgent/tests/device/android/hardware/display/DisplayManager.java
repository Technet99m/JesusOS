package android.hardware.display;

import android.view.Display;

public final class DisplayManager {
    public Display getDisplay(int id) {
        if (id != Display.DEFAULT_DISPLAY) throw new AssertionError(id);
        return new Display();
    }
}
