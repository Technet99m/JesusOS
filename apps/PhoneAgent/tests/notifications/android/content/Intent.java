package android.content;

import android.os.Bundle;

public final class Intent {
    public static final int FLAG_RECEIVER_FOREGROUND = 0x10000000;
    public Bundle results;
    public int flags, source = -1;

    public Intent addFlags(int more) {
        flags |= more;
        return this;
    }
}
