package org.jesusos.phoneagent;

import org.json.JSONObject;

import java.util.Map;

/** Shows the page where the user can turn on missing access. It turns nothing on itself. */
final class OpenConsent implements DeviceAction {
    private final Map<String, Consent> consents;

    OpenConsent(Map<String, Consent> consents) {
        this.consents = consents;
    }

    @Override
    public String about() {
        return "Show the user where to turn on missing access. Arguments: consent, a name from"
                + " consents. It opens that page and never grants anything. Tell the user what to"
                + " turn on, then wait for them. unchanged means it is already on.";
    }

    @Override
    public Plan plan(JSONObject args) throws Refusal {
        Object name = args.opt("consent");
        Consent consent = name instanceof String ? consents.get(name) : null;
        if (consent == null || args.length() != 1) throw new Refusal("invalid");
        if (consent.granted.getAsBoolean()) throw new Refusal("unchanged");
        return Plan.free(
                gone -> {
                    consent.open.run();
                    // Android doesn't say whether the page really came to the front.
                    return new JSONObject().put("requested", name).put("how", consent.how);
                });
    }
}
