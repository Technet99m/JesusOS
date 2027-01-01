package android.net;

import java.io.Closeable;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Path;

/** Java has no abstract sockets, so the test relays the abstract name to this file. */
public final class LocalServerSocket implements Closeable {
    private final ServerSocketChannel server;

    public LocalServerSocket(String name) throws IOException {
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(Path.of(System.getProperty("sockets"), name)));
        System.out.println("listening");
    }

    public LocalSocket accept() throws IOException {
        return new LocalSocket(server.accept());
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
