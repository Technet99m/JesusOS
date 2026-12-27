package android.net;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public final class LocalSocket implements Closeable {
    private final InputStream input;
    private final OutputStream output;

    public LocalSocket(InputStream input, OutputStream output) {
        this.input = input;
        this.output = output;
    }

    public void setSoTimeout(int millis) {}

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
