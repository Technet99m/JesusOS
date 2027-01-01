package org.jesusos.phoneagent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** One bounded request: a single JSON object in UTF-8, ended by a newline. */
final class JsonLine {
    private JsonLine() {}

    static JSONObject read(InputStream input, int limit) throws IOException, JSONException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (bytes.size() <= limit) {
            int next = input.read();
            if (next < 0) break;
            if (next == '\n') {
                JSONTokener json =
                        new JSONTokener(
                                StandardCharsets.UTF_8
                                        .newDecoder()
                                        .decode(ByteBuffer.wrap(bytes.toByteArray()))
                                        .toString());
                Object value = json.nextValue();
                if (value instanceof JSONObject && json.nextClean() == 0) return (JSONObject) value;
                break;
            }
            bytes.write(next);
        }
        throw new IOException();
    }
}
