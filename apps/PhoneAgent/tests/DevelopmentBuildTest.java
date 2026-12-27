package org.jesusos.phoneagent;

public class DevelopmentBuildTest {
    public static void main(String[] args) {
        String product = "lineage_instantnoodlep", device = "instantnoodlep";
        String override = "OnePlus8Pro";
        for (boolean installed : new boolean[] {true, false}) {
            check(true, "userdebug", "lineage_sdk_phone_x86_64", "emu64x", "Android", installed);
            check(installed, "userdebug", product, device, "OnePlus", installed);
            check(installed, "userdebug", override, override, "OnePlus", installed);
            check(false, "userdebug", product, override, "OnePlus", installed);
            check(false, "userdebug", override, device, "OnePlus", installed);
            check(false, "userdebug", "OnePlus8", "OnePlus8", "OnePlus", installed);
            check(false, "userdebug", override, override, "Android", installed);
            check(false, "userdebug", override, override, "oneplus", installed);
            check(false, "userdebug", product, device, "Android", installed);
            check(false, "userdebug", product, "instantnoodle", "OnePlus", installed);
            check(false, "userdebug", "lineage_instantnoodle", device, "OnePlus", installed);
            for (String type : new String[] {"user", "eng", ""}) {
                check(false, type, product, device, "OnePlus", installed);
                check(false, type, override, override, "OnePlus", installed);
                check(false, type, "lineage_sdk_phone_x86_64", "emu64x", "Android", installed);
            }
        }
    }

    private static void check(
            boolean expected,
            String type,
            String product,
            String device,
            String brand,
            boolean installed) {
        if (DevelopmentBuild.supported(type, product, device, brand, installed) != expected)
            throw new AssertionError(product);
    }
}
