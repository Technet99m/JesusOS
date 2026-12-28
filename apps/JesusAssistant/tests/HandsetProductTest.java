package org.jesusos.assistant;

public final class HandsetProductTest {
    public static void main(String[] args) {
        String phone = "lineage_sdk_phone_x86_64";
        if (!HandsetProduct.testEmulator(phone, "ranchu", "userdebug")
                || HandsetProduct.testEmulator(phone, "ranchu", "user")
                || HandsetProduct.testEmulator(phone, "ranchu", "eng")
                || HandsetProduct.testEmulator(phone, "qcom", "userdebug")
                || HandsetProduct.testEmulator("OnePlus8Pro", "ranchu", "userdebug")
                || HandsetProduct.testEmulator("lineage_sdk_phone_arm64", "ranchu", "userdebug")
                || HandsetProduct.testEmulator(null, null, null))
            throw new AssertionError("Unexpected test emulator eligibility");
        String[] products = {"OnePlus8Pro", "lineage_instantnoodlep", "OnePlus8", "", null};
        String[] devices = {"OnePlus8Pro", "instantnoodlep", "instantnoodle", "", null};
        for (String type : new String[] {"userdebug", "user", "eng", null}) {
            for (String brand : new String[] {"OnePlus", "other", null}) {
                for (int i = 0; i < products.length; i++) {
                    for (int j = 0; j < devices.length; j++) {
                        boolean allowed =
                                "userdebug".equals(type)
                                        && "OnePlus".equals(brand)
                                        && i == j
                                        && i < 2;
                        if (HandsetProduct.supported(type, brand, products[i], devices[j])
                                != allowed)
                            throw new AssertionError("Unexpected handset eligibility");
                    }
                }
            }
        }
        System.out.println("Handset product checks passed");
    }
}
