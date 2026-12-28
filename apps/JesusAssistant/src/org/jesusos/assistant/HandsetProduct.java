package org.jesusos.assistant;

/** Product identity only. The caller must still check the system app, user and consent. */
final class HandsetProduct {
    private HandsetProduct() {}

    static boolean testEmulator(String product, String hardware, String type) {
        return "lineage_sdk_phone_x86_64".equals(product)
                && "ranchu".equals(hardware)
                && "userdebug".equals(type);
    }

    static boolean supported(String type, String brand, String product, String device) {
        if (!"userdebug".equals(type) || !"OnePlus".equals(brand)) return false;
        // The device makefile overrides both Android properties with the stock names.
        return ("OnePlus8Pro".equals(product) && "OnePlus8Pro".equals(device))
                || ("lineage_instantnoodlep".equals(product) && "instantnoodlep".equals(device));
    }
}
