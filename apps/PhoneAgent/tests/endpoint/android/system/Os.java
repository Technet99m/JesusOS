package android.system;

import android.net.LocalServerSocket;
import java.io.FileDescriptor;

public final class Os {
    public static void shutdown(FileDescriptor fd, int how) throws ErrnoException {
        if (how != OsConstants.SHUT_RDWR) throw new ErrnoException();
        LocalServerSocket.shutdown(fd);
    }
}
