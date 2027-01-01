package android.os;

public final class PowerManager {
    public boolean isPowerSaveMode() {
        return State.is("power_save");
    }
}
