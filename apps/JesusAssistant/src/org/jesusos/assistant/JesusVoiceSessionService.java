package org.jesusos.assistant;

import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

/** Runs in the app's main process, which {@link ScreenCapture} relies on. */
public final class JesusVoiceSessionService extends VoiceInteractionSessionService {
    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new JesusVoiceSession(this);
    }
}
