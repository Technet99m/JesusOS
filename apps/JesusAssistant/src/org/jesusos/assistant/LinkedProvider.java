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

/**
 * Lets the emulator's host collect the approved request and report its status, through adb shell's
 * {@code content call}. It can't add a request.
 */
public final class LinkedProvider extends ContentProvider {
    // Process.SHELL_UID, for user 0 only.
    private static final int SHELL_UID = 2000;
    private static final String NONE = "none";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        // Android doesn't check a provider's read or write permission for call().
        if (Binder.getCallingUid() != SHELL_UID
                || context.checkCallingPermission(Manifest.permission.DUMP)
                        != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Only adb shell may call this provider");
        }
        String data = null;
        if ("visual_stage".equals(method) && LinkedOutbox.available(context)) {
            data = ScreenCapture.stage;
        } else if ("visual_status".equals(method) && LinkedOutbox.available(context)) {
            data = VisualOutbox.idle() ? "idle" : "busy";
        } else if ("visual_claim".equals(method)) {
            data = VisualOutbox.claim(context);
        } else if ("visual_update".equals(method) && VisualOutbox.update(context, arg)) {
            data = "ok";
        } else if ("claim".equals(method)) {
            data = LinkedOutbox.claim(context);
        } else if ("update".equals(method) && LinkedOutbox.update(context, arg)) {
            data = "ok";
        }
        Bundle result = new Bundle();
        result.putString("data", data == null ? NONE : data);
        return result;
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
