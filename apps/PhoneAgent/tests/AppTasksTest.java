package org.jesusos.phoneagent;

public final class AppTasksTest {
    private static final String CONTACTS = "com.android.contacts", BROWSER = "org.example.browser";
    private static final String FILES = "com.android.documentsui";

    private static String window(String title, int id, int task, String type) {
        return "AccessibilityWindowInfo[title="
                + title
                + ", displayId=0, id="
                + id
                + ", taskId="
                + task
                + ", type="
                + type
                + ", layer=0, region=SkRegion((0,0,720,1280)), bounds=Rect(0, 0 - 720, 1280),"
                + " focused=true, active=true, pictureInPicture=false, transitionTime=94609,"
                + " hasParent=false, isAnchored=false, hasChildren=false]";
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        String app = "TYPE_APPLICATION";
        check(AppTasks.id(window("Pick a photo", 129, 9, app), 129) == 9);
        check(AppTasks.id(window("null", 129, -1, app), 129) == AppTasks.NONE);
        check(AppTasks.id(window("Home", 129, 9, app), 130) == AppTasks.NONE);
        check(AppTasks.id(window("Home", 129, 9, "TYPE_SYSTEM"), 129) == AppTasks.NONE);
        check(AppTasks.id("AccessibilityWindowInfo[title=Home, id=129]", 129) == AppTasks.NONE);
        // A window title can't claim another task.
        String fake = "x, displayId=0, id=129, taskId=4, type=TYPE_APPLICATION, layer=0]\n";
        check(AppTasks.id(window(fake, 129, 9, app), 129) == 9);
        check(AppTasks.id(window(fake, 129, -1, app), 129) == AppTasks.NONE);
        check(AppTasks.id(window(fake, 129, 9, "TYPE_SYSTEM"), 129) == AppTasks.NONE);
        String removed = window(fake, 129, 9, app).replace(", taskId=9", "");
        check(AppTasks.id(removed, 129) == AppTasks.NONE);

        AppTasks tasks = new AppTasks();
        check(!tasks.owns(CONTACTS, 9));
        tasks.opened(CONTACTS, 9);
        check(tasks.owns(CONTACTS, 9) && !tasks.owns(CONTACTS, 10) && !tasks.owns(BROWSER, 9));
        // A handoff can put another app in front of this task. It doesn't take it over.
        tasks.opened(BROWSER, 9);
        check(tasks.owns(CONTACTS, 9) && !tasks.owns(BROWSER, 9));
        tasks.opened(BROWSER, AppTasks.NONE);
        check(!tasks.owns(BROWSER, AppTasks.NONE) && !tasks.owns(null, 9));

        // The owned task is not enough. Files must have been seen in it, and still be a picker.
        check(tasks.front(CONTACTS, FILES, true, 9, 3) == AppTasks.Front.HANDOFF);
        check(tasks.front(CONTACTS, FILES, true, 9, 9) == AppTasks.Front.WINDOW);
        tasks.handedOff(FILES, 9);
        check(tasks.owns(CONTACTS, 9) && !tasks.owns(FILES, 9));
        check(tasks.front(CONTACTS, FILES, true, 9, 3) == AppTasks.Front.RESUMED);
        check(tasks.front(CONTACTS, FILES, true, 9, AppTasks.NONE) == AppTasks.Front.RESUMED);
        // Relaunching the app from its own picker leaves the same task in front.
        check(tasks.front(CONTACTS, FILES, true, 9, 9) == AppTasks.Front.RESUMED);
        check(tasks.front(CONTACTS, FILES, false, 9, 3) == AppTasks.Front.HANDOFF);
        check(tasks.front(CONTACTS, FILES, false, 9, 9) == AppTasks.Front.WINDOW);
        check(tasks.front(CONTACTS, BROWSER, true, 9, 3) == AppTasks.Front.HANDOFF);
        // Files stays in front when another app is slow to open or fails.
        check(tasks.front(BROWSER, FILES, true, 9, 9) == AppTasks.Front.WINDOW);
        check(tasks.front(BROWSER, FILES, true, 9, 3) == AppTasks.Front.HANDOFF);
        // Seen in one task doesn't count for another, even with the same owner.
        tasks.opened(CONTACTS, 10);
        check(tasks.front(CONTACTS, FILES, true, 10, 3) == AppTasks.Front.HANDOFF);
        // Unknown and missing tasks.
        tasks.handedOff(FILES, 11);
        tasks.handedOff(FILES, AppTasks.NONE);
        check(tasks.front(CONTACTS, FILES, true, 11, 3) == AppTasks.Front.HANDOFF);
        check(tasks.front(CONTACTS, FILES, true, 11, AppTasks.NONE) == AppTasks.Front.HANDOFF);
        check(tasks.front(CONTACTS, FILES, true, 11, 11) == AppTasks.Front.WINDOW);
        check(tasks.front(CONTACTS, FILES, true, AppTasks.NONE, 3) == AppTasks.Front.WINDOW);
        for (int i = 100; i < 164; i++) tasks.opened(BROWSER, i);
        check(!tasks.owns(CONTACTS, 9) && tasks.owns(BROWSER, 163));
        check(tasks.front(CONTACTS, FILES, true, 9, 3) == AppTasks.Front.HANDOFF);
        resumePhotoPicker();
        System.out.println("App task checks passed");
    }

    private static void resumePhotoPicker() {
        String gallery = "org.lineageos.glimpse";
        AppTasks tasks = new AppTasks();
        tasks.opened(CONTACTS, 4);
        tasks.handedOff(gallery, 4);
        tasks.opened(FILES, 5);
        check(tasks.front(CONTACTS, gallery, true, 4, 5) == AppTasks.Front.RESUMED);
        // A Files dialog ended the run. A later request can still identify the unfinished
        // Contacts photo picker. Merely opening Files did not establish it as that picker.
        check(tasks.front(CONTACTS, gallery, true, 4, AppTasks.NONE) == AppTasks.Front.RESUMED);
        check(tasks.front(CONTACTS, FILES, true, 4, AppTasks.NONE) == AppTasks.Front.HANDOFF);
        check(tasks.front(FILES, gallery, true, 5, 4) == AppTasks.Front.HANDOFF);
        check(tasks.front(CONTACTS, gallery, false, 4, 5) == AppTasks.Front.HANDOFF);
        // A new service instance cannot inherit the old task association.
        check(new AppTasks().front(CONTACTS, gallery, true, 4, 5) == AppTasks.Front.HANDOFF);
    }
}
