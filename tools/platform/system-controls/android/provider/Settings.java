package android.provider;

import android.content.ContentResolver;
import android.content.Context;
import android.os.State;

public final class Settings {
    public static final class SettingNotFoundException extends Exception {
        private static final long serialVersionUID = 1;
    }

    public static final class System {
        public static final String SCREEN_BRIGHTNESS = "screen_brightness";
        public static final String SCREEN_BRIGHTNESS_MODE = "screen_brightness_mode";
        public static final int SCREEN_BRIGHTNESS_MODE_AUTOMATIC = 1;

        public static boolean canWrite(Context context) {
            return State.is("write_settings");
        }

        public static int getInt(ContentResolver resolver, String name)
                throws SettingNotFoundException {
            return State.get(name);
        }

        public static boolean putInt(ContentResolver resolver, String name, int value) {
            if (!State.is("write_settings")) throw new SecurityException();
            State.put(name, value);
            return true;
        }
    }
}
