package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.MediaStore;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Picks one synthetic image for the assistant's image screen with the system photo picker, reviews
 * it without its source, then cancels and removes it. Nothing is ever approved.
 *
 * <p>The host opens the assistant first, on a fresh emulator with no photos. The image is the only
 * file this creates, and it is deleted on exit. The screen is read only through its accessibility
 * tree and never as pixels.
 */
public final class PickerTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final String PICKER = "com.android.providers.media.module";
    private static final String PICKER_ACTIVITY =
            "com.android.providers.media.photopicker.PhotoPickerActivity";

    /** The only assistant controls this may press. Confirm must never be one of them. */
    private static final Set<String> BUTTONS =
            Set.of(
                    "visual_open",
                    "visual_pick",
                    "visual_source",
                    "visual_review",
                    "visual_cancel",
                    "visual_remove");

    // Keep these the same as JesusAssistant's res/values/visual.xml.
    private static final String PREVIEW_TITLE = "Ask about an image";
    private static final String REVIEW_TITLE = "Send this to render-farm?";
    // The assistant uses these only for an image it recognized as the lab's.
    private static final String LAB_IMAGE = "Color test image to send, enlarged";
    private static final String LAB_CAPTION =
            "This is the whole image that would be sent: 150 \u00d7 60 pixels, shown enlarged."
                    + " The rest of the original is left out.";
    private static final String SOURCE = "Include source: System photo picker";
    private static final String INSTRUCTION = "Name the colors from left to right.";
    private static final String DESTINATION = "T3 Code / render-farm / JesusOS Lab";
    private static final String REMOVED = "Image and source removed.";

    private String phase;
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private ContentResolver resolver;
    private Uri image;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phase = arguments == null ? null : arguments.getString("phase");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 70_000;
            try {
                setUp();
                stage = phase;
                picker();
            } finally {
                deleteImage();
            }
            result.putString("passed", phase);
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents or exception messages.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (getClass().getName().equals(frame.getClassName())
                        && !"require".equals(frame.getMethodName())
                        && !"await".equals(frame.getMethodName())
                        && !"reveal".equals(frame.getMethodName())
                        && !"tap".equals(frame.getMethodName())) {
                    line = Math.max(0, frame.getLineNumber());
                    break;
                }
            }
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line);
        }
        finish(code, result);
    }

    private void picker() throws Exception {
        createImage();
        tap("visual_open", "Image lab");
        await(6_000, () -> emptyShows(""));
        tap("visual_pick", "Pick photo");
        pickOnlyPhoto();

        await(15_000, () -> previewShows(true));
        checkRequest();
        tap("visual_source", SOURCE);
        await(6_000, () -> previewShows(false));

        tap("visual_review", "Review");
        await(6_000, this::reviewShows);
        settle();
        checkRequest();
        reveal("visual_destination");
        require(reviewShows());
        tap("visual_cancel", "Cancel");
        await(6_000, () -> previewShows(false));

        tap("visual_remove", "Remove image");
        await(6_000, () -> emptyShows(REMOVED));
        back();
        // A queued request would show its status when the image screen opens again.
        tap("visual_open", "Image lab");
        await(6_000, () -> emptyShows(""));
        settle();
        require(emptyShows(""));
        back();
    }

    /** Saves five shuffled colors on white, in the exact layout the assistant recognizes. */
    private void createImage() throws Exception {
        List<Integer> colors =
                Arrays.asList(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW, Color.MAGENTA);
        Collections.shuffle(colors);
        int[] pixels = new int[420 * 240];
        Arrays.fill(pixels, Color.WHITE);
        for (int y = 60; y < 180; y++) {
            for (int x = 60; x < 360; x++) pixels[y * 420 + x] = colors.get((x - 60) / 60);
        }
        Bitmap bitmap = Bitmap.createBitmap(pixels, 420, 240, Bitmap.Config.ARGB_8888);

        ContentValues values = new ContentValues();
        values.put(
                MediaStore.MediaColumns.DISPLAY_NAME, "jesusos-lab-" + UUID.randomUUID() + ".png");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        image =
                resolver.insert(
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                        values);
        require(image != null);
        try (OutputStream out = resolver.openOutputStream(image)) {
            require(out != null && bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
        values.clear();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        require(resolver.update(image, values, null, null) == 1);
    }

    /** Deletes only the image this run created. */
    private void deleteImage() {
        if (image == null) return;
        String running = stage;
        stage = "cleanup";
        require(resolver.delete(image, null, null) == 1);
        image = null;
        stage = running;
    }

    /** Picking one photo returns it at once, because the assistant asks for a single image. */
    private void pickOnlyPhoto() {
        await(20_000, () -> onlyPhoto() != null);
        settle();
        AccessibilityNodeInfo photo = onlyPhoto();
        guard();
        require(photo != null && PICKER.equals(activePackage()));
        require(photo.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    /** Returns the picker's photo, or null if it shows none, several or anything else. */
    private AccessibilityNodeInfo onlyPhoto() {
        List<AccessibilityNodeInfo> thumbnails = nodes(PICKER, "icon_thumbnail");
        if (thumbnails.size() != 1) return null;
        // The thumbnail has no label. The grid cell around it is labeled and handles the click.
        AccessibilityNodeInfo cell = thumbnails.get(0);
        for (int i = 0; i < 6 && cell != null && !cell.isClickable(); i++) cell = cell.getParent();
        if (cell == null || !cell.isClickable() || !cell.isEnabled()) return null;
        if (!cell.isVisibleToUser() || !PICKER.contentEquals(string(cell.getPackageName()))) {
            return null;
        }
        if (!string(cell.getContentDescription()).toString().startsWith("Photo taken on ")) {
            return null;
        }
        AccessibilityWindowInfo window = cell.getWindow();
        return window != null && window.isFocused() ? cell : null;
    }

    /** Leaves the image screen, which must return to the assistant. */
    private void back() {
        settle();
        guard();
        require(APP.equals(activePackage()) && node("visual_title") != null);
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
        await(
                6_000,
                () ->
                        node("visual_title") == null
                                && tappable("visual_open", "Image lab") != null
                                && APP.equals(activePackage()));
    }

    /** Matches the image screen with no image, source, review or request. */
    private boolean emptyShows(String notice) {
        return APP.equals(activePackage())
                && has("visual_title", PREVIEW_TITLE)
                && has("visual_notice", notice)
                && has("visual_pick", "Pick photo")
                && node("visual_empty") != null
                && node("visual_image") == null
                && node("visual_source") == null
                && node("visual_review") == null
                && node("visual_confirm") == null
                && node("visual_status") == null;
    }

    private boolean previewShows(boolean withSource) {
        return requestShows(PREVIEW_TITLE, withSource)
                && node("visual_review") != null
                && node("visual_confirm") == null
                && node("visual_cancel") == null
                && node("visual_destination") == null;
    }

    /** Matches a review that leaves the source out. */
    private boolean reviewShows() {
        return requestShows(REVIEW_TITLE, false)
                && node("visual_review") == null
                && node("visual_confirm") != null
                && node("visual_cancel") != null
                && has("visual_destination", DESTINATION);
    }

    /** Matches an unsent lab image from the picker, with no notice. */
    private boolean requestShows(String title, boolean withSource) {
        if (!APP.equals(activePackage()) || !has("visual_title", title)) return false;
        AccessibilityNodeInfo source = node("visual_source");
        return source != null
                && SOURCE.equals(text(source))
                && source.isCheckable()
                && source.isChecked() == withSource
                && has("visual_caption", LAB_CAPTION)
                && has("visual_instruction", INSTRUCTION)
                && node("visual_image") != null
                && node("visual_notice") == null
                && node("visual_status") == null;
    }

    private void checkRequest() {
        reveal("visual_image");
        AccessibilityNodeInfo shown = node("visual_image");
        require(shown != null && shown.isVisibleToUser());
        require("android.widget.ImageView".contentEquals(string(shown.getClassName())));
        require(LAB_IMAGE.contentEquals(string(shown.getContentDescription())));
        Rect bounds = new Rect();
        shown.getBoundsInScreen(bounds);
        require(!bounds.isEmpty());
        reveal("visual_source");
        reveal("visual_instruction");
    }

    private void setUp() throws Exception {
        require("picker".equals(phase));
        Context self = getTargetContext();
        require(SELF.equals(self.getPackageName()));
        require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(Build.VERSION.SDK_INT == 37 && "userdebug".equals(Build.TYPE));
        require("lineage_sdk_phone_x86_64".equals(Build.PRODUCT));
        require("LineageOS Android SDK built for x86_64".equals(Build.MODEL));
        require("emu64x".equals(Build.DEVICE) && "x86_64".equals(Build.SUPPORTED_ABIS[0]));
        PackageManager packages = self.getPackageManager();
        PackageInfo info = packages.getPackageInfo(SELF, PackageManager.GET_PERMISSIONS);
        require(info.requestedPermissions == null || info.requestedPermissions.length == 0);
        // The same intent the assistant sends must open the system's own picker.
        ResolveInfo picker =
                packages.resolveActivity(
                        new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"),
                        PackageManager.MATCH_DEFAULT_ONLY);
        require(picker != null && PICKER.equals(picker.activityInfo.packageName));
        require(PICKER_ACTIVITY.equals(picker.activityInfo.name));
        require((picker.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
        resolver = self.getContentResolver();
        users = self.getSystemService(UserManager.class);
        lock = self.getSystemService(KeyguardManager.class);
        guard();
        LocaleList locales = self.getResources().getConfiguration().getLocales();
        require("en".equals(locales.get(0).getLanguage()));
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo service = ui.getServiceInfo();
        service.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(service);
    }

    private void guard() {
        require(SystemClock.elapsedRealtime() < deadline);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        require(!lock.isKeyguardLocked() && !lock.isDeviceLocked());
        require(!lock.isKeyguardSecure() && !lock.isDeviceSecure());
    }

    /** Clicks one allowed control, identified by its ID and label, scrolling to it if needed. */
    private void tap(String id, String label) {
        require(BUTTONS.contains(id));
        // The assistant ignores its buttons until the window has input focus.
        await(6_000, () -> tappable(id, label) != null);
        settle();
        AccessibilityNodeInfo button = tappable(id, label);
        guard();
        require(button != null && APP.equals(activePackage()));
        require(button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private AccessibilityNodeInfo tappable(String id, String label) {
        AccessibilityNodeInfo button = node(id);
        if (!onScreen(button) || !button.isEnabled() || !button.isClickable()) return null;
        if (!label.equals(text(button))) return null;
        AccessibilityWindowInfo window = button.getWindow();
        return window != null && window.isFocused() ? button : null;
    }

    private void reveal(String id) {
        await(6_000, () -> onScreen(node(id)));
    }

    /** Asks for a hidden node to be scrolled into view. The caller looks again. */
    private static boolean onScreen(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isVisibleToUser()) return true;
        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        return false;
    }

    /** Matches the whole text, even if the node is scrolled out of view. Missing nodes are "". */
    private boolean has(String id, String expected) {
        return expected.equals(text(node(id)));
    }

    /** Returns the assistant's one node with this ID, or null. Views that are gone have no node. */
    private AccessibilityNodeInfo node(String id) {
        List<AccessibilityNodeInfo> found = nodes(APP, id);
        require(found.size() <= 1);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Returns every node with this ID in one app's windows, even those scrolled out of view. */
    private List<AccessibilityNodeInfo> nodes(String app, String id) {
        ui.clearCache();
        List<AccessibilityNodeInfo> queue = new ArrayList<>();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && app.contentEquals(string(root.getPackageName()))) queue.add(root);
        }
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            require(i < 500);
            AccessibilityNodeInfo node = queue.get(i);
            if ((app + ":id/" + id).equals(node.getViewIdResourceName())) {
                require(app.contentEquals(string(node.getPackageName())));
                found.add(node);
            }
            for (int child = 0; child < node.getChildCount(); child++) {
                AccessibilityNodeInfo next = node.getChild(child);
                if (next != null) queue.add(next);
            }
        }
        return found;
    }

    private String activePackage() {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        return root == null ? null : string(root.getPackageName()).toString();
    }

    private static String text(AccessibilityNodeInfo node) {
        return node == null ? "" : string(node.getText()).toString();
    }

    private static CharSequence string(CharSequence value) {
        return value == null ? "" : value;
    }

    private void await(long timeoutMs, BooleanSupplier ready) {
        long until = SystemClock.elapsedRealtime() + timeoutMs;
        while (true) {
            guard();
            if (ready.getAsBoolean()) return;
            require(SystemClock.elapsedRealtime() < until);
            SystemClock.sleep(100);
        }
    }

    private void settle() {
        try {
            ui.waitForIdle(300, 3_000);
        } catch (TimeoutException busy) {
            // Unrelated windows may keep changing. Every caller checks the state it needs.
        }
    }

    private static void require(boolean pass) {
        if (!pass) throw new AssertionError();
    }
}
