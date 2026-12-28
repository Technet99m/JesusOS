package org.jesusos.draftbox;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

/** Host test. Takes one new, empty directory, which it leaves behind. */
public final class DraftsTest {
    public static void main(String[] args) throws IOException {
        File files = new File(args[0]);
        String text = "Running late, see you at 7:30.\nBring the caf\u00e9 menu \ud83d\ude42";
        Drafts drafts = new Drafts(files);

        check(drafts.read(Recipient.MAYA_REED).isEmpty());
        check(match(files, "none"));
        check(!match(files, "maya_reed:" + encode(text)));

        drafts.write(Recipient.MAYA_REED, "Old draft");
        drafts.write(Recipient.MAYA_REED, text);
        check(new Drafts(files).read(Recipient.MAYA_REED).equals(text));
        check(match(files, "maya_reed:" + encode(text)));
        check(!match(files, "none"));
        check(!match(files, "maya_reyes:" + encode(text)));
        check(!match(files, "maya_reed:" + encode(text + " ")));

        drafts.write(Recipient.JONAH_PIKE, "Hi");
        check(!match(files, "maya_reed:" + encode(text)));
        check(match(files, "jonah_pike:" + encode("Hi") + ",maya_reed:" + encode(text)));

        // An interrupted save must not pass.
        File partial = new File(files, "drafts/maya_reyes.txt.new");
        Files.write(partial.toPath(), new byte[] {1});
        check(!match(files, "jonah_pike:" + encode("Hi") + ",maya_reed:" + encode(text)));
        Files.delete(partial.toPath());

        drafts.write(Recipient.MAYA_REED, "");
        drafts.write(Recipient.JONAH_PIKE, "");
        drafts.write(Recipient.JONAH_PIKE, "");
        check(match(files, "none"));

        for (String bad :
                new String[] {
                    null,
                    "",
                    "maya_reed",
                    "maya_reed:",
                    "maya_reed:not base64",
                    "../maya_reed:SGk=",
                    "maya_reed:SGk=,",
                    "maya_reed:SGk=,maya_reed:SGk="
                }) {
            try {
                SavedDrafts.parse(bad);
            } catch (IllegalArgumentException e) {
                continue;
            }
            throw new AssertionError(bad);
        }
        check(Recipient.find("maya_reed") == Recipient.MAYA_REED);
        check(Recipient.find("someone") == null && Recipient.find(null) == null);
        System.out.println("PASS");
    }

    private static boolean match(File files, String expected) throws IOException {
        return SavedDrafts.match(files, SavedDrafts.parse(expected));
    }

    private static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
