package android.os;

public class Vibrator {
    public boolean hasVibrator() {
        return State.is("vibrator");
    }
}
