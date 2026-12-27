package org.jesusos.assistant;

import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lets the emulator's host collect one approved question and answer it through pipes, using adb
 * shell's {@code content read} and {@code content write}. Content never appears in arguments.
 */
public final class AskProvider extends ContentProvider {
    // Process.SHELL_UID, for user 0 only.
    private static final int SHELL_UID = 2000;
    private static final Uri REQUEST = Uri.parse("content://org.jesusos.assistant.ask/request");
    private static final Uri RESULT = Uri.parse("content://org.jesusos.assistant.ask/result");
    private static final long PIPE_MS = 20_000;
    private static final int CHUNK = 65_536;

    // At most one answer is read at a time.
    private static final AtomicBoolean receiving = new AtomicBoolean();

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        // Android doesn't check a provider's read or write permission for call().
        Context context = requireShell();
        Bundle result = new Bundle();
        switch (method) {
            case "status":
                String status = AskOutbox.hostStatus(context);
                result.putString("data", arg == null ? status : AskOutbox.status(arg));
                break;
            case "connect":
            case "disconnect":
                // The only calls that change where the next picture would go.
                boolean connect = "connect".equals(method);
                if (!connect) AskOutbox.disconnectHost();
                result.putString(
                        "data",
                        connect && !AskOutbox.connectHost(context) ? "refused" : method + "ed");
                break;
            case "mode":
                result.putString(
                        "data",
                        !AgentMode.supported(context)
                                ? "unsupported"
                                : !AgentMode.decided(context)
                                        ? "undecided"
                                        : !AgentMode.saved(context)
                                                ? "off"
                                                : AgentMode.ready(context) ? "ready" : "enabled");
                break;
            case "preflight":
                if (!AskOutbox.usable(context) || !AgentMode.supported(context))
                    throw new SecurityException();
                try {
                    org.json.JSONObject checks = T3Runtime.call(context, "preflight", "", "");
                    for (String key : new String[] {"runtime", "auth", "model", "controller"})
                        result.putBoolean(key, checks.getBoolean(key));
                } catch (Exception ignored) {
                    throw new IllegalStateException("Connectivity check unavailable");
                }
                break;
            case "diagnostics":
                result.putString("data", AgentDiagnostics.report(context));
                break;
            default:
                throw new IllegalArgumentException("Unknown method");
        }
        return result;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = requireShell();
        if (REQUEST.equals(uri) && "r".equals(mode)) return send(context);
        if (RESULT.equals(uri) && "w".equals(mode)) return receive(context);
        throw new FileNotFoundException("Unknown file or mode");
    }

    private Context requireShell() {
        Context context = getContext();
        if (Binder.getCallingUid() != SHELL_UID
                || context.checkCallingPermission(Manifest.permission.DUMP)
                        != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Only adb shell may call this provider");
        }
        return context;
    }

    private static ParcelFileDescriptor send(Context context) throws FileNotFoundException {
        // Open the pipe first. A failure here must not use up the request.
        ParcelFileDescriptor[] pipe = pipe();
        AskOutbox.Claim claim = AskOutbox.claim(context);
        if (claim == null) {
            close(pipe[0]);
            close(pipe[1]);
            throw new FileNotFoundException("Nothing to read");
        }
        new Thread(
                        () -> {
                            boolean sent = false;
                            try {
                                sent = write(context, pipe[1].getFileDescriptor(), claim);
                            } catch (ErrnoException | IOException failed) {
                                // The host stopped reading.
                            } finally {
                                if (!sent) AskOutbox.undelivered(claim.id);
                                close(pipe[1]);
                            }
                        },
                        "ask-send")
                .start();
        return pipe[0];
    }

    private static ParcelFileDescriptor receive(Context context) throws FileNotFoundException {
        if (!AskOutbox.usable(context)
                || !AskOutbox.CLAIMED.equals(AskOutbox.hostStatus(context))
                || !receiving.compareAndSet(false, true)) {
            throw new FileNotFoundException("No answer expected");
        }
        ParcelFileDescriptor[] pipe;
        try {
            pipe = pipe();
        } catch (FileNotFoundException e) {
            receiving.set(false);
            throw e;
        }
        new Thread(
                        () -> {
                            try {
                                byte[] json = read(pipe[0].getFileDescriptor());
                                if (json != null) AskOutbox.receive(context, json);
                            } catch (ErrnoException | IOException failed) {
                                // The claim expires unless the host tries again.
                            } finally {
                                receiving.set(false);
                                close(pipe[0]);
                            }
                        },
                        "ask-receive")
                .start();
        return pipe[1];
    }

    private static ParcelFileDescriptor[] pipe() throws FileNotFoundException {
        try {
            return ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            throw new FileNotFoundException("Can't open a pipe");
        }
    }

    /** Whether everything was written before the deadline with the screen still unlocked. */
    private static boolean write(Context context, FileDescriptor fd, AskOutbox.Claim claim)
            throws ErrnoException, IOException {
        byte[] data = claim.json;
        long deadline = start(fd);
        for (int at = 0; at < data.length; ) {
            if (!await(fd, OsConstants.POLLOUT, deadline)
                    || !AskOutbox.hostConnected(context)
                    || !AskOutbox.CLAIMED.equals(AskOutbox.status(claim.id))) {
                return false;
            }
            try {
                at += Os.write(fd, data, at, Math.min(CHUNK, data.length - at));
            } catch (ErrnoException e) {
                if (!retry(e)) throw e;
            }
        }
        return true;
    }

    /** Everything up to the end of the pipe, or null if it is too long or too slow. */
    private static byte[] read(FileDescriptor fd) throws ErrnoException, IOException {
        long deadline = start(fd);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8_192];
        while (await(fd, OsConstants.POLLIN, deadline)) {
            try {
                int count = Os.read(fd, buffer, 0, buffer.length);
                if (count <= 0) return out.toByteArray();
                if (out.size() + count > AskOutbox.MAX_RESULT) return null;
                out.write(buffer, 0, count);
            } catch (ErrnoException e) {
                if (!retry(e)) throw e;
            }
        }
        return null;
    }

    /** Stops this end from blocking, so a stalled host can't outlast the returned deadline. */
    private static long start(FileDescriptor fd) throws ErrnoException {
        Os.fcntlInt(fd, OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
        return SystemClock.elapsedRealtime() + PIPE_MS;
    }

    /** Waits until the pipe is ready or closed. Returns false at the deadline. */
    private static boolean await(FileDescriptor fd, int events, long deadline)
            throws ErrnoException {
        StructPollfd poll = new StructPollfd();
        poll.fd = fd;
        poll.events = (short) events;
        while (true) {
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) return false;
            try {
                if (Os.poll(new StructPollfd[] {poll}, (int) left) > 0) return true;
            } catch (ErrnoException e) {
                if (!retry(e)) throw e;
            }
        }
    }

    private static boolean retry(ErrnoException e) {
        return e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR;
    }

    private static void close(ParcelFileDescriptor file) {
        try {
            file.close();
        } catch (IOException ignored) {
            // Nothing is left to deliver.
        }
    }

    @Override
    public Cursor query(
            Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
