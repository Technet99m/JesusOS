package org.jesusos.phoneagent;

import android.content.Context;
import android.os.State;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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
                Map.of(
                        "consent.open",
                        new OpenConsent(consents),
                        "mail.delete",
                        delete,
                        "packages.stage",
                        new Files(consents.get("mailbox"))));
    }

    /** Takes a file and keeps only its size, if it is the one the runtime read. */
    private static final class Files implements DeviceAction, Upload {
        private final Consent consent;

        Files(Consent consent) {
            this.consent = consent;
        }

        @Override
        public String about() {
            return "Takes a file.";
        }

        @Override
        public List<Consent> needs() {
            return List.of(consent);
        }

        @Override
        public Plan plan(JSONObject args) throws Refusal {
            throw new Refusal("no_file");
        }

        @Override
        public JSONObject receive(JSONObject args, long size, String sha256, Source file)
                throws IOException, Refusal {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] bytes = file.open().readNBytes((int) size);
                if (!HexFormat.of().formatHex(digest.digest(bytes)).equals(sha256))
                    throw new Refusal("damaged");
                State.put("received", bytes.length);
                return new JSONObject().put("file", args.get("file")).put("size", bytes.length);
            } catch (NoSuchAlgorithmException | JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
