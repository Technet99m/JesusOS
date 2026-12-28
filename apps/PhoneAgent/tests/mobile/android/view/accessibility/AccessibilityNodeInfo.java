package android.view.accessibility;

/** Host fixture with no text, actions or Android runtime. */
public final class AccessibilityNodeInfo {
    public CharSequence owner = "org.jesusos.mobile";
    public boolean visible = true;
    public int window = 42;
    public AccessibilityNodeInfo[] children;
    private final String id;

    public AccessibilityNodeInfo(String id, AccessibilityNodeInfo... children) {
        this.id = id;
        this.children = children;
    }

    public String getViewIdResourceName() {
        return id;
    }

    public CharSequence getPackageName() {
        return owner;
    }

    public int getWindowId() {
        return window;
    }

    public boolean isVisibleToUser() {
        return visible;
    }

    public int getChildCount() {
        return children.length;
    }

    public AccessibilityNodeInfo getChild(int index) {
        return children[index];
    }
}
