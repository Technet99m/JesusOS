package android.os;

public final class PowerManager {
    public volatile boolean on = true;

    public boolean isInteractive() {
        return on;
    }
}
