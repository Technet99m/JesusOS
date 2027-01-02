package android.view.accessibility;

/** Host fixture without an Android runtime. */
public final class AccessibilityWindowInfo {
    public static final int TYPE_APPLICATION = 1;
    public static final int TYPE_INPUT_METHOD = 2;
    public static final int TYPE_SYSTEM = 3;
    public static final int TYPE_ACCESSIBILITY_OVERLAY = 4;

    public int type, display;
    public boolean focused, pip;
    public AccessibilityNodeInfo root;
    private final int id;

    public AccessibilityWindowInfo(int id, int type, AccessibilityNodeInfo root) {
        this.id = id;
        this.type = type;
        this.root = root;
    }

    public int getId() {
        return id;
    }

    public int getType() {
        return type;
    }

    public int getDisplayId() {
        return display;
    }

    public boolean isInPictureInPictureMode() {
        return pip;
    }

    public boolean isFocused() {
        return focused;
    }

    public AccessibilityNodeInfo getRoot() {
        return root;
    }
}
