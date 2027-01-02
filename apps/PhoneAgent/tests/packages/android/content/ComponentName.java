package android.content;

public class ComponentName {
    public final String name;

    public ComponentName(String packageName, String name) {
        this.name = packageName + "/" + name;
    }
}
