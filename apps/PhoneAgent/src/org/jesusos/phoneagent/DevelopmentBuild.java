package org.jesusos.phoneagent;

/** Build eligibility only. The assistant's separate, per-user opt-in still applies. */
final class DevelopmentBuild {
    private DevelopmentBuild() {}

    static boolean supported(
            String type, String product, String device, String brand, boolean builtIn) {
        return "userdebug".equals(type)
                && ("lineage_sdk_phone_x86_64".equals(product)
                        || (builtIn
                                && "lineage_instantnoodlep".equals(product)
                                && "instantnoodlep".equals(device)
                                && "OnePlus".equals(brand)));
    }
}
