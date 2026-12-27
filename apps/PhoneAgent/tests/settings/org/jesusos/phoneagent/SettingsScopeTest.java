package org.jesusos.phoneagent;

import android.view.accessibility.AccessibilityNodeInfo;

final class SettingsScopeTest {
    public static void main(String[] args) {
        for (String page :
                new String[] {
                    "homepage.TopLevelSettings",
                    "DisplaySettings",
                    "display.darkmode.DarkModeSettingsFragment",
                    "notification.SoundSettings",
                    "fuelgauge.batteryusage.PowerUsageSummary",
                    "network.NetworkProviderSettings",
                    "gestures.GestureSettings",
                    "system.SystemDashboardFragment",
                    "datetime.DateTimeSettings"
                }) check(true, "com.android.settings." + page);

        for (String page :
                new String[] {
                    "security.SecuritySettings",
                    "security.LockscreenDashboardFragment",
                    "password.ChooseLockGeneric$ChooseLockGenericFragment",
                    "privacy.PrivacyDashboardFragment",
                    "location.LocationSettings",
                    "accounts.AccountDashboardFragment",
                    "accessibility.AccessibilitySettings",
                    "accessibility.ToggleAccessibilityServicePreferenceFragment",
                    "applications.appinfo.AppInfoDashboardFragment",
                    "applications.specialaccess.SpecialAccessSettings",
                    "notification.NotificationAccessSettings",
                    "inputmethod.AvailableVirtualKeyboardFragment",
                    "development.DevelopmentSettingsDashboardFragment",
                    "deviceinfo.aboutphone.MyDeviceInfoFragment",
                    "system.ResetDashboardFragment",
                    "MainClear",
                    "vpn2.VpnSettings",
                    "wifi.details2.WifiNetworkDetailsFragment",
                    "SomeFuturePage",
                    ""
                }) check(false, "com.android.settings." + page);

        check(false, null); // A dialog, another activity or an unpatched Settings.
        check(false, "");
        check(false, 7);
        check(false, "DisplaySettings");
        check(false, "com.example.DisplaySettings");
        check(false, "com.android.settings.displaysettings");
        check(false, "com.android.settings.DisplaySettings$Other");
        check(false, " com.android.settings.DisplaySettings");
        if (SettingsScope.allowed(null)) throw new AssertionError("no window");
        System.out.println("Settings scope checks passed");
    }

    private static void check(boolean expected, Object page) {
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        if (page != null) root.getExtras().put("org.jesusos.settings.PAGE", page);
        if (SettingsScope.allowed(root) != expected) throw new AssertionError(page);
    }
}
