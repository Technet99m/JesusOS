package org.jesusos.phoneagent;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.os.UserManager;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs the real broker and package actions on the host, with fakes for Android and the user. */
public final class PackageActionsTest {
    private static final String NOTES = "com.example.notes";
    private static final String V1 = apk(1, "a"), V2 = apk(2, "a");

    private static ActionBroker broker;
    private static String answer; // Null approves.
    private static AskFirst.Ask asked;
    private static Runnable meanwhile;
    private static boolean active, lit, opened;

    public static void main(String[] args) throws Exception {
        Context.files = Files.createTempDirectory("apk-stage").toFile();
        staging();
        install();
        permissions();
        update();
        refusedByUser();
        changedTarget();
        refusedTargets();
        android();
        foreground();
        late();
        uninstall();
        handoff();
        hidden();
        screens();
        reads();
        restart();
        System.out.println("Package action checks passed");
    }

    private static void staging() throws Exception {
        reset();
        JSONObject staged = result(put(V1));
        same(NOTES, staged.getString("package"));
        same(1L, staged.getLong("versionCode"));
        same(hash(V1), staged.getString("sha256"));
        same(hash("a"), staged.getString("signer"));
        same("[\"camera\",\"write settings\"]", staged.getJSONArray("sensitive").toString());
        same(true, staged.isNull("replaces"));
        same(0, PackageManager.installed.size());
        same(0, Context.files.list().length);
        same(1, PackageInstaller.sessions.size());

        reset();
        error("damaged", put(V1, V1.length(), hash(V2)));
        error("invalid_app", put("not an app"));
        error("invalid_app", put(apk(1, "")));
        error("incompatible", put(NOTES + ";1;1.0;Notes;a;99;"));
        cut(V1, V1.length() + 1);
        same(0, PackageInstaller.sessions.size());
        same(0, Context.files.list().length);

        // None of these may even ask for the file.
        opened = false;
        error("too_large", put("", ApkStage.MAX_BYTES + 1, hash("")));
        error("too_large", put("", 0, hash("")));
        error("invalid", put(V1, V1.length(), "1234"));
        UserManager.restriction = UserManager.DISALLOW_INSTALL_APPS;
        error("blocked", put(V1));
        UserManager.restriction = null;
        active = false;
        error("locked", put(V1));
        active = true;
        PackageManager.allowed = false;
        JSONObject missing = error("needs_consent", put(V1));
        same("install_apps", missing.getJSONArray("consents").getJSONObject(0).get("consent"));
        same(false, opened);
        error("needs_consent", request("packages.install", "stage", "x"));
        PackageManager.allowed = true;
        error("no_file", run("packages.stage", "file", "notes.apk"));
        for (int i = 0; i < 4; i++) result(put(V1));
        opened = false;
        error("busy", put(V1));
        same(false, opened);
        SystemClock.advance(ApkStage.LIFE_MS);
        same(0, PackageInstaller.sessions.size());
        error("unknown", put(V1, V1.length(), hash(V1), "packages.install"));
    }

    private static void install() throws Exception {
        reset();
        String stage = stage(V1);
        // Only the operation that can ask may install. The agent cannot pick the cheaper way.
        error("approval_required", run("packages.install", "stage", stage));
        same(null, asked);
        JSONObject started = result(request("packages.install", "stage", stage));
        same(AskFirst.APP, asked.kind);
        same("Install Notes?", asked.title);
        same("Notes (com.example.notes)", asked.app);
        for (String part :
                new String[] {
                    "Package: com.example.notes",
                    "Version: 1.0 (1)",
                    "File from the agent: notes.apk",
                    "SHA-256: " + hash(V1),
                    "Signed by: " + hash("a"),
                    "Sensitive Android permissions: camera, write settings",
                }) {
            if (!asked.text.contains(part)) throw new AssertionError(part);
        }
        same("pending", started.get("state"));
        same(1, PackageInstaller.committed);
        String operation = started.getString("operation");

        // One approval is good for one install, and a second app has to wait for the first.
        String other = stage(V2);
        asked = null;
        error("busy", request("packages.install", "stage", stage));
        error("busy", request("packages.install", "stage", other));
        same(null, asked);
        ApkStage.discard(new Context(), other);

        PackageInstaller.ask();
        same("com.android.packageinstaller/Confirm", shown().component.name);
        same("confirming", state(operation));
        PackageInstaller.install();
        same("installed", state(operation));
        PackageInstaller.tell(PackageInstaller.STATUS_FAILURE);
        same("installed", state(operation));
        error("expired", request("packages.install", "stage", stage));
        same(1, PackageInstaller.committed);
        error("not_found", run("packages.status", "operation", "other"));
    }

    private static void permissions() throws Exception {
        String app = NOTES + ";1;1;Notes;a;34;";
        String health = "android.permission.health.READ_HEART_RATE";
        String voicemail = "com.android.voicemail.permission.ADD_VOICEMAIL";
        reset();
        start("packages.install", "stage", stage(app + health + "," + voicemail));
        line("Sensitive Android permissions: health read heart rate, add voicemail");
        // Nobody can write into the question with the name of a permission.
        for (String other :
                new String[] {
                    "",
                    "android.permission.INTERNET",
                    "com.evil.CAMERA",
                    "android.permission.CAMERA ok.CAMERA",
                    "android.permission.health.UNKNOWN",
                }) {
            reset();
            start("packages.install", "stage", stage(app + other));
            line("Sensitive Android permissions: none found");
        }
    }

    private static void line(String line) {
        if (!asked.text.contains("\n" + line + "\n")) throw new AssertionError(asked.text);
    }

    private static void update() throws Exception {
        reset();
        PackageManager.put(V1);
        String stage = stage(V2);
        String operation = start("packages.install", "stage", stage);
        same("Update Notes?", asked.title);
        if (!asked.text.contains("Replaces: 1.0 (1)")) throw new AssertionError(asked.text);
        PackageInstaller.ask();
        PackageInstaller.install();
        same("updated", state(operation));

        reset();
        PackageManager.put(V1);
        start("packages.install", "stage", stage(V1));
        same("Reinstall Notes?", asked.title);

        // A new key counts only with proof of the old one, and two signers only as the same two.
        reset();
        PackageManager.put(V1);
        start("packages.install", "stage", stage(apk(2, "b<a")));
        reset();
        PackageManager.put(V1);
        error("signature", request("packages.install", "stage", stage(apk(2, "b"))));
        error("signature", request("packages.install", "stage", stage(apk(2, "a+b"))));
        PackageManager.put(apk(1, "a+b"));
        error("signature", request("packages.install", "stage", stage(apk(2, "b<a"))));
        same(null, asked);
        start("packages.install", "stage", stage(apk(2, "b+a")));
    }

    private static void refusedByUser() throws Exception {
        for (String no : new String[] {"refused", "unanswered", "locked", "unavailable"}) {
            reset();
            String stage = stage(V1);
            answer = no;
            error(no, request("packages.install", "stage", stage));
            same(0, PackageInstaller.sessions.size());
            answer = null;
            error("expired", request("packages.install", "stage", stage));
            same(0, PackageInstaller.committed);

            PackageManager.put(V1);
            answer = no;
            error(no, request("packages.uninstall", "package", NOTES));
            same(0, PackageInstaller.removals);
        }
        // Another question is open, so nobody saw this one and the stage is still good.
        reset();
        String stage = stage(V1);
        answer = "busy";
        error("busy", request("packages.install", "stage", stage));
        answer = null;
        start("packages.install", "stage", stage);
    }

    private static void changedTarget() throws Exception {
        reset();
        PackageManager.put(V1);
        Runnable[] changes = {
            () -> PackageManager.put(V1), // Same version, installed again.
            () -> PackageManager.installed.remove(NOTES),
        };
        for (Runnable change : changes) {
            PackageManager.put(V1);
            meanwhile = change;
            error("changed", request("packages.install", "stage", stage(V2)));
            same(0, PackageInstaller.sessions.size());
        }
        PackageManager.put(V1);
        meanwhile = () -> PackageManager.put(apk(1, "b<a"));
        error("signature", request("packages.install", "stage", stage(V2)));
        PackageManager.put(V1);
        meanwhile = () -> PackageManager.put(V2);
        error("changed", request("packages.uninstall", "package", NOTES));
        meanwhile = () -> PackageManager.installed.remove(NOTES);
        error("not_found", request("packages.uninstall", "package", NOTES));

        // The bytes in the session are not the approved ones.
        for (boolean longer : new boolean[] {false, true}) {
            meanwhile =
                    () -> {
                        PackageInstaller.Session session =
                                PackageInstaller.sessions.values().iterator().next();
                        session.content =
                                (longer ? V1 + " " : V2).getBytes(StandardCharsets.UTF_8);
                    };
            error("damaged", request("packages.install", "stage", stage(V1)));
            same(0, PackageInstaller.sessions.size());
        }
        meanwhile =
                () ->
                        PackageInstaller.sessions.values().iterator().next().names =
                                new String[] {"base.apk", "extra.apk"};
        error("damaged", request("packages.install", "stage", stage(V1)));
        meanwhile = () -> KeyguardManager.locked = true;
        error("locked", request("packages.install", "stage", stage(V1)));
        KeyguardManager.locked = false;
        meanwhile = () -> PackageManager.allowed = false;
        error("needs_consent", request("packages.install", "stage", stage(V1)));
        PackageManager.allowed = true;
        meanwhile = () -> SystemClock.advance(ApkStage.LIFE_MS);
        error("expired", request("packages.install", "stage", stage(V1)));
        same(0, PackageInstaller.committed);
        same(0, PackageInstaller.removals);
    }

    private static void refusedTargets() throws Exception {
        reset();
        PackageManager.put(V2);
        error("downgrade", request("packages.install", "stage", stage(V1)));
        for (String own :
                new String[] {
                    "org.jesusos.phoneagent", "org.jesusos.assistant", "org.jesusos.mobile"
                }) {
            String apk = own + ";1;1;X;a;30;";
            error("denied", put(apk));
            same(1, PackageInstaller.sessions.size()); // Only the one from above.
            PackageManager.put(apk);
            error("denied", request("packages.uninstall", "package", own));
        }
        SystemClock.advance(ApkStage.LIFE_MS);
        AppExclusions.excluded = NOTES;
        error("excluded", request("packages.uninstall", "package", NOTES));
        error("excluded", run("packages.info", "package", NOTES));
        error("excluded", run("packages.launch", "package", NOTES));
        AppExclusions.excluded = null;
        PackageManager.installed.get(NOTES).applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM;
        error("system", request("packages.uninstall", "package", NOTES));
        for (String bad : new String[] {"", "notes", "com.example notes", "com..x", "../x.y"})
            error("invalid", request("packages.uninstall", "package", bad));
        error("not_found", request("packages.uninstall", "package", "com.example.other"));
        AgentService.running = true;
        error("busy", request("packages.install", "stage", stage(V2)));
        AgentService.running = false;
        KeyguardManager.locked = true;
        error("locked", request("packages.install", "stage", stage(V2)));
        KeyguardManager.locked = false;
        same(null, asked);

        // A name cannot hide what is installed.
        reset();
        String label = "Bank\u202e\u200b\n\nPackage: org.good " + "x".repeat(100);
        start("packages.install", "stage", stage(NOTES + ";1;1;" + label + ";a;30;"));
        same("Install Bank Package: org.good " + "x".repeat(16) + "…?", asked.title);
        same(true, asked.text.startsWith("Package: com.example.notes\n"));
    }

    /** Whatever Android answers, its own message stays here. */
    private static void android() throws Exception {
        Map<Integer, String> answers =
                Map.of(
                        PackageInstaller.STATUS_FAILURE, "failed",
                        PackageInstaller.STATUS_FAILURE_ABORTED, "cancelled",
                        PackageInstaller.STATUS_FAILURE_BLOCKED, "blocked",
                        PackageInstaller.STATUS_FAILURE_CONFLICT, "conflict",
                        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, "incompatible",
                        PackageInstaller.STATUS_FAILURE_INVALID, "invalid_app",
                        PackageInstaller.STATUS_FAILURE_STORAGE, "storage",
                        99, "failed");
        for (Map.Entry<Integer, String> one : answers.entrySet()) {
            reset();
            String operation = start("packages.install", "stage", stage(V1));
            PackageInstaller.ask();
            PackageInstaller.tell(one.getKey());
            same(one.getValue(), state(operation));
            JSONObject reply = run("packages.status", "operation", operation);
            if (reply.toString().contains("private")) throw new AssertionError(reply);
        }
        // Success has to be visible afterwards, as exactly this app.
        for (String found : new String[] {null, V2, apk(1, "b")}) {
            reset();
            String operation = start("packages.install", "stage", stage(V1));
            if (found != null) PackageManager.put(found);
            PackageInstaller.tell(PackageInstaller.STATUS_SUCCESS);
            same("unverified", state(operation));
        }
        // An update of an app that was hidden from us is not reported as a new install.
        reset();
        PackageInfo hidden = PackageManager.put(V1);
        PackageManager.installed.clear();
        String operation = start("packages.install", "stage", stage(V2));
        PackageManager.installed.put(NOTES, hidden);
        PackageInstaller.install();
        same("updated", state(operation));

        reset();
        String stage = stage(V1);
        PackageInstaller.commitFailure = new SecurityException("private");
        error("unverified", request("packages.install", "stage", stage));
        same(0, PackageInstaller.sessions.size());
        PackageInstaller.commitFailure = null;
        start("packages.install", "stage", stage(V1));
    }

    private static void foreground() throws Exception {
        // Android drops a start from the background without an error.
        reset();
        Context.foreground = false;
        String operation = start("packages.install", "stage", stage(V1));
        PackageInstaller.ask();
        same("unavailable", state(operation));
        same(0, Context.shown.size());
        same(0, PackageInstaller.sessions.size());

        // Only Android's own confirmation counts.
        reset();
        PackageManager.installerScreen = false;
        operation = start("packages.install", "stage", stage(V1));
        PackageInstaller.ask();
        same("unavailable", state(operation));
        same(0, Context.shown.size());
        same(0, PackageInstaller.sessions.size());

        reset();
        operation = start("packages.install", "stage", stage(V1));
        KeyguardManager.locked = true;
        PackageInstaller.ask();
        same("unavailable", state(operation));
        same(0, PackageInstaller.sessions.size());

        // A late window finds nothing to open.
        reset();
        new ForegroundStart().resume();
        same(0, Context.shown.size());
    }

    private static void late() throws Exception {
        reset();
        String operation = start("packages.install", "stage", stage(V1));
        PackageInstaller.ask();
        SystemClock.advance(PackageOperations.LIMIT_MS);
        same("expired", state(operation));
        same(0, PackageInstaller.sessions.size());
        Context.shown.clear();
        PackageInstaller.ask();
        same(0, Context.shown.size());
        PackageInstaller.tell(PackageInstaller.STATUS_FAILURE_ABORTED);
        same("expired", state(operation));
        // The user confirmed in the same moment. The phone is right, not the clock.
        PackageManager.put(V1);
        PackageInstaller.tell(PackageInstaller.STATUS_SUCCESS);
        same("installed", state(operation));
    }

    private static void uninstall() throws Exception {
        reset();
        PackageManager.put(V2);
        error("approval_required", run("packages.uninstall", "package", NOTES));
        String operation = start("packages.uninstall", "package", NOTES);
        same(AskFirst.DELETE, asked.kind);
        same("Uninstall Notes?", asked.title);
        if (!asked.text.contains("cannot be undone")) throw new AssertionError(asked.text);
        same(1, PackageInstaller.removals);
        same(2L, PackageInstaller.removingVersion);
        PackageInstaller.ask();
        same("package:com.example.notes", shown().data.toString());
        same("com.android.packageinstaller/Confirm", shown().component.name);
        PackageInstaller.tell(PackageInstaller.STATUS_SUCCESS);
        same("unverified", state(operation)); // It is still there.

        reset();
        PackageManager.put(V2);
        operation = start("packages.uninstall", "package", NOTES);
        PackageInstaller.ask();
        PackageInstaller.remove();
        same("removed", state(operation));

        reset();
        PackageManager.put(V2);
        operation = start("packages.uninstall", "package", NOTES);
        PackageInstaller.ask();
        PackageInstaller.tell(PackageInstaller.STATUS_FAILURE_ABORTED);
        same("cancelled", state(operation));
        UserManager.restriction = UserManager.DISALLOW_APPS_CONTROL;
        error("blocked", request("packages.uninstall", "package", NOTES));
    }

    /** Android's screens only know the name of the app, so the last look is right before them. */
    private static void handoff() throws Exception {
        for (Runnable change :
                new Runnable[] {
                    () -> PackageManager.put(apk(3, "a")),
                    () -> PackageManager.put(V2), // The same version, installed again.
                    () -> PackageManager.installed.remove(NOTES),
                }) {
            for (boolean early : new boolean[] {true, false}) {
                reset();
                PackageManager.put(V2);
                String operation = start("packages.uninstall", "package", NOTES);
                if (early) change.run();
                else Context.meanwhile = change;
                PackageInstaller.ask();
                same("changed", state(operation));
                same(0, Context.shown.size());

                // The question of an update also names what it replaces.
                reset();
                PackageManager.put(V1);
                operation = start("packages.install", "stage", stage(V2));
                if (early) change.run();
                else Context.meanwhile = change;
                PackageInstaller.ask();
                same("changed", state(operation));
                same(0, Context.shown.size());
                same(0, PackageInstaller.sessions.size());
            }
        }
        reset();
        String operation = start("packages.install", "stage", stage(V1));
        PackageManager.put(V1); // The question said that there was none.
        PackageInstaller.ask();
        same("changed", state(operation));

        // Android's screen is open. It removes any version then, so none is promised.
        reset();
        PackageManager.put(V2);
        JSONObject started = result(request("packages.uninstall", "package", NOTES));
        same(false, started.has("version"));
        if (!asked.text.contains("installed when you confirm")) throw new AssertionError(asked.text);
        PackageInstaller.ask();
        PackageManager.put(apk(3, "a"));
        PackageInstaller.remove();
        JSONObject ended =
                result(run("packages.status", "operation", started.getString("operation")));
        same("removed", ended.get("state"));
        same(false, ended.has("version"));
    }

    /** An excluded app must not show in any answer, not even as what a file would replace. */
    private static void hidden() throws Exception {
        for (boolean installed : new boolean[] {true, false}) {
            reset();
            if (installed) PackageManager.put(V1);
            AppExclusions.excluded = NOTES;
            same("{\"ok\":false,\"error\":\"excluded\"}", put(V2).toString());
            same(0, PackageInstaller.sessions.size());
        }
        // Excluded only after it was staged.
        reset();
        PackageManager.put(V1);
        String stage = stage(V2);
        AppExclusions.excluded = NOTES;
        error("excluded", request("packages.install", "stage", stage));
        same(null, asked);
    }

    private static void screens() throws Exception {
        reset();
        PackageManager.put(V1);
        PackageManager.put("com.example.bank;1;1;Bank;b;30;");
        same("opened", result(run("packages.launch", "package", NOTES)).get("state"));
        same("launch com.example.notes", shown().action);
        same("opened", result(run("packages.settings", "package", "com.example.bank")).get("state"));
        same("package:com.example.bank", shown().data.toString());
        same(null, asked);
        error("denied", run("packages.launch", "package", "com.example.bank"));
        // An install that waits for the user holds up other changes, but not these two.
        String operation = start("packages.install", "stage", stage(V2));
        for (String state : new String[] {"pending", "confirming"}) {
            same(state, state(operation));
            same("opened", result(run("packages.launch", "package", NOTES)).get("state"));
            same("opened", result(run("packages.settings", "package", NOTES)).get("state"));
            error("busy", request("packages.uninstall", "package", NOTES));
            error("denied", run("packages.launch", "package", "com.example.bank"));
            if (state.equals("pending")) PackageInstaller.ask();
        }
        PackageInstaller.install();
        same("updated", state(operation));
        // Android asks while another screen is still on its way. It waits for its turn.
        operation = start("packages.install", "stage", stage(V2));
        Context.meanwhile = PackageInstaller::ask;
        same("opened", result(run("packages.launch", "package", NOTES)).get("state"));
        same("com.android.packageinstaller/Confirm", shown().component.name);
        same("confirming", state(operation));
        PackageInstaller.tell(PackageInstaller.STATUS_FAILURE_ABORTED);
        error("not_found", run("packages.launch", "package", "com.example.other"));
        Context.shown.clear();
        KeyguardManager.locked = true;
        error("locked", run("packages.launch", "package", NOTES));
        KeyguardManager.locked = false;
        lit = false; // Unlocked, but nobody can see what opens.
        error("locked", run("packages.launch", "package", NOTES));
        error("locked", run("packages.settings", "package", NOTES));
        same("Notes", result(run("packages.info", "package", NOTES)).get("label"));
        lit = true;
        AgentService.running = true;
        error("busy", run("packages.launch", "package", NOTES));
        AgentService.running = false;
        Context.foreground = false;
        error("unavailable", run("packages.launch", "package", NOTES));
        same(0, Context.shown.size());
    }

    private static void reads() throws Exception {
        reset();
        PackageInfo notes = PackageManager.put(V1);
        notes.requestedPermissionsFlags[0] = PackageInfo.REQUESTED_PERMISSION_GRANTED;
        PackageManager.put("com.example.bank;3;3.1;Bank;b;30;");
        KeyguardManager.locked = true; // Reading needs no screen.
        PackageManager.packageLookups.clear();
        PackageManager.permissionLookups = 0;
        JSONObject list = result(run("packages.list"));
        // One small question for each app, however many icons and permissions it has.
        same("[com.example.bank 0, " + NOTES + " 0]", PackageManager.packageLookups.toString());
        same(0, PackageManager.permissionLookups);
        same(2, list.getJSONArray("apps").length());
        same("Bank", list.getJSONArray("apps").getJSONObject(0).get("label"));
        same(false, list.getJSONArray("apps").getJSONObject(0).get("launch"));
        same(true, list.getJSONArray("apps").getJSONObject(1).get("launch"));
        same(false, list.get("truncated"));
        same(1, result(run("packages.list", "query", "NOTE")).getJSONArray("apps").length());
        error("invalid", run("packages.list", "filter", "x"));
        AppExclusions.excluded = NOTES;
        PackageManager.packageLookups.clear();
        same(1, result(run("packages.list")).getJSONArray("apps").length());
        same("[com.example.bank 0]", PackageManager.packageLookups.toString());
        AppExclusions.excluded = null;
        JSONObject info = result(run("packages.info", "package", NOTES));
        same("[\"camera\",\"write settings\"]", info.getJSONArray("sensitive").toString());
        same("[\"camera\"]", info.getJSONArray("granted").toString());
        same(hash("a"), info.get("signer"));
        for (int i = 0; i < 300; i++) PackageManager.put("com.example.a" + i + ";1;1;A;a;30;");
        list = result(run("packages.list"));
        same(200, list.getJSONArray("apps").length());
        same(true, list.get("truncated"));
    }

    private static void restart() throws Exception {
        reset();
        String stage = stage(V1);
        Files.write(new File(Context.files, "stage-old.apk").toPath(), new byte[1]);
        start();
        same(0, PackageInstaller.sessions.size());
        same(0, Context.files.list().length);
        error("expired", request("packages.install", "stage", stage));
    }

    // Helpers

    private static void reset() {
        // Ends whatever an earlier check left open.
        SystemClock.advance(ApkStage.LIFE_MS);
        PackageInstaller.sessions.clear();
        PackageInstaller.removing = null;
        PackageInstaller.committed = PackageInstaller.removals = 0;
        PackageManager.installed.clear();
        PackageManager.allowed = PackageManager.installerScreen = true;
        KeyguardManager.locked = AgentService.running = false;
        UserManager.restriction = AppExclusions.excluded = null;
        Context.foreground = active = lit = true;
        Context.shown.clear();
        answer = null;
        asked = null;
        meanwhile = Context.meanwhile = null;
        opened = false;
        start();
    }

    private static void start() {
        Context context = new Context();
        Map<String, Consent> consents = new TreeMap<>();
        consents.put(
                "install_apps",
                new Consent(
                        "install_apps",
                        "Allow it",
                        context.getPackageManager()::canRequestPackageInstalls,
                        () -> {}));
        Map<String, DeviceAction> actions = new TreeMap<>();
        PackageActions.addTo(context, actions, consents);
        broker =
                new ActionBroker(
                        actions,
                        consents,
                        (ask, call, gone) -> {
                            asked = ask;
                            Runnable now = meanwhile;
                            meanwhile = null;
                            if (now != null) now.run();
                            return answer;
                        },
                        new ActionBroker.Owner() {
                            @Override
                            public int user() {
                                return 0;
                            }

                            @Override
                            public boolean active() {
                                return active;
                            }

                            @Override
                            public boolean present() {
                                return active && lit && !KeyguardManager.locked;
                            }
                        },
                        SystemClock::elapsedRealtime);
    }

    private static String apk(int version, String signer) {
        return NOTES + ";" + version + ";" + version + ".0;Notes;" + signer + ";34;"
                + "android.permission.CAMERA,android.permission.INTERNET,android.permission.UNKNOWN,"
                + "com.evil.NOTHING_TO_SEE,android.permission.WRITE_SETTINGS";
    }

    private static String hash(String text) {
        return AppFacts.hex(AppFacts.sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static JSONObject put(String apk) throws IOException, JSONException {
        return put(apk, apk.getBytes(StandardCharsets.UTF_8).length, hash(apk));
    }

    private static JSONObject put(String apk, long size, String sha256) throws IOException, JSONException {
        return put(apk, size, sha256, "packages.stage");
    }

    private static JSONObject put(String apk, long size, String sha256, String action)
            throws IOException, JSONException {
        JSONObject request =
                new JSONObject()
                        .put("op", "put")
                        .put("action", action)
                        .put("args", new JSONObject().put("file", "notes.apk"))
                        .put("size", size)
                        .put("sha256", sha256);
        return new JSONObject(
                broker.take(
                        request,
                        () -> {
                            opened = true;
                            return new ByteArrayInputStream(apk.getBytes(StandardCharsets.UTF_8));
                        }));
    }

    private static void cut(String apk, long size) throws JSONException {
        try {
            put(apk, size, hash(apk));
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("accepted a short file");
    }

    private static String stage(String apk) throws IOException, JSONException {
        return result(put(apk)).getString("stage");
    }

    private static JSONObject run(String action, String... args) throws JSONException {
        return new JSONObject(broker.answer(message("run", action, args), () -> false));
    }

    private static JSONObject request(String action, String... args) throws JSONException {
        JSONObject message = message("request", action, args).put("call", "");
        return new JSONObject(broker.answer(message, () -> false));
    }

    private static JSONObject message(String op, String action, String... args) throws JSONException {
        JSONObject values = new JSONObject();
        for (int i = 0; i < args.length; i += 2) values.put(args[i], args[i + 1]);
        return new JSONObject().put("op", op).put("action", action).put("args", values);
    }

    private static String start(String action, String... args) throws JSONException {
        return result(request(action, args)).getString("operation");
    }

    private static String state(String operation) throws JSONException {
        return result(run("packages.status", "operation", operation)).getString("state");
    }

    private static Intent shown() {
        return Context.shown.get(Context.shown.size() - 1);
    }

    private static JSONObject result(JSONObject reply) throws JSONException {
        if (!reply.getBoolean("ok")) throw new AssertionError(reply.toString());
        return reply.getJSONObject("result");
    }

    private static JSONObject error(String code, JSONObject reply) {
        same(code, reply.optString("error"));
        return reply;
    }

    private static void same(Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
