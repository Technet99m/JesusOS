package android.content.pm;

public class ResolveInfo {
    public final ActivityInfo activityInfo = new ActivityInfo();

    ResolveInfo(String packageName, String name) {
        activityInfo.packageName = packageName;
        activityInfo.name = name;
    }
}
