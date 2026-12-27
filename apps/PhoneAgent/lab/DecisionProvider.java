package org.jesusos.phoneagent;

import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructTimeval;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** One in-memory claim. The guest initiates each exchange. No command or intent starts a task. */
public final class DecisionProvider extends ContentProvider {
    private static final String BASE = "content://org.jesusos.phoneagent.decisions/";

    @Override
    public boolean onCreate() {
        return true;
    }

    private void requireHost() {
        if (Binder.getCallingUid() != 2000
                || getContext().checkCallingPermission(Manifest.permission.DUMP)
                        != PackageManager.PERMISSION_GRANTED) throw new SecurityException();
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        requireHost();
        if (!"status".equals(method)) throw new IllegalArgumentException();
        boolean enabled = Access.enabled(getContext());
        synchronized (Decisions.class) {
            Bundle result = new Bundle();
            String status = enabled ? Decisions.status() : "stopped";
            if ("claimed".equals(status)) status += "-" + Decisions.claim();
            result.putString("data", status);
            return result;
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        requireHost();
        boolean read = uri.equals(Uri.parse(BASE + "request")) && "r".equals(mode);
        boolean write = uri.equals(Uri.parse(BASE + "result")) && "w".equals(mode);
        if ((!read && !write) || !Access.enabled(getContext())) throw new FileNotFoundException();
        synchronized (Decisions.class) {
            if (!Decisions.status().equals(read ? "queued" : "claimed"))
                throw new FileNotFoundException();
            ParcelFileDescriptor[] pair;
            try {
                pair = ParcelFileDescriptor.createSocketPair();
            } catch (IOException failed) {
                throw new FileNotFoundException();
            }
            byte[] bytes = read ? Decisions.observe() : null;
            String id = Decisions.claim();
            new Thread(() -> transfer(pair[0], id, bytes), "phone-decision").start();
            return pair[1];
        }
    }

    private static void transfer(ParcelFileDescriptor fd, String id, byte[] bytes) {
        try (ParcelFileDescriptor socket = fd) {
            Os.setsockoptTimeval(
                    socket.getFileDescriptor(),
                    OsConstants.SOL_SOCKET,
                    bytes != null ? OsConstants.SO_SNDTIMEO : OsConstants.SO_RCVTIMEO,
                    StructTimeval.fromMillis(5000));
            if (bytes != null) {
                try (java.io.OutputStream out =
                        new ParcelFileDescriptor.AutoCloseOutputStream(socket)) {
                    out.write(bytes);
                }
                return;
            }
            try (java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(socket)) {
                byte[] reply = in.readNBytes(4097);
                if (reply.length <= 4096) {
                    JSONObject result =
                            new JSONObject(
                                    StandardCharsets.UTF_8
                                            .newDecoder()
                                            .decode(ByteBuffer.wrap(reply))
                                            .toString());
                    if (result.length() == 2 && id.equals(result.opt("id"))) {
                        Decisions.accept(id, result.optJSONObject("decision"));
                        return;
                    }
                }
            }
        } catch (ErrnoException | IOException | JSONException ignored) {
            // Never print content, even parsing exceptions.
        }
        Decisions.accept(id, null);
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
