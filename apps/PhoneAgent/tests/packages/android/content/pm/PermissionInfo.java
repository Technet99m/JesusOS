package android.content.pm;

public class PermissionInfo {
    public static final int PROTECTION_DANGEROUS = 1, PROTECTION_FLAG_APPOP = 0x40;
    private final boolean dangerous, special;

    PermissionInfo(boolean dangerous, boolean special) {
        this.dangerous = dangerous;
        this.special = special;
    }

    public int getProtection() {
        return dangerous ? PROTECTION_DANGEROUS : 0;
    }

    public int getProtectionFlags() {
        return special ? PROTECTION_FLAG_APPOP : 0;
    }
}
