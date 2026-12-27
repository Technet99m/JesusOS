package org.jesusos.assistant;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Lets the user pick files for the chat page in the system document picker. The page receives only
 * documents that the picker granted for reading. Nothing is opened, copied or kept here, and no
 * grant is persisted. One bad item refuses the whole selection. Main thread only.
 */
final class ChatFiles {
    static final int MAX_FILES = 32;
    private static final int MAX_URI = 4096;
    private static final int MAX_TYPES = 64;

    // Codes 0x4000 to 0x7fff belong to this class.
    private static final int FIRST_REQUEST = 0x4000;
    private static final int REQUESTS = 0x4000;

    // Shared by all screens and started at random, so that a result meant for an earlier screen or
    // process does not match a new request.
    private static int sequence = ThreadLocalRandom.current().nextInt(REQUESTS);

    private static final class Request {
        final int code;
        final Activity activity;
        final ValueCallback<Uri[]> callback;
        final boolean multiple;

        Request(Activity activity, ValueCallback<Uri[]> callback, boolean multiple) {
            sequence = (sequence + 1) % REQUESTS;
            this.code = FIRST_REQUEST + sequence;
            this.activity = activity;
            this.callback = callback;
            this.multiple = multiple;
        }
    }

    private Request pending;

    /**
     * Opens the picker. Every callback is answered exactly once, with null if nothing was chosen. A
     * request made while another is open is refused and leaves the first one alone.
     */
    boolean open(
            Activity activity,
            ValueCallback<Uri[]> callback,
            WebChromeClient.FileChooserParams params) {
        if (callback == null) return false;
        if (pending != null || !alive(activity) || params == null) {
            callback.onReceiveValue(null);
            return true;
        }
        int mode = params.getMode();
        boolean multiple = mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        // Folders and saving are not offered.
        if (!multiple && mode != WebChromeClient.FileChooserParams.MODE_OPEN) {
            callback.onReceiveValue(null);
            return true;
        }
        // A capture hint is ignored. The user still picks an existing document.
        Intent intent =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        String[] types = types(params.getAcceptTypes());
        if (types.length > 0) intent.putExtra(Intent.EXTRA_MIME_TYPES, types);
        Request request = new Request(activity, callback, multiple);
        pending = request;
        try {
            activity.startActivityForResult(intent, request.code);
        } catch (RuntimeException unavailable) {
            // No picker, or this screen may not start it now.
            if (pending == request) {
                pending = null;
                callback.onReceiveValue(null);
            }
        }
        return true;
    }

    /** Returns true for every result of this class, including a late one that is ignored. */
    boolean result(int request, int result, Intent data) {
        if (request < FIRST_REQUEST || request >= FIRST_REQUEST + REQUESTS) return false;
        Request current = pending;
        if (current == null || current.code != request) return true;
        pending = null;
        Uri[] files = null;
        if (result == Activity.RESULT_OK && data != null && alive(current.activity)) {
            try {
                files = read(current, data);
            } catch (RuntimeException malformed) {
                // The picker's answer can fail to unparcel.
            }
        }
        current.callback.onReceiveValue(files);
        return true;
    }

    /** Ends the open request, if any, and closes its picker. Its later result is ignored. */
    void cancel() {
        Request current = pending;
        if (current == null) return;
        pending = null;
        current.activity.finishActivity(current.code);
        current.callback.onReceiveValue(null);
    }

    private static boolean alive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    /** The chosen documents, or null unless all of them are acceptable. */
    private static Uri[] read(Request request, Intent data) {
        if ((data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return null;
        int limit = request.multiple ? MAX_FILES : 1;
        Set<Uri> files = new LinkedHashSet<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            int count = clip.getItemCount();
            if (count > limit) return null;
            for (int i = 0; i < count; i++) {
                Uri file = document(request.activity, clip.getItemAt(i).getUri());
                if (file == null) return null;
                files.add(file);
            }
        }
        // Pickers may repeat a clip item here.
        if (data.getData() != null) {
            Uri file = document(request.activity, data.getData());
            if (file == null) return null;
            files.add(file);
        }
        if (files.isEmpty() || files.size() > limit) return null;
        return files.toArray(new Uri[0]);
    }

    /** A plain copy of the address if it is another app's document that this app may read. */
    private static Uri document(Activity activity, Uri received) {
        if (received == null) return null;
        String text = received.toString();
        if (text.length() > MAX_URI) return null;
        // A received Uri object can hold parts that differ from its text, which WebView uses.
        Uri uri = Uri.parse(text);
        String authority = uri.getAuthority();
        List<String> path = uri.getPathSegments();
        if (!"content".equals(uri.getScheme())
                || authority == null
                || path.size() != 2
                || !"document".equals(path.get(0))
                || uri.getEncodedQuery() != null
                || uri.getEncodedFragment() != null) return null;
        // Documents of another profile have an authority such as 10@com.example.documents.
        String name = authority.substring(authority.lastIndexOf('@') + 1);
        if (name.isEmpty()) return null;
        ProviderInfo provider =
                activity.getPackageManager()
                        .resolveContentProvider(name, PackageManager.ComponentInfoFlags.of(0));
        if (provider != null && activity.getPackageName().equals(provider.packageName)) return null;
        // The flag on the answer is only a claim. The system knows what was really granted.
        if (activity.checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                != PackageManager.PERMISSION_GRANTED) return null;
        return uri;
    }

    /** The page's accept list as MIME types. Empty means that every type is offered. */
    private static String[] types(String[] accepted) {
        Set<String> types = new LinkedHashSet<>();
        if (accepted == null || accepted.length > MAX_TYPES) return new String[0];
        for (String entry : accepted) {
            if (entry == null) continue;
            String type = entry.trim().toLowerCase(Locale.ROOT);
            if (type.isEmpty()) continue;
            if (type.startsWith("."))
                type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(type.substring(1));
            // The list is a hint. Offer everything rather than hide a file the page wants.
            if (type == null
                    || !type.matches(
                            "[a-z0-9][a-z0-9!#$&^_.+-]{0,63}/([*]|[a-z0-9!#$&^_.+-]{1,127})"))
                return new String[0];
            types.add(type);
        }
        return types.toArray(new String[0]);
    }
}
