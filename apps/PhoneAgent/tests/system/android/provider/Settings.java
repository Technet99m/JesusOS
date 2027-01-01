package android.provider;

import android.content.ContentResolver;
import android.content.Context;
import android.os.State;
import java.util.HashMap;
import java.util.Map;

public final class Settings {
    public static class SettingNotFoundException extends Exception {
        private static final long serialVersionUID = 1;
    }

    public static final class Global {
        public static final String AIRPLANE_MODE_ON = "airplane_mode_on";

        public static int getInt(ContentResolver resolver, String name, int missing) {
            return State.get(name);
        }
    }

    public static final class System {
        public static final String SCREEN_BRIGHTNESS = "screen_brightness";
        public static final String SCREEN_BRIGHTNESS_MODE = "screen_brightness_mode";
        public static final int SCREEN_BRIGHTNESS_MODE_MANUAL = 0;
        public static final int SCREEN_BRIGHTNESS_MODE_AUTOMATIC = 1;
        public static final String SCREEN_OFF_TIMEOUT = "screen_off_timeout";
        public static final String ACCELEROMETER_ROTATION = "accelerometer_rotation";
        public static final String USER_ROTATION = "user_rotation";
        public static final Map<String, Integer> values = new HashMap<>();
        public static boolean granted, revokedLate;

        public static boolean canWrite(Context context) {
            return granted;
        }

        public static int getInt(ContentResolver resolver, String name)
                throws SettingNotFoundException {
            Integer value = values.get(name);
            if (value == null) throw new SettingNotFoundException();
            return value;
        }

        public static String getString(ContentResolver resolver, String name) {
            Integer value = values.get(name);
            return value == null ? null : value.toString();
        }

        public static boolean putInt(ContentResolver resolver, String name, int value) {
            if (!granted || revokedLate) throw new SecurityException();
            values.put(name, value);
            return true;
        }
    }
}
