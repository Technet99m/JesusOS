package android.content.pm;

import android.content.Intent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class PackageManager {
    public static final int GET_SIGNING_CERTIFICATES = 1,
            GET_PERMISSIONS = 2,
            MATCH_SYSTEM_ONLY = 4,
            INSTALL_REASON_USER = 4;
    public static final Map<String, PackageInfo> installed = new TreeMap<>();
    public static boolean allowed, installerScreen;
    public static long clock;

    /** How often this app asked Android about one permission, or about one package by its flags. */
    public static int permissionLookups;

    public static final List<String> packageLookups = new ArrayList<>();

    @SuppressWarnings("serial")
    public static class NameNotFoundException extends Exception {}

    public static PackageInfo put(String apk) {
        PackageInfo info = PackageInfo.parse(apk), old = installed.get(info.packageName);
        info.lastUpdateTime = ++clock;
        info.firstInstallTime = old == null ? clock : old.firstInstallTime;
        installed.put(info.packageName, info);
        return info;
    }

    public PackageInstaller getPackageInstaller() {
        return new PackageInstaller();
    }

    public boolean canRequestPackageInstalls() {
        return allowed;
    }

    public PackageInfo getPackageInfo(String name, int flags) throws NameNotFoundException {
        PackageInfo info = installed.get(name);
        packageLookups.add(name + " " + flags);
        if (info == null) throw new NameNotFoundException();
        return info;
    }

    public PackageInfo getPackageArchiveInfo(String file, int flags) {
        try {
            return PackageInfo.parse(
                    new String(Files.readAllBytes(Path.of(file)), StandardCharsets.UTF_8));
        } catch (IOException unreadable) {
            return null;
        }
    }

    public PermissionInfo getPermissionInfo(String name, int flags) throws NameNotFoundException {
        permissionLookups++;
        if (name.endsWith(".UNKNOWN")) throw new NameNotFoundException();
        return new PermissionInfo(
                name.matches(".*\\.(CAMERA|READ_HEART_RATE|ADD_VOICEMAIL)"),
                name.endsWith(".WRITE_SETTINGS"));
    }

    public List<ResolveInfo> queryIntentActivities(Intent intent, int flags) {
        List<ResolveInfo> found = new ArrayList<>();
        for (String name : installed.keySet()) {
            found.add(new ResolveInfo(name, "Main"));
            found.add(new ResolveInfo(name, "Second")); // An app can have several icons.
        }
        return found;
    }

    public ResolveInfo resolveActivity(Intent intent, int flags) {
        if ((flags & MATCH_SYSTEM_ONLY) == 0) throw new AssertionError("any app can answer");
        return installerScreen ? new ResolveInfo("com.android.packageinstaller", "Confirm") : null;
    }
}
