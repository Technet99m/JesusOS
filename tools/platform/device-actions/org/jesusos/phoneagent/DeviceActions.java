package org.jesusos.phoneagent;

import android.content.Context;
import android.os.State;

import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The real consent.open, and a mailbox whose mail can change or be deleted for good. */
final class DeviceActions {
    static Map<String, DeviceAction> all(Context context, Map<String, Consent> consents) {
        DeviceAction delete =
                new DeviceAction() {
                    @Override
                    public String about() {
                        return "Delete mail for good. Arguments: folder.";
                    }

                    @Override
                    public List<Consent> needs() {
                        return List.of(consents.get("mailbox"));
                    }

                    @Override
                    public Plan plan(JSONObject args) throws Refusal {
                        if (args.length() != 1 || !"Trash".equals(args.opt("folder")))
                            throw new Refusal("invalid");
                        int mails = State.get("mails");
                        if (mails == 0) throw new Refusal("empty");
                        return Plan.ask(
                                AskFirst.DELETE,
                                "Delete this mail for good?",
                                "Trash: " + mails + " messages",
                                "Mail · org.mail",
                                gone -> {
                                    State.put("deleted", State.get("deleted") + mails);
                                    State.put("mails", 0);
                                    return new JSONObject().put("deleted", mails);
                                });
                    }
                };
        return new TreeMap<>(
                Map.of("consent.open", new OpenConsent(consents), "mail.delete", delete));
    }
}
