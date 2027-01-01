package org.jesusos.assistant;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

/** Tells Android's Settings whether T3 Code can work now. An unknown state has no text. */
public final class StatusProvider extends ContentProvider {
    private static final Uri SUMMARY = Uri.parse("content://org.jesusos.assistant.status/summary");
    private static final String TEXT = "com.android.settings.summary";

    /** Settings asks again while its screen is open. */
    static void changed(Context context) {
        context.getContentResolver().notifyChange(SUMMARY, null);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (uid != Process.SYSTEM_UID && uid != Process.myUid())
            throw new SecurityException("Only Settings can read this");
        Bundle reply = new Bundle();
        if (!"summary".equals(method)) return reply;
        long caller = Binder.clearCallingIdentity();
        try {
            Boolean account =
                    AgentsStatus.systemApp(getContext()) && AgentsStatus.serviceRuns()
                            ? AgentsStatus.signedIn()
                            : null;
            if (account != null)
                reply.putString(
                        TEXT,
                        getContext()
                                .getString(
                                        account
                                                ? R.string.agents_connected
                                                : R.string.agents_signed_out));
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
