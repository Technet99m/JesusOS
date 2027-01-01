package org.jesusos.phoneagent;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** What Android says about one installed app or one APK. Labels are untrusted app data. */
final class AppFacts {
    static final int FLAGS =
            PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_PERMISSIONS;
    // Android's own, such as android.permission.CAMERA, android.permission.health.READ_HEART_RATE
    // and com.android.voicemail.permission.ADD_VOICEMAIL.
    private static final Pattern PLATFORM =
            Pattern.compile(
                    "(?:android|com\\.android(?:\\.[a-z]+)+)\\.permission"
                            + "\\.((?:[a-z]+\\.)*[A-Z0-9_]{1,60})");

    final String name, label, versionName;
    final long version, installed, updated;
    final int minSdk;
    final boolean system;

    /** SHA-256 of the current signing certificates, sorted. Empty if Android verified none. */
    final Set<String> signers = new TreeSet<>();

    /** Certificates this signer has proven to come from. Empty with several signers. */
    private final List<String> past = new ArrayList<>();

    /**
     * Android's own permissions that the user or a special page has to grant, and those of them it
     * holds now. Permissions that other apps define are left out.
     */
    final List<String> sensitive = new ArrayList<>(), granted = new ArrayList<>();

    private AppFacts(PackageManager pm, PackageInfo info) {
        ApplicationInfo app = info.applicationInfo;
        name = info.packageName;
        label = label(pm, info);
        versionName = versionName(info);
        version = info.getLongVersionCode();
        installed = info.firstInstallTime;
        updated = info.lastUpdateTime;
        minSdk = app.minSdkVersion;
        system = system(info);
        SigningInfo signing = info.signingInfo;
        if (signing != null) {
            add(signers, signing.getApkContentsSigners());
            if (!signing.hasMultipleSigners()) add(past, signing.getSigningCertificateHistory());
        }
        String[] requested = info.requestedPermissions;
        for (int i = 0; requested != null && i < requested.length; i++) {
            if (!sensitive(pm, requested[i])) continue;
            String words =
                    requested[i]
                            .replaceFirst(PLATFORM.pattern(), "$1")
                            .replaceAll("[._]", " ")
                            .toLowerCase(Locale.ROOT);
            sensitive.add(words);
            int[] flags = info.requestedPermissionsFlags;
            if (flags != null
                    && i < flags.length
                    && (flags[i] & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0)
                granted.add(words);
        }
    }

    /** Null if it is not installed for this user, or not visible to this app. */
    static AppFacts installed(PackageManager pm, String name) {
        try {
            return new AppFacts(pm, pm.getPackageInfo(name, FLAGS));
        } catch (PackageManager.NameNotFoundException absent) {
            return null;
        }
    }

    /** Null if Android cannot parse the file or verify its signature. */
    static AppFacts archive(PackageManager pm, String file) {
        PackageInfo info = pm.getPackageArchiveInfo(file, FLAGS);
        if (info == null || info.applicationInfo == null) return null;
        // Android finds the label inside the file only with these.
        info.applicationInfo.sourceDir = file;
        info.applicationInfo.publicSourceDir = file;
        AppFacts facts = new AppFacts(pm, info);
        return facts.signers.isEmpty() ? null : facts;
    }

    static String label(PackageManager pm, PackageInfo info) {
        String shown = line(String.valueOf(info.applicationInfo.loadLabel(pm)), 40);
        return shown.isEmpty() ? info.packageName : shown;
    }

    static String versionName(PackageInfo info) {
        return line(info.versionName == null ? "" : info.versionName, 40);
    }

    static boolean system(PackageInfo info) {
        return (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    /** Android's own rule for an update. It checks again when it installs. */
    boolean mayReplace(AppFacts old) {
        return signers.equals(old.signers)
                || (old.signers.size() == 1 && past.containsAll(old.signers));
    }

    String version() {
        return (versionName.isEmpty() ? "" : versionName + " ") + "(" + version + ")";
    }

    String signer() {
        return String.join(", ", signers);
    }

    /** Names the exact installed state, so that any change in between is noticed. */
    static String state(AppFacts app) {
        return app == null
                ? "absent"
                : app.name + "|" + app.version + "|" + app.signer() + "|" + app.installed + "|"
                        + app.updated + "|" + app.system;
    }

    private static boolean sensitive(PackageManager pm, String permission) {
        // Anyone can choose the name of their own permission, so only Android's are shown.
        if (permission == null || !PLATFORM.matcher(permission).matches()) return false;
        try {
            PermissionInfo info = pm.getPermissionInfo(permission, 0);
            return info.getProtection() == PermissionInfo.PROTECTION_DANGEROUS
                    || (info.getProtectionFlags() & PermissionInfo.PROTECTION_FLAG_APPOP) != 0;
        } catch (PackageManager.NameNotFoundException unknown) {
            return false;
        }
    }

    private static void add(java.util.Collection<String> out, Signature[] certificates) {
        if (certificates == null) return;
        for (Signature one : certificates) out.add(hex(sha256().digest(one.toByteArray())));
    }

    /** One line without hidden characters. */
    static String line(String value, int limit) {
        String line = Fields.clean(value).replaceAll("[\\s\\p{Z}]+", " ").trim();
        if (line.codePointCount(0, line.length()) <= limit) return line;
        return line.substring(0, line.offsetByCodePoints(0, limit - 1)).trim() + "…";
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format("%02x", b));
        return out.toString();
    }
}
