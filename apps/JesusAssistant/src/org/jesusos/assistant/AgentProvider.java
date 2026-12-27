package org.jesusos.assistant;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/**
 * Read-only gate for the phone controller. A package name or the common test key alone won't do.
 */
public final class AgentProvider extends ContentProvider {
    static final String CONTROLLER = "org.jesusos.phoneagent";

    static boolean trusted(Context context) {
        return context.getPackageManager().checkSignatures(context.getPackageName(), CONTROLLER)
                == PackageManager.SIGNATURE_MATCH;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (!"enabled".equals(method)
                || !CONTROLLER.equals(getCallingPackage())
                || !trusted(context)
                || !android.os.Process.myUserHandle().equals(Binder.getCallingUserHandle())) {
            throw new SecurityException("Only the phone controller can check agent mode");
        }
        Bundle result = new Bundle();
        result.putBoolean("enabled", AgentMode.enabled(context));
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
