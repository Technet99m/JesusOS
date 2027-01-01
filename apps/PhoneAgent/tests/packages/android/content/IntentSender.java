package android.content;

import java.util.Map;

public class IntentSender {
    private final Intent intent;

    public IntentSender(Intent intent) {
        this.intent = intent;
    }

    public void send(Map<String, Object> extras) {
        Intent filled = new Intent(null, intent.type).setIdentifier(intent.getIdentifier());
        filled.extras.putAll(extras);
        try {
            ((BroadcastReceiver) intent.type.getDeclaredConstructor().newInstance())
                    .onReceive(new Context(), filled);
        } catch (ReflectiveOperationException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
