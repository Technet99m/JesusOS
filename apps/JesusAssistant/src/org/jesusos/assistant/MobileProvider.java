package org.jesusos.assistant;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

/** A private Binder exchange with the signed native client. Never put a session in an intent. */
public final class MobileProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context app = getContext();
        int uid = Binder.getCallingUid();
        if (!"session".equals(method)
                || arg != null
                || extras != null
                || !MobileClient.PACKAGE.equals(getCallingPackage())
                || !Process.myUserHandle().equals(Binder.getCallingUserHandle()))
            throw new SecurityException();
        app.enforceCallingPermission(MobileClient.PERMISSION, "Agents client required");
        long caller = Binder.clearCallingIdentity();
        try {
            if (!MobileClient.trusted(app, uid)) throw new SecurityException();
            T3Session session;
            try {
                session = T3Session.ask(app);
            } catch (Exception unavailable) {
                // Socket and parser errors must never cross this boundary.
                return null;
            }
            Bundle reply = new Bundle();
            try {
                String environment = QuickHistory.environment(app);
                reply.putString("environmentId", environment);
            } catch (Exception unavailable) {
                // An older service can still provide a session without Quick Chats.
            }
            // A cold start can take a minute. Recheck the foreground owner before release.
            if (!MobileClient.trusted(app, uid)) throw new SecurityException();
            reply.putString("url", session.address);
            reply.putString("cookie", session.cookie);
            reply.putString("certificateSha256", session.pin);
            return reply;
        } finally {
            Binder.restoreCallingIdentity(caller);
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
