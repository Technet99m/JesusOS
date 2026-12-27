package org.jesusos.assistant;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.Arrays;

/**
 * Takes one text or one file out of a share. A file is only read through the temporary grant that
 * came with it, into memory, on its own thread. The provider belongs to another app, so it may be
 * slow, wrong or gone. Nothing here is logged, because failures can quote names or content.
 */
final class SendToAgentReader {
    private static final int TIMEOUT_MS = 15_000;
    private static final int POLL_MS = 200;
    private static final int MAX_URI = 2048;
    // The phone's T3 service refuses larger pictures.
    private static final int MAX_EDGE = 8192;
    private static final long MAX_PIXELS = 16 << 20;
    private static final int PREVIEW_EDGE = 1024;
    private static final int PREVIEW_TEXT = 4000;

    /** Why a share can't be used, as text for the user. */
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1;

        final int message;

        Refused(int message) {
            super(null, null, false, false);
            this.message = message;
        }
    }

    /** What was shared, complete and in memory. Either {@code text} or a file. */
    static final class Shared {
        final String text;
        final String name, type;
        byte[] data;

        /** What the preview shows of a file, if it can show anything. */
        Bitmap picture;

        String excerpt;
        boolean cut, hidden;

        private Shared(String text, String name, String type, byte[] data) {
            this.text = text;
            this.name = name;
            this.type = type;
            this.data = data;
        }

        boolean file() {
            return text == null;
        }

        void wipe() {
            if (data != null) Arrays.fill(data, (byte) 0);
            data = null;
            if (picture != null) picture.recycle();
            picture = null;
            excerpt = null;
        }
    }

    interface Listener {
        /** Exactly one of the two is set: the share, or why it can't be used. */
        void onRead(Shared shared, int refusal);
    }

    private final Context app;
    private final Uri uri;
    private final String type;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CancellationSignal signal = new CancellationSignal();
    private final Runnable timeout = () -> end(null, R.string.send_to_agent_slow);

    // Main thread only.
    private Listener listener;
    private boolean ended;

    private SendToAgentReader(Context app, Uri uri, String type) {
        this.app = app;
        this.uri = uri;
        this.type = type;
    }

    /** The shared text, or null if this is a file. */
    static Shared text(Intent intent) throws Refused {
        try {
            check(intent);
            if (intent.hasExtra(Intent.EXTRA_STREAM)) return null;
            CharSequence given = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (!SendToAgentInput.TEXT.equals(intent.getType()) || given == null)
                throw new Refused(R.string.send_to_agent_empty);
            // Every kept character needs at least one byte. Hidden ones may be left out.
            if (given.length() > 4 * SendToAgentInput.MAX_SHARED)
                throw new Refused(R.string.send_to_agent_text_long);
            String text = SendToAgentInput.clean(given.toString()).strip();
            if (SendToAgentInput.blank(text)) throw new Refused(R.string.send_to_agent_empty);
            if (!SendToAgentInput.fits(text)) throw new Refused(R.string.send_to_agent_text_long);
            return new Shared(text, null, null, null);
        } catch (RuntimeException malformed) {
            // A hostile sender can supply extras that fail to unparcel.
            throw new Refused(R.string.send_to_agent_unreadable);
        }
    }

    /** Checks the address and the grant of a shared file. Reads nothing yet. */
    static SendToAgentReader file(Activity activity, Intent intent) throws Refused {
        try {
            check(intent);
            Uri supplied = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (supplied == null || supplied.toString().length() > MAX_URI)
                throw new Refused(R.string.send_to_agent_unreadable);
            // Use the same parsed address for validation, grant checks and the read.
            // Separately parcelled parts need not agree with the serialized address.
            Uri uri = Uri.parse(supplied.toString());
            if (!allowed(activity, uri)) throw new Refused(R.string.send_to_agent_unreadable);
            return new SendToAgentReader(activity.getApplicationContext(), uri, intent.getType());
        } catch (RuntimeException malformed) {
            throw new Refused(R.string.send_to_agent_unreadable);
        }
    }

    /** One action, one known type and one item. Anything else could hide what is shared. */
    private static void check(Intent intent) throws Refused {
        if (!Intent.ACTION_SEND.equals(intent.getAction())
                || intent.getData() != null
                || intent.getSelector() != null
                || intent.getType() == null
                || !SendToAgentInput.TYPES.contains(intent.getType()))
            throw new Refused(R.string.send_to_agent_unsupported);
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (text != null && text.length() == 0) text = null;
        Uri stream = null;
        if (intent.hasExtra(Intent.EXTRA_STREAM)) {
            stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            // For example a list of files.
            if (stream == null) throw new Refused(R.string.send_to_agent_one);
        }
        if (stream != null && text != null) throw new Refused(R.string.send_to_agent_one);
        // Android copies the extras into the clip. It must not name anything else.
        ClipData clip = intent.getClipData();
        if (clip == null) return;
        if (clip.getItemCount() != 1) throw new Refused(R.string.send_to_agent_one);
        ClipData.Item item = clip.getItemAt(0);
        CharSequence copy = item.getText();
        if (item.getIntent() != null
                || item.getUri() != null && !item.getUri().equals(stream)
                || copy != null
                        && copy.length() > 0
                        && (text == null || !copy.toString().equals(text.toString())))
            throw new Refused(R.string.send_to_agent_one);
    }

    /**
     * Only a content address that the sending app could read itself and passed on for this share.
     * This app's own access never counts, or a sender could name something it can't open.
     */
    private static boolean allowed(Activity activity, Uri uri) {
        String authority = uri.getAuthority();
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || !uri.isHierarchical()
                || authority == null
                || !authority.equals(uri.getEncodedAuthority())
                || !authority.matches("[A-Za-z0-9_.-]+")
                || uri.getPath() == null
                || uri.getPath().length() < 2) return false;
        String own = activity.getPackageName();
        if (authority.equals(own)
                || authority.startsWith(own + ".")
                || authority.startsWith("org.jesusos.phoneagent")) return false;
        ProviderInfo provider =
                activity.getPackageManager()
                        .resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0));
        if (provider != null && provider.applicationInfo.uid == Process.myUid()) return false;
        int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        // Looks up explicit grants only, not what this app could open anyway.
        if (activity.checkUriPermission(uri, Process.myPid(), Process.myUid(), read)
                != PackageManager.PERMISSION_GRANTED) return false;
        // An older grant may still be there, so also ask whether this sender had access.
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
                || activity.getInitialCaller().checkContentUriPermission(uri, read)
                        == PackageManager.PERMISSION_GRANTED;
    }

    void start(Listener to) {
        listener = to;
        main.postDelayed(timeout, TIMEOUT_MS);
        Thread worker = new Thread(this::run, "send-to-agent");
        worker.setDaemon(true);
        worker.start();
    }

    /** After Android rebuilt the screen. */
    void listen(Listener to) {
        listener = to;
    }

    /** Nothing arrives after this. A provider that ignores it only holds up its own thread. */
    void cancel() {
        ended = true;
        listener = null;
        main.removeCallbacks(timeout);
        signal.cancel();
    }

    private void end(Shared shared, int refusal) {
        Listener to = listener;
        if (ended || to == null) {
            if (shared != null) shared.wipe();
            return;
        }
        cancel();
        to.onRead(shared, refusal);
    }

    private void run() {
        Shared shared = null;
        int refusal = 0;
        try {
            shared = read();
        } catch (Refused reason) {
            refusal = reason.message;
        } catch (IOException
                | RemoteException
                | ErrnoException
                | RuntimeException
                | OutOfMemoryError failed) {
            refusal = R.string.send_to_agent_unreadable;
        }
        Shared result = shared;
        int reason = refusal;
        main.post(() -> end(result, reason));
    }

    // Worker thread

    private Shared read() throws Refused, IOException, RemoteException, ErrnoException {
        // Unstable, so this app survives if the other one crashes.
        try (ContentProviderClient client =
                app.getContentResolver().acquireUnstableContentProviderClient(uri)) {
            if (client == null) throw new IOException();
            String confirmed = client.getType(uri);
            if (confirmed != null && !type.equals(confirmed))
                throw new Refused(R.string.send_to_agent_mismatch);
            String name = describe(client);
            byte[] data;
            try (AssetFileDescriptor file =
                    client.openTypedAssetFileDescriptor(uri, "*/*", null, signal)) {
                if (file == null) throw new IOException();
                data = read(file);
            }
            if (data.length == 0) throw new Refused(R.string.send_to_agent_empty);
            if (!SendToAgentInput.matches(type, data))
                throw new Refused(R.string.send_to_agent_mismatch);
            Shared shared = new Shared(null, SendToAgentInput.name(name, type), type, data);
            preview(shared);
            return shared;
        }
    }

    /** The name is only a label and the size only a hint, so neither has to be there. */
    private String describe(ContentProviderClient client) throws Refused, RemoteException {
        String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        try (Cursor row = client.query(uri, columns, (Bundle) null, signal)) {
            if (row == null || !row.moveToFirst()) return null;
            int size = row.getColumnIndex(OpenableColumns.SIZE);
            if (size >= 0 && !row.isNull(size) && row.getLong(size) > SendToAgentInput.MAX_FILE)
                throw new Refused(R.string.send_to_agent_file_large);
            int name = row.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            return name < 0 ? null : row.getString(name);
        } catch (RuntimeException unsupported) {
            signal.throwIfCanceled();
            return null;
        }
    }

    /** Counts what really arrives, whatever size was declared. */
    private byte[] read(AssetFileDescriptor file) throws Refused, IOException, ErrnoException {
        FileDescriptor in = file.getParcelFileDescriptor().getFileDescriptor();
        int mode = Os.fstat(in).st_mode;
        boolean regular = OsConstants.S_ISREG(mode);
        // Never a folder or a device.
        if (!regular && !OsConstants.S_ISFIFO(mode) && !OsConstants.S_ISSOCK(mode))
            throw new IOException();
        long declared = file.getDeclaredLength();
        if (declared > SendToAgentInput.MAX_FILE)
            throw new Refused(R.string.send_to_agent_file_large);
        if (regular) Os.lseek(in, file.getStartOffset(), OsConstants.SEEK_SET);
        else if (file.getStartOffset() != 0) throw new IOException();
        int limit = declared < 0 ? SendToAgentInput.MAX_FILE + 1 : (int) declared;
        byte[] data = new byte[limit];
        int size = 0;
        try {
            while (size < limit) {
                signal.throwIfCanceled();
                // Waiting in short steps, so a pipe that stays silent can be given up.
                if (!regular && !arrived(in)) continue;
                int n = Os.read(in, data, size, Math.min(limit - size, 32 * 1024));
                if (n <= 0) break;
                size += n;
            }
            if (size > SendToAgentInput.MAX_FILE)
                throw new Refused(R.string.send_to_agent_file_large);
            if (declared >= 0 && size < declared) throw new IOException();
            // A sender can report that it failed halfway.
            if (declared < 0 && !regular) file.getParcelFileDescriptor().checkError();
            return Arrays.copyOf(data, size);
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    private static boolean arrived(FileDescriptor in) throws ErrnoException {
        StructPollfd wait = new StructPollfd();
        wait.fd = in;
        wait.events = (short) OsConstants.POLLIN;
        return Os.poll(new StructPollfd[] {wait}, POLL_MS) > 0;
    }

    /** A PDF isn't opened on the phone. Only its name, type and size are shown. */
    private void preview(Shared shared) throws Refused {
        signal.throwIfCanceled();
        if (SendToAgentInput.TEXT.equals(type)) {
            String text = SendToAgentInput.decode(shared.data);
            String shown = SendToAgentInput.clean(text);
            shared.hidden = !shown.equals(text.replace("\r\n", "\n").replace('\r', '\n'));
            shared.excerpt = SendToAgentInput.head(shown, PREVIEW_TEXT);
            shared.cut = shared.excerpt.length() < shown.length();
        } else if (!SendToAgentInput.PDF.equals(type)) {
            int[] refusal = {R.string.send_to_agent_mismatch};
            try {
                shared.picture =
                        ImageDecoder.decodeBitmap(
                                ImageDecoder.createSource(shared.data),
                                (decoder, info, source) -> refusal[0] = prepare(decoder, info));
            } catch (IOException | IllegalStateException damaged) {
                throw new Refused(R.string.send_to_agent_mismatch);
            }
            if (refusal[0] != 0) {
                shared.wipe();
                throw new Refused(refusal[0]);
            }
        }
    }

    /** Returns why the picture can't be used, or 0. Whatever its size, little is decoded. */
    private int prepare(ImageDecoder decoder, ImageDecoder.ImageInfo info) {
        int width = info.getSize().getWidth(), height = info.getSize().getHeight();
        int edge = Math.max(width, height);
        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        decoder.setTargetSampleSize(Math.max(1, (edge + PREVIEW_EDGE - 1) / PREVIEW_EDGE));
        if (!type.equals(info.getMimeType())) return R.string.send_to_agent_mismatch;
        return edge > MAX_EDGE || (long) width * height > MAX_PIXELS
                ? R.string.send_to_agent_picture_large
                : 0;
    }
}
