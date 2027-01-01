package android.net;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public final class LocalSocket implements Closeable {
    private final InputStream input;
    private final OutputStream output;

    /** As on Android, it limits a write as well as a read. */
    public volatile int timeout;

    public LocalSocket(InputStream input, OutputStream output) {
        this.input = input;
        this.output = output;
    }

    public void setSoTimeout(int millis) {
        timeout = millis;
    }

    public InputStream getInputStream() {
        return input;
    }

    public OutputStream getOutputStream() {
        return output;
    }

    @Override
    public void close() throws IOException {
        output.close();
    }
}
