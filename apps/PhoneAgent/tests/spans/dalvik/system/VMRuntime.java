package dalvik.system;

/** Host allocation for the Android 13 SpannableString span table. */
public final class VMRuntime {
    public static VMRuntime getRuntime() {
        return new VMRuntime();
    }

    public Object newUnpaddedArray(Class<?> type, int length) {
        return java.lang.reflect.Array.newInstance(type, length);
    }
}
