package org.jesusos.phoneagent;

import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Set;

/**
 * The Android Settings pages that an ordinary task may see and touch.
 *
 * <p>Our Settings build puts the class name of the open page on the window's root node, so neither
 * the language nor the rows matter. The caller must first check that the window belongs to the
 * built-in Settings app, as any other app could claim a page. A dialog, an unlisted page or a
 * Settings build without the marker is refused.
 *
 * <p>Following a link is harmless: the page behind it is checked before it is read.
 */
final class SettingsScope {
    /** Set by PageMarker in ui/ask/packages_apps_Settings.patch. */
    static final String PAGE = "org.jesusos.settings.PAGE";

    private static final String PREFIX = "com.android.settings.";

    // Left out on purpose: security, lock screen, privacy, location, accounts, users, apps and
    // their permissions, notifications, accessibility services, keyboards and spell checkers (they
    // read what is typed), Bluetooth, SIMs, hotspot, VPN, Wi-Fi details and passwords, storage,
    // reset, developer options, and About phone, which shows identifiers and unlocks the latter.
    private static final Set<String> PAGES =
            Set.of(
                    "homepage.TopLevelSettings",
                    // Network
                    "network.NetworkDashboardFragment",
                    "network.NetworkProviderSettings",
                    "network.AdaptiveConnectivitySettings",
                    "datausage.DataSaverSummary",
                    // Display. Text size and vibration only share a package with accessibility.
                    "DisplaySettings",
                    "accessibility.TextReadingPreferenceFragment",
                    "display.AmbientPreferenceFragment",
                    "display.AutoBrightnessSettings",
                    "display.ColorContrastFragment",
                    "display.ColorModePreferenceFragment",
                    "display.FoldLockBehaviorSettings",
                    "display.HdrBrightnessSettings",
                    "display.NightDisplaySettings",
                    "display.ScreenResolutionFragment",
                    "display.ScreenTimeoutSettings",
                    "display.darkmode.DarkModeSettingsFragment",
                    // Sound
                    "notification.SoundSettings",
                    "notification.SpatialAudioSettings",
                    "sound.MediaControlsSettings",
                    "accessibility.VibrationSettings",
                    // Battery
                    "fuelgauge.batteryusage.PowerUsageSummary",
                    "fuelgauge.batteryusage.PowerUsageAdvanced",
                    "fuelgauge.batterysaver.BatterySaverSettings",
                    "fuelgauge.batterysaver.BatterySaverScheduleSettings",
                    "fuelgauge.SmartBatterySettings",
                    "deviceinfo.batteryinfo.BatteryInfoFragment",
                    // System
                    "system.SystemDashboardFragment",
                    "language.LanguageAndRegionSettings",
                    "inputmethod.KeyboardSettings",
                    "inputmethod.MouseSettingFragment",
                    "inputmethod.TouchpadAndMouseSettings",
                    "inputmethod.TouchpadSettingFragment",
                    // Gestures
                    "gestures.GestureSettings",
                    "gestures.ButtonNavigationSettingsFragment",
                    "gestures.DoubleTapPowerSettings",
                    "gestures.DoubleTapScreenSettings",
                    "gestures.DoubleTwistGestureSettings",
                    "gestures.GestureNavigationSettingsFragment",
                    "gestures.OneHandedSettings",
                    "gestures.PickupGestureSettings",
                    "gestures.PowerMenuSettings",
                    "gestures.PreventRingingGestureSettings",
                    "gestures.SwipeToNotificationSettings",
                    "gestures.SystemNavigationGestureSettings",
                    "gestures.TapScreenGestureSettings",
                    // Date and time
                    "datetime.DateTimeSettings",
                    "datetime.TimeFormatSettings",
                    "datetime.TimeNotificationsSettings",
                    "datetime.timezone.FixedOffsetPicker",
                    "datetime.timezone.HomeTimeZoneSettings",
                    "datetime.timezone.RegionSearchPicker",
                    "datetime.timezone.RegionZonePicker",
                    "datetime.timezone.TimeZoneSettings");

    static boolean allowed(AccessibilityNodeInfo root) {
        if (root == null) return false;
        String page = root.getExtras().getString(PAGE);
        return page != null
                && page.startsWith(PREFIX)
                && PAGES.contains(page.substring(PREFIX.length()));
    }

    private SettingsScope() {}
}
