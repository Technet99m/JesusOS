package android.net;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** One listener in memory. As on Linux, only a shutdown wakes a blocked accept, not a close. */
public final class LocalServerSocket implements Closeable {
    private static final LocalSocket END = new LocalSocket(null, null);
    private static LocalServerSocket current;
    private final BlockingQueue<LocalSocket> clients = new LinkedBlockingQueue<>();
    private final FileDescriptor fd = new FileDescriptor();
    private volatile boolean closed;

    public LocalServerSocket(String name) throws IOException {
        synchronized (LocalServerSocket.class) {
            if (current != null) throw new IOException("in use");
            current = this;
        }
    }

    public static void connect(LocalSocket client) {
        synchronized (LocalServerSocket.class) {
            current.clients.add(client);
        }
    }

    public static void shutdown(FileDescriptor fd) {
        synchronized (LocalServerSocket.class) {
            if (current != null && current.fd == fd) current.clients.add(END);
        }
    }

    public LocalSocket accept() throws IOException {
        if (closed) throw new IOException("closed");
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    LocalSocket client = clients.take();
                    if (client != END) return client;
                    clients.add(END);
                    throw new IOException("shut down");
                } catch (InterruptedException ignored) {
                    interrupted = true; // The system call restarts.
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    public FileDescriptor getFileDescriptor() {
        return fd;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        synchronized (LocalServerSocket.class) {
            if (current == this) current = null;
        }
    }
}
