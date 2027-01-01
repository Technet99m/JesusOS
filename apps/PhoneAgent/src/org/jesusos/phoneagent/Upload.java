package org.jesusos.phoneagent;

import java.io.IOException;
import java.io.InputStream;
import org.json.JSONObject;

/** A prompt-free {@link DeviceAction} that takes the bytes of one file with its arguments. */
interface Upload {
    interface Source {
        /** Tells the runtime to send the file. Call it once, after every other check. */
        InputStream open() throws IOException;
    }

    /**
     * Takes exactly {@code size} bytes. {@code sha256} is what the runtime read, so a difference
     * means that the file changed on the way. It must keep nothing if it fails.
     */
    JSONObject receive(JSONObject args, long size, String sha256, Source file)
            throws IOException, Refusal;
}
