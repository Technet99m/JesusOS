package android.content.pm;

public class ApplicationInfo {
    public static final int FLAG_SYSTEM = 1;
    public int flags, minSdkVersion;
    public String sourceDir, publicSourceDir, label;

    public CharSequence loadLabel(PackageManager pm) {
        return label;
    }
}
