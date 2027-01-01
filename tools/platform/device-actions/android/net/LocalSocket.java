package android.net;

import java.io.Closeable;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;

public final class LocalSocket implements Closeable {
    /** The limits of the last read of a file and of the last write, in milliseconds. */
    public static volatile int lastRead, lastWrite;

    private final SocketChannel channel;
    private int timeout;

    LocalSocket(SocketChannel channel) {
        this.channel = channel;
    }

    /** As on Android, this limits reading and writing. */
    public void setSoTimeout(int millis) {
        timeout = millis;
    }

    /** As on Android, a read that gets nothing in time throws, and the end of the peer is -1. */
    public InputStream getInputStream() {
        return new InputStream() {
            @Override
            public int read(byte[] out, int from, int length) throws IOException {
                lastRead = timeout;
                return super.read(out, from, length);
            }

            @Override
            public int read() throws IOException {
                ByteBuffer one = ByteBuffer.allocate(1);
                try (Selector ready = Selector.open()) {
                    channel.configureBlocking(false);
                    channel.register(ready, SelectionKey.OP_READ);
                    if (ready.select(timeout) == 0) throw new SocketTimeoutException();
                    return channel.read(one) < 0 ? -1 : one.get(0) & 0xff;
                } finally {
                    channel.configureBlocking(true);
                }
            }
        };
    }

    /** On Android the timeout limits writes too, so a busy reader can lose the reply. */
    public OutputStream getOutputStream() {
        return new FilterOutputStream(Channels.newOutputStream(channel)) {
            @Override
            public void write(byte[] bytes, int from, int length) throws IOException {
                lastWrite = timeout;
                if (timeout < 1000) throw new SocketTimeoutException();
                out.write(bytes, from, length);
            }
        };
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
