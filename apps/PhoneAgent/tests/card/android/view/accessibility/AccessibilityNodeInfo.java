package android.view.accessibility;

import java.util.ArrayList;
import java.util.List;

/** Host fixture with no text, actions or Android runtime. */
public final class AccessibilityNodeInfo {
    public CharSequence owner = "org.jesusos.assistant";
    public boolean visible = true;
    public int window;
    public final String id;
    public AccessibilityNodeInfo[] children;

    public AccessibilityNodeInfo(int window, String id, AccessibilityNodeInfo... children) {
        this.window = window;
        this.id = id;
        this.children = children;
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

    /** Includes this node, as on Android. */
    public List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String wanted) {
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        if (wanted.equals(id)) found.add(this);
        for (AccessibilityNodeInfo child : children)
            found.addAll(child.findAccessibilityNodeInfosByViewId(wanted));
        return found;
    }
}
