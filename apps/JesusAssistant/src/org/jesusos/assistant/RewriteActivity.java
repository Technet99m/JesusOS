package org.jesusos.assistant;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import java.util.function.Consumer;

/**
 * "Rewrite" in Android's text selection menu. It shows nothing itself and opens a new chat with the
 * selected text attached. The app always gets an empty, canceled result. Only an explicit Replace
 * on the card changes its text, and only if Phone Use still finds the same selection there.
 */
public final class RewriteActivity extends Activity {
    // The app gets its focus back first. Then Phone Use can find the selection in it.
    private static final long RETURN_MS = 350;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        setIntent(new Intent());
        if (state == null
                && Intent.ACTION_PROCESS_TEXT.equals(intent.getAction())
                && ScreenCapture.unlocked(this)) {
            CharSequence selected = null;
            try {
                selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            } catch (RuntimeException malformed) {
                // Treated like an empty selection.
            }
            String text = selected == null ? "" : selected.toString();
            if (text.isBlank() || text.length() > LiveReplySource.MAX_DRAFT)
                Toast.makeText(this, R.string.rewrite_rejected, Toast.LENGTH_LONG).show();
            else open(getApplicationContext(), getCallingPackage(), text);
        }
        finish();
    }

    private static void open(Context app, String caller, String text) {
        String name = caller == null ? "text" : caller;
        String label = label(app, name);
        // Copying still works if there is no field to put the new text in.
        LiveReplySource copy = new LiveReplySource(name, label, null, text, true);
        Handler main = new Handler(Looper.getMainLooper());
        // Phone Use refuses a field while the card or the line covers part of the app.
        LiveReply.get(app).stepAside(null);
        boolean[] opened = {false};
        Consumer<LiveReplySource> show =
                source -> {
                    if (opened[0]) return;
                    opened[0] = true;
                    LiveReply.get(app).compose(null, source, false, true);
                };
        main.postDelayed(
                () -> look(app, copy, 1, SystemClock.uptimeMillis(), opened, show), RETURN_MS);
        main.postDelayed(() -> show.accept(copy), RETURN_MS + RewriteField.WAIT_MS);
    }

    /** Looks for the selection, and again if the app was still moving. */
    private static void look(
            Context app,
            LiveReplySource copy,
            int looks,
            long returned,
            boolean[] opened,
            Consumer<LiveReplySource> show) {
        if (opened[0]) return;
        DraftPermit.inspect(
                app,
                copy.name,
                copy.label,
                null,
                (found, state) -> {
                    long since = SystemClock.uptimeMillis() - returned;
                    switch (RewriteField.next(found, state, copy.excerpt, looks, since)) {
                        case REPLACE:
                            show.accept(found);
                            return;
                        case AGAIN:
                            new Handler(Looper.getMainLooper())
                                    .postDelayed(
                                            () ->
                                                    look(
                                                            app,
                                                            copy,
                                                            looks + 1,
                                                            returned,
                                                            opened,
                                                            show),
                                            RewriteField.PAUSE_MS);
                            return;
                        default:
                            show.accept(copy);
                    }
                });
    }

    private static String label(Context app, String name) {
        PackageManager packages = app.getPackageManager();
        try {
            ApplicationInfo info = packages.getApplicationInfo(name, 0);
            return packages.getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException hidden) {
            return "";
        }
    }
}
