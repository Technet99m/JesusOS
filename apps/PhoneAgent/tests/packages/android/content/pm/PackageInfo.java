package android.content.pm;

import java.util.Arrays;

/** An APK here is one line: package;code;name;label;signer[<older signer];minSdk;permissions. */
public class PackageInfo implements Cloneable {
    public static final int REQUESTED_PERMISSION_GRANTED = 2;
    public String packageName, versionName;
    public long firstInstallTime, lastUpdateTime, code;
    public ApplicationInfo applicationInfo = new ApplicationInfo();
    public SigningInfo signingInfo;
    public String[] requestedPermissions;
    public int[] requestedPermissionsFlags;

    public static PackageInfo parse(String apk) {
        String[] part = apk.split(";", -1);
        if (part.length != 7) return null;
        PackageInfo info = new PackageInfo();
        info.packageName = part[0];
        info.code = Long.parseLong(part[1]);
        info.versionName = part[2];
        info.applicationInfo.label = part[3];
        info.signingInfo = part[4].isEmpty() ? null : new SigningInfo(part[4]);
        info.applicationInfo.minSdkVersion = Integer.parseInt(part[5]);
        info.requestedPermissions = part[6].isEmpty() ? null : part[6].split(",");
        if (info.requestedPermissions != null) {
            info.requestedPermissionsFlags = new int[info.requestedPermissions.length];
            Arrays.fill(info.requestedPermissionsFlags, 0);
        }
        return info;
    }

    public long getLongVersionCode() {
        return code;
    }
}
