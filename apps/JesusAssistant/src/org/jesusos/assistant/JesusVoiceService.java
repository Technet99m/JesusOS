package org.jesusos.assistant;

import android.service.voice.VoiceInteractionService;

/**
 * Lets Android's assistant gesture open a {@link JesusVoiceSession}. Disabled in the manifest, so
 * the assistant role keeps opening {@link AssistActivity} until the emulator enables it. It never
 * starts a session itself.
 */
public final class JesusVoiceService extends VoiceInteractionService {
    /** Android binds this after every start of the app, including an update. */
    @Override
    public void onReady() {
        super.onReady();
        LiveReply.get(this).restore(false);
    }
}
