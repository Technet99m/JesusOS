package org.jesusos.phoneagent;

/** Build eligibility only. The assistant's separate, per-user opt-in still applies. */
final class DevelopmentBuild {
    private DevelopmentBuild() {}

    static boolean supported(
            String type, String product, String device, String brand, boolean builtIn) {
        if (!"userdebug".equals(type)) return false;
        if ("lineage_sdk_phone_x86_64".equals(product)) return true;
        if (!builtIn || !"OnePlus".equals(brand)) return false;
        // Lineage can override both product properties in lineage_instantnoodlep.mk.
        return ("lineage_instantnoodlep".equals(product) && "instantnoodlep".equals(device))
                || ("OnePlus8Pro".equals(product) && "OnePlus8Pro".equals(device));
    }
}
