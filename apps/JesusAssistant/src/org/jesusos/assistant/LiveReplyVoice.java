package org.jesusos.assistant;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;

/** Speech to text through whatever recognizer the phone has. The user still taps Send. */
final class LiveReplyVoice implements RecognitionListener {
    interface Listener {
        /** Text so far, or null if nothing was recognized. */
        void heard(String text, boolean last);
    }

    private final Context app;
    private final Listener listener;
    private SpeechRecognizer recognizer;

    LiveReplyVoice(Context app, Listener listener) {
        this.app = app;
        this.listener = listener;
    }

    boolean available() {
        return SpeechRecognizer.isRecognitionAvailable(app);
    }

    void start() {
        stop();
        recognizer = SpeechRecognizer.createSpeechRecognizer(app);
        recognizer.setRecognitionListener(this);
        recognizer.startListening(
                new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true));
    }

    void stop() {
        if (recognizer != null) recognizer.destroy();
        recognizer = null;
    }

    private void tell(Bundle results, boolean last) {
        ArrayList<String> texts =
                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        String text = texts == null || texts.isEmpty() ? "" : texts.get(0);
        if (last) stop();
        if (!text.isEmpty()) listener.heard(text, last);
        else if (last) listener.heard(null, true);
    }

    @Override
    public void onPartialResults(Bundle results) {
        tell(results, false);
    }

    @Override
    public void onResults(Bundle results) {
        tell(results, true);
    }

    @Override
    public void onError(int error) {
        stop();
        listener.heard(null, true);
    }

    @Override
    public void onReadyForSpeech(Bundle params) {}

    @Override
    public void onBeginningOfSpeech() {}

    @Override
    public void onRmsChanged(float level) {}

    @Override
    public void onBufferReceived(byte[] buffer) {}

    @Override
    public void onEndOfSpeech() {}

    @Override
    public void onEvent(int type, Bundle params) {}
}
