package android.provider;

import android.content.ContentResolver;
import android.content.Context;
import android.os.State;

public final class Settings {
    public static final class SettingNotFoundException extends Exception {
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

        public static boolean canWrite(Context context) {
            return State.is("write_settings");
        }

        public static int getInt(ContentResolver resolver, String name)
                throws SettingNotFoundException {
            return State.get(name);
        }

        public static String getString(ContentResolver resolver, String name) {
            return Integer.toString(State.get(name));
        }

        public static boolean putInt(ContentResolver resolver, String name, int value) {
            if (!State.is("write_settings")) throw new SecurityException();
            State.put(name, value);
            return true;
        }
    }
}
