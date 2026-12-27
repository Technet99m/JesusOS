package org.jesusos.phoneagent;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Set;

/** A narrow capability. Only live controls are offered, with no ordering or action plan. */
final class ThemeScope {
    static final String PACKAGE = "com.android.settings";
    static final String ENABLE = "Turn on dark theme";
    static final String RESTORE = "Turn off dark theme";
    static final String LABEL = "Dark theme";

    private static final Set<String> DISPLAY = Set.of("Display", "Display & touch");
    private static final Set<String> HEADINGS =
            Set.of(
                    "Settings",
                    "Network & internet",
                    "Connected devices",
                    "Apps",
                    "Notifications",
                    "Battery",
                    "Storage",
                    "Sound & vibration",
                    "Wallpaper & style",
                    "Accessibility",
                    "Appearance",
                    "Brightness level",
                    "Screen timeout",
                    "Colors",
                    "Night Light",
                    "Display size and text");

    static Intent launch(Context context) {
        Intent intent =
                new Intent(Settings.ACTION_SETTINGS)
                        .setPackage(PACKAGE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PackageManager pm = context.getPackageManager();
        try {
            if ((pm.getApplicationInfo(PACKAGE, 0).flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && intent.resolveActivity(pm) != null) return intent;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return null;
    }

    static boolean dark(Configuration config) {
        return (config.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Only send a closed vocabulary of labels and live actions, never Settings summaries or pixels.
     */
    static JSONObject describe(AccessibilityNodeInfo node, JSONArray available)
            throws JSONException {
        String id = node.getViewIdResourceName();
        String label = String.valueOf(node.getContentDescription());
        String text = String.valueOf(node.getText());
        JSONObject result = new JSONObject();
        JSONArray actions = new JSONArray();
        if (node.isScrollable() && node.getRangeInfo() == null) {
            for (int i = 0; i < available.length(); i++) {
                String action = available.getString(i);
                if (action.equals("scrollDown") || action.equals("scrollUp")) actions.put(action);
            }
            if (actions.length() == 0) return null;
            result.put("role", "list");
        } else if (node.isCheckable()
                && LABEL.equals(label)
                && (PACKAGE + ":id/switchWidget").equals(id)) {
            result.put("role", "switch")
                    .put("label", LABEL)
                    .put("state", new JSONArray().put(node.isChecked() ? "checked" : "unchecked"));
            if (node.isEnabled() && node.isClickable()) actions.put("tap");
        } else if (node.isEnabled()
                && node.isClickable()
                && !node.isCheckable()
                && !node.isEditable()) {
            // A preference's title is a child of its clickable row. Never match a summary.
            if (node.isScrollable()) return null;
            List<AccessibilityNodeInfo> titles =
                    node.findAccessibilityNodeInfosByViewId("android:id/title");
            if (titles.size() != 1 || !titles.get(0).isVisibleToUser()) return null;
            String title = String.valueOf(titles.get(0).getText());
            if (!DISPLAY.contains(title)) return null;
            result.put("role", "button").put("label", title);
            actions.put("tap");
        } else if ("android:id/title".equals(id) && HEADINGS.contains(text)) {
            result.put("role", "text").put("text", text);
        } else return null;
        return result.put("actions", actions);
    }

    static boolean permits(JSONObject node, String action, boolean desired, boolean sent) {
        if (node == null || sent) return false;
        JSONArray allowed = node.optJSONArray("actions");
        if (allowed == null) return false;
        for (int i = 0; i < allowed.length(); i++) {
            if (!action.equals(allowed.optString(i))) continue;
            if ("switch".equals(node.optString("role"))) {
                return (desired ? "unchecked" : "checked")
                        .equals(node.optJSONArray("state").optString(0));
            }
            return true;
        }
        return false;
    }
}
