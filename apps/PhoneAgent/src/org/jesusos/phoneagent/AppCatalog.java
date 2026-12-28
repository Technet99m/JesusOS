package org.jesusos.phoneagent;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Process;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Launcher apps the built-in controller may open. The model only ever picks a listed package. */
final class AppCatalog {
    private static final int MAX_APPS = 200;
    private static final int MAX_LABEL = 60;
    // The guest transport accepts only these names.
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.]{0,99}");
    private static final Set<String> BLOCKED =
            Set.of(
                    Access.ASSISTANT,
                    MobileChat.PACKAGE,
                    ThemeScope.PACKAGE,
                    "com.android.systemui",
                    "com.android.keychain",
                    "com.android.certinstaller",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.android.permissioncontroller",
                    "com.google.android.permissioncontroller",
                    "com.android.managedprovisioning",
                    "com.google.android.gms");
    private static final Pattern AUTHENTICATION =
            Pattern.compile("authenticat|passw|passkey|keepass|bitwarden|\\b[a-z]*otp\\b");
    // Holders can install apps or grant access without a separate Android prompt.
    private static final String[] PRIVILEGED = {
        Manifest.permission.INSTALL_PACKAGES, "android.permission.GRANT_RUNTIME_PERMISSIONS"
    };
    private static final String[] CREDENTIAL_SERVICES = {
        "android.service.autofill.AutofillService",
        "android.service.credentials.CredentialProviderService"
    };

    /** Package names and labels, sorted by label. Labels are untrusted app data. */
    static Map<String, String> list(Context context) {
        return list(context, false, false);
    }

    static Map<String, String> listAll(Context context) {
        return list(context, true, true);
    }

    static Map<String, String> chat(Context context) {
        return list(context, false, true);
    }

    static Intent chatLaunch(Context context, String name) {
        if (ThemeScope.PACKAGE.equals(name)) {
            return AppExclusions.denied(context, name) ? null : ThemeScope.launch(context);
        }
        return launch(context, name);
    }

    private static Map<String, String> list(
            Context context, boolean includeDenied, boolean settings) {
        PackageManager pm = context.getPackageManager();
        Map<String, String[]> sorted = new TreeMap<>();
        // Settings has a system UID. Only local chat may open its verified front door.
        if (settings
                && (includeDenied || !AppExclusions.denied(context, ThemeScope.PACKAGE))
                && ThemeScope.launch(context) != null) {
            sorted.put(
                    "settings\n" + ThemeScope.PACKAGE,
                    new String[] {ThemeScope.PACKAGE, "Settings"});
        }
        for (ResolveInfo found : pm.queryIntentActivities(launcher(), 0)) {
            ActivityInfo activity = found.activityInfo;
            if (activity == null || !allowed(context, activity, includeDenied)) continue;
            String name = activity.packageName;
            String label = label(activity.applicationInfo.loadLabel(pm), name);
            sorted.put(label.toLowerCase(Locale.ROOT) + "\n" + name, new String[] {name, label});
        }
        Map<String, String> apps = new LinkedHashMap<>();
        for (String[] app : sorted.values()) {
            if (!includeDenied && apps.size() >= MAX_APPS) break;
            apps.put(app[0], app[1]);
        }
        return apps;
    }

    /** An explicit intent for the app's own launcher activity, or null if it may not be opened. */
    static Intent launch(Context context, String name) {
        if (name == null || !NAME.matcher(name).matches()) return null;
        PackageManager pm = context.getPackageManager();
        for (ResolveInfo found : pm.queryIntentActivities(launcher().setPackage(name), 0)) {
            ActivityInfo activity = found.activityInfo;
            if (activity == null
                    || !name.equals(activity.packageName)
                    || !allowed(context, activity, false)) continue;
            return launcher()
                    .setComponent(new ComponentName(name, activity.name))
                    .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        }
        return null;
    }

    /** Whether the app offers other apps a screen to pick a file or an item from. */
    static boolean picker(Context context, String name) {
        PackageManager pm = context.getPackageManager();
        for (String action : new String[] {Intent.ACTION_GET_CONTENT, Intent.ACTION_PICK}) {
            Intent pick = new Intent(action).setType("*/*").setPackage(name);
            for (ResolveInfo found : pm.queryIntentActivities(pick, 0)) {
                if (found.activityInfo != null && found.activityInfo.exported) return true;
            }
        }
        return false;
    }

    private static Intent launcher() {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    }

    private static boolean allowed(Context context, ActivityInfo activity, boolean includeDenied) {
        ApplicationInfo app = activity.applicationInfo;
        String name = activity.packageName;
        PackageManager pm = context.getPackageManager();
        if (!activity.exported
                || activity.permission != null
                || !app.enabled
                || (app.flags & ApplicationInfo.FLAG_SUSPENDED) != 0
                || !NAME.matcher(name).matches()
                || BLOCKED.contains(name)
                || (!includeDenied && AppExclusions.denied(context, name))
                || name.equals(context.getPackageName())
                // Settings, telephony and other parts of Android itself.
                || app.uid % 100_000 < Process.FIRST_APPLICATION_UID) return false;
        String words = name.replace('.', ' ') + " " + app.loadLabel(pm);
        if (AUTHENTICATION.matcher(words.toLowerCase(Locale.ROOT)).find()) return false;
        for (String permission : PRIVILEGED) {
            if (pm.checkPermission(permission, name) == PackageManager.PERMISSION_GRANTED)
                return false;
        }
        Intent home =
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(name);
        if (!pm.queryIntentActivities(home, 0).isEmpty()) return false;
        for (String service : CREDENTIAL_SERVICES) {
            if (!pm.queryIntentServices(new Intent(service).setPackage(name), 0).isEmpty())
                return false;
        }
        return true;
    }

    private static String label(CharSequence value, String name) {
        String label = Fields.clean(String.valueOf(value)).replaceAll("\\s+", " ").trim();
        if (label.isEmpty()) return name;
        if (label.codePointCount(0, label.length()) <= MAX_LABEL) return label;
        return label.substring(0, label.offsetByCodePoints(0, MAX_LABEL)).trim();
    }
}
