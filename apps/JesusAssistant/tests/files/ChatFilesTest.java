package org.jesusos.assistant;

import android.app.Activity;
import android.app.ApplicationPackageManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.BadParcelableException;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Runs the real Android value classes. The screen, package manager and grants are fakes. */
public final class ChatFilesTest {
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final String DOC = "content://com.example.documents/document/";
    private static final int ONE = WebChromeClient.FileChooserParams.MODE_OPEN;
    private static final int MANY = WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;

    /** Created without a constructor, which would need a device. Fields start out empty. */
    public static class Screen extends Activity {
        Set<String> granted;
        List<Integer> codes, closed;
        Intent sent;
        boolean finishing, missing;

        @Override
        public void startActivityForResult(Intent intent, int code) {
            if (missing) throw new ActivityNotFoundException();
            sent = intent;
            codes.add(code);
        }

        @Override
        public void finishActivity(int code) {
            closed.add(code);
        }

        @Override
        public boolean isFinishing() {
            return finishing;
        }

        @Override
        public boolean isDestroyed() {
            return false;
        }

        @Override
        public String getPackageName() {
            return "org.jesusos.assistant";
        }

        @Override
        public PackageManager getPackageManager() {
            return make(Packages.class);
        }

        @Override
        public int checkCallingOrSelfUriPermission(Uri uri, int modes) {
            return modes == READ && granted.contains(uri.toString()) ? 0 : -1;
        }
    }

    public static class Packages extends ApplicationPackageManager {
        Packages() {
            super(null, null);
        }

        @Override
        public ProviderInfo resolveContentProvider(String name, ComponentInfoFlags flags) {
            if (!name.startsWith("org.jesusos.assistant")) return null;
            ProviderInfo info = make(ProviderInfo.class);
            info.packageName = "org.jesusos.assistant";
            return info;
        }
    }

    private static final class Params extends WebChromeClient.FileChooserParams {
        final int mode;
        final String[] types;

        Params(int mode, String... types) {
            this.mode = mode;
            this.types = types;
        }

        @Override
        public int getMode() {
            return mode;
        }

        @Override
        public String[] getAcceptTypes() {
            return types;
        }

        @Override
        public boolean isCaptureEnabled() {
            return true;
        }

        @Override
        public CharSequence getTitle() {
            return null;
        }

        @Override
        public String getFilenameHint() {
            return null;
        }

        @Override
        public Intent createIntent() {
            throw new AssertionError("The page must not choose the intent");
        }
    }

    private static final class Answer implements ValueCallback<Uri[]> {
        int count;
        Uri[] files;

        @Override
        public void onReceiveValue(Uri[] value) {
            count++;
            files = value;
        }
    }

    private static <T> T make(Class<T> type) {
        try {
            Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            Field field = unsafe.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return type.cast(
                    unsafe.getMethod("allocateInstance", Class.class)
                            .invoke(field.get(null), type));
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static Screen screen() {
        Screen screen = make(Screen.class);
        screen.granted = new HashSet<>();
        screen.codes = new ArrayList<>();
        screen.closed = new ArrayList<>();
        return screen;
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static Intent picked(int flags, String data, String... clip) {
        Intent intent = new Intent().setFlags(flags);
        if (data != null) intent.setData(Uri.parse(data));
        ClipData items = null;
        for (String uri : clip) {
            ClipData.Item item = new ClipData.Item(Uri.parse(uri));
            if (items == null) items = new ClipData("", new String[] {"*/*"}, item);
            else items.addItem(item);
        }
        if (items != null) intent.setClipData(items);
        return intent;
    }

    /** Grants every address unless told otherwise, and returns what the page would receive. */
    private static Uri[] choose(int mode, boolean grant, int result, Intent data) {
        Screen screen = screen();
        if (grant && data != null) {
            screen.granted.add(String.valueOf(data.getData()));
            ClipData clip = data.getClipData();
            for (int i = 0; clip != null && i < clip.getItemCount(); i++)
                screen.granted.add(String.valueOf(clip.getItemAt(i).getUri()));
        }
        ChatFiles files = new ChatFiles();
        Answer answer = new Answer();
        check(files.open(screen, answer, new Params(mode)));
        check(answer.count == 0);
        check(files.result(screen.codes.get(0), result, data));
        check(files.result(screen.codes.get(0), result, data));
        files.cancel();
        check(answer.count == 1);
        return answer.files;
    }

    private static Uri[] choose(int mode, Intent data) {
        return choose(mode, true, Activity.RESULT_OK, data);
    }

    private static void selections() {
        Uri[] one = choose(ONE, picked(READ, DOC + "a"));
        check(one.length == 1 && one[0].toString().equals(DOC + "a"));
        check(choose(ONE, picked(READ, null, DOC + "a")).length == 1);
        check(choose(ONE, picked(READ, DOC + "a", DOC + "a")).length == 1);
        check(choose(MANY, picked(READ, DOC + "a", DOC + "a", DOC + "b")).length == 2);
        check(choose(MANY, picked(READ, "content://10@com.example/document/a")).length == 1);
        check(choose(ONE, picked(READ, null, DOC + "a", DOC + "b")) == null);
        check(choose(ONE, picked(READ, DOC + "a", DOC + "b")) == null);
        check(choose(ONE, picked(0, DOC + "a")) == null);
        check(choose(ONE, picked(Intent.FLAG_GRANT_WRITE_URI_PERMISSION, DOC + "a")) == null);
        check(choose(ONE, picked(READ, null)) == null);
        check(choose(ONE, null) == null);
        check(choose(ONE, false, Activity.RESULT_OK, picked(READ, DOC + "a")) == null);
        check(choose(ONE, true, Activity.RESULT_CANCELED, picked(READ, DOC + "a")) == null);

        String[] full = new String[ChatFiles.MAX_FILES + 1];
        for (int i = 0; i < full.length; i++) full[i] = DOC + i;
        check(choose(MANY, picked(READ, null, full)) == null);
        String[] most = Arrays.copyOf(full, ChatFiles.MAX_FILES);
        check(choose(MANY, picked(READ, null, most)).length == ChatFiles.MAX_FILES);
        check(choose(MANY, picked(READ, DOC + "extra", most)) == null);

        Intent text = new Intent().setFlags(READ);
        text.setClipData(ClipData.newPlainText("", "x"));
        check(choose(MANY, text) == null);
        // A malformed answer can throw on access.
        check(
                choose(
                                ONE,
                                false,
                                Activity.RESULT_OK,
                                new Intent() {
                                    @Override
                                    public ClipData getClipData() {
                                        throw new BadParcelableException("");
                                    }
                                }.setFlags(READ))
                        == null);
    }

    private static void addresses() {
        for (String bad :
                new String[] {
                    "file:///data/data/org.jesusos.assistant/shared_prefs/x.xml",
                    "https://example.org/document/a",
                    "CONTENT://com.example.documents/document/a",
                    "content:com.example.documents/document/a",
                    "content:///document/a",
                    "content://10@/document/a",
                    "content://com.example.documents",
                    "content://com.example.documents/files/a",
                    "content://com.example.documents/tree/a/document/a",
                    DOC + "a?x=1",
                    DOC + "a#x",
                    DOC + "a".repeat(4096),
                    "content://org.jesusos.assistant.ask/document/a",
                    "content://0@org.jesusos.assistant.ask/document/a",
                    "content://org%2Ejesusos.assistant.ask/document/a"
                }) {
            check(choose(ONE, picked(READ, bad)) == null);
            check(choose(MANY, picked(READ, null, DOC + "good", bad)) == null);
        }
    }

    private static void requests() {
        Screen screen = screen();
        ChatFiles files = new ChatFiles();
        Answer first = new Answer(), second = new Answer(), third = new Answer();
        Intent data = picked(READ, DOC + "a");
        screen.granted.add(DOC + "a");
        check(!files.result(1, Activity.RESULT_OK, data));
        check(!files.open(screen, null, new Params(ONE)));
        check(files.open(screen, first, new Params(ONE)));
        check(files.open(screen, second, new Params(ONE)));
        check(second.count == 1 && second.files == null && screen.codes.size() == 1);
        check(!files.result(1, Activity.RESULT_OK, data) && first.count == 0);

        files.cancel();
        files.cancel();
        check(first.count == 1 && first.files == null && screen.closed.equals(screen.codes));
        check(files.open(screen, third, new Params(ONE)));
        check(!screen.codes.get(0).equals(screen.codes.get(1)));
        // The late answer of the cancelled picker reaches neither page.
        check(files.result(screen.codes.get(0), Activity.RESULT_OK, data));
        check(first.count == 1 && third.count == 0);
        screen.finishing = true;
        check(files.result(screen.codes.get(1), Activity.RESULT_OK, data));
        check(third.count == 1 && third.files == null);
        Answer late = new Answer();
        check(files.open(screen, late, new Params(ONE)) && late.count == 1);

        // A new screen does not reuse the codes of an earlier one.
        Screen next = screen();
        check(new ChatFiles().open(next, new Answer(), new Params(ONE)));
        check(!screen.codes.contains(next.codes.get(0)) && next.codes.get(0) >>> 14 == 1);

        // The page may ask again while it receives an answer.
        Screen again = screen();
        ChatFiles nested = new ChatFiles();
        Answer inner = new Answer();
        check(
                nested.open(
                        again,
                        value -> nested.open(again, inner, new Params(ONE)),
                        new Params(ONE)));
        check(nested.result(again.codes.get(0), Activity.RESULT_CANCELED, null));
        check(again.codes.size() == 2 && inner.count == 0);

        Screen none = screen();
        none.missing = true;
        Answer missing = new Answer();
        ChatFiles unavailable = new ChatFiles();
        check(unavailable.open(none, missing, new Params(ONE)) && missing.count == 1);
        none.missing = false;
        check(unavailable.open(none, new Answer(), new Params(ONE)) && none.codes.size() == 1);
    }

    private static Intent sent(int mode, String... types) {
        Screen screen = screen();
        check(new ChatFiles().open(screen, new Answer(), new Params(mode, types)));
        return screen.sent;
    }

    private static void intents() {
        Intent one = sent(ONE, "image/*", " Application/PDF ", "", null);
        check(Intent.ACTION_OPEN_DOCUMENT.equals(one.getAction()) && one.getFlags() == 0);
        check(one.hasCategory(Intent.CATEGORY_OPENABLE) && "*/*".equals(one.getType()));
        check(!one.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, true));
        check(
                String.join(" ", one.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                        .equals("image/* application/pdf"));
        check(sent(MANY).getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
        check(!sent(ONE, "image/png", "nonsense").hasExtra(Intent.EXTRA_MIME_TYPES));
        check(!sent(ONE, (String[]) null).hasExtra(Intent.EXTRA_MIME_TYPES));
        check(!sent(ONE, new String[65]).hasExtra(Intent.EXTRA_MIME_TYPES));
        for (int mode : new int[] {2, 3, -1}) check(sent(mode) == null);
    }

    public static void main(String[] args) {
        selections();
        addresses();
        requests();
        intents();
        System.out.println("Chat file checks passed");
    }
}
