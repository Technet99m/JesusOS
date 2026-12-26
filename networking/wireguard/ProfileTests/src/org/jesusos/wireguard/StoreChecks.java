package org.jesusos.wireguard;

import android.content.Context;
import android.os.Process;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.InvalidAlgorithmParameterException;
import java.security.KeyStore;
import java.security.ProviderException;
import java.security.UnrecoverableKeyException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;

/**
 * {@link ProfileStore} checks against the device's real Android Keystore and file system.
 *
 * <p>Clears this test app's own store. Configurations use the per-run keys of {@link
 * ProfileChecks}, so the same log audit covers them.
 */
final class StoreChecks {
    enum Case {
        roundtrip,
        atrest,
        binding,
        tampering,
        invalid,
        interrupted,
        bounds,
        removal
    }

    private final Context context;
    private final ProfileChecks checks;
    private ProfileStore store;
    String hardLinkResult;

    StoreChecks(Context context, ProfileChecks checks) {
        this.context = context;
        this.checks = checks;
    }

    void run(Case test) throws Exception {
        store = new ProfileStore(context);
        clear();
        try {
            switch (test) {
                case roundtrip:
                    roundtrip();
                    break;
                case atrest:
                    atrest();
                    break;
                case binding:
                    binding();
                    break;
                case tampering:
                    tampering();
                    break;
                case invalid:
                    invalid();
                    break;
                case interrupted:
                    interrupted();
                    break;
                case bounds:
                    bounds();
                    break;
                case removal:
                    removal();
                    break;
            }
        } finally {
            clear();
        }
    }

    static String names() {
        List<String> names = new ArrayList<>();
        for (Case test : Case.values()) names.add(test.name());
        return String.join(",", names);
    }

    /** Line in the failing case's own method, or 0. */
    static int line(Throwable failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (!frame.getClassName().equals(StoreChecks.class.getName())) continue;
            for (Case test : Case.values()) {
                if (frame.getMethodName().equals(test.name())) return frame.getLineNumber();
            }
        }
        return 0;
    }

    private static void check(boolean ok) {
        ProfileChecks.check(ok);
    }

    private void clear() throws Exception {
        for (String id : store.ids()) store.remove(id);
        check(store.ids().isEmpty());
    }

    /** One generated configuration and the key that identifies it after a load. */
    private final class Fixture {
        final ProfileChecks.Keys keys = checks.new Keys();
        final String text =
                ProfileChecks.file(
                        keys.secretText,
                        checks.new Keys().publicText,
                        "DNS = 10.73.1.53\n",
                        ProfileChecks.split(1));

        Fixture() throws Exception {}
    }

    /** Load through a new instance, so nothing can come from memory. */
    private void holds(String id, Fixture expected) throws Exception {
        TunnelProfile profile = new ProfileStore(context).load(id);
        check(profile.id.equals(id));
        check(Arrays.equals(profile.privateKey.copyBytes(), expected.keys.secret));
        check(profile.peers.size() == 1 && profile.routing.dnsServers.size() == 1);
    }

    private void refuses(StoreException.Reason reason, ProfileChecks.Action action) {
        check(checks.rejected(StoreException.class, action).reason == reason);
    }

    private void unreadable(String id) {
        refuses(StoreException.Reason.UNREADABLE, () -> store.load(id));
    }

    private byte[] read(String id) throws Exception {
        return Files.readAllBytes(store.file(id).toPath());
    }

    private void write(String id, byte[] data) throws Exception {
        Files.write(store.file(id).toPath(), data);
    }

    private static KeyStore keystore() throws Exception {
        KeyStore keystore = KeyStore.getInstance(ProfileStore.KEYSTORE);
        keystore.load(null);
        return keystore;
    }

    private static SecretKey key(String id) throws Exception {
        return (SecretKey) keystore().getKey(ProfileStore.alias(id), null);
    }

    /** Build a file with the real key of one profile and the associated data of another. */
    private static byte[] seal(String keyId, String dataId, String text) throws Exception {
        Cipher cipher = Cipher.getInstance(ProfileStore.TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key(keyId));
        cipher.updateAAD(ProfileStore.associatedData(dataId));
        byte[] sealed = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(ProfileStore.VERSION);
        out.write(cipher.getIV());
        out.write(sealed);
        return out.toByteArray();
    }

    private void roundtrip() throws Exception {
        Fixture a = new Fixture();
        Fixture b = new Fixture();
        refuses(StoreException.Reason.MISSING, () -> store.load("a"));
        check(store.save("a", a.text).id.equals("a"));
        store.save("b", b.text);
        check(new ProfileStore(context).ids().equals(Arrays.asList("a", "b")));
        holds("a", a);
        holds("b", b);

        Fixture next = new Fixture();
        store.save("a", next.text);
        holds("a", next);
        holds("b", b);
        // Valid IDs that look like special paths stay inside the store.
        store.save("..", a.text);
        holds("..", a);
        check(store.ids().equals(Arrays.asList("..", "a", "b")));
        checks.rejected(IllegalArgumentException.class, () -> store.save("../a", a.text));
        checks.rejected(IllegalArgumentException.class, () -> store.load("../a"));
        checks.rejected(IllegalArgumentException.class, () -> store.remove("../a"));
    }

    private void atrest() throws Exception {
        Fixture a = new Fixture();
        store.save("a", a.text);
        byte[] first = read("a");
        String raw = new String(first, StandardCharsets.ISO_8859_1);
        check(!checks.discloses(raw));
        check(!raw.contains(new String(a.keys.secret, StandardCharsets.ISO_8859_1)));
        // The same text never repeats an IV or ciphertext.
        store.save("a", a.text);
        byte[] second = read("a");
        check(first.length == second.length);
        int body = 1 + ProfileStore.IV_BYTES;
        check(!Arrays.equals(Arrays.copyOf(first, body), Arrays.copyOf(second, body)));
        check(
                !Arrays.equals(
                        Arrays.copyOfRange(first, body, first.length),
                        Arrays.copyOfRange(second, body, second.length)));

        File file = store.file("a");
        File directory = file.getParentFile();
        check(directory.getParentFile().equals(context.getNoBackupFilesDir()));
        StructStat fileStat = Os.lstat(file.getPath());
        StructStat directoryStat = Os.lstat(directory.getPath());
        check((fileStat.st_mode & 0777) == 0600 && (directoryStat.st_mode & 0777) == 0700);
        check(fileStat.st_uid == Process.myUid() && directoryStat.st_uid == Process.myUid());
        check(directory.list().length == 1);
        Context device = context.createDeviceProtectedStorageContext();
        checks.rejected(IllegalArgumentException.class, () -> new ProfileStore(device));

        SecretKey key = key("a");
        check(key.getEncoded() == null);
        KeyInfo info =
                (KeyInfo)
                        SecretKeyFactory.getInstance(key.getAlgorithm(), ProfileStore.KEYSTORE)
                                .getKeySpec(key, KeyInfo.class);
        check(info.getKeySize() == 256 && info.getOrigin() == KeyProperties.ORIGIN_GENERATED);
        check(
                info.getPurposes()
                        == (KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT));
        check(Arrays.equals(info.getBlockModes(), new String[] {KeyProperties.BLOCK_MODE_GCM}));
        // Keystore must refuse an IV chosen by the caller.
        Cipher cipher = Cipher.getInstance(ProfileStore.TRANSFORMATION);
        boolean refused = false;
        try {
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    key,
                    new GCMParameterSpec(ProfileStore.TAG_BITS, new byte[ProfileStore.IV_BYTES]));
        } catch (InvalidAlgorithmParameterException expected) {
            refused = true;
        }
        check(refused);

        // A readable copy with the right key and ID would pass authentication through a link.
        File copy = new File(directory, "parked");
        Files.move(file.toPath(), copy.toPath());
        try {
            Os.symlink(copy.getPath(), file.getPath());
            try {
                unreadable("a");
                refuses(StoreException.Reason.UNREADABLE, () -> store.save("a", a.text));
                check(Files.isSymbolicLink(file.toPath()));
                check(Arrays.equals(Files.readAllBytes(copy.toPath()), second));
            } finally {
                Files.delete(file.toPath());
            }
            Os.symlink(new File(directory, "absent").getPath(), file.getPath());
            try {
                unreadable("a");
                refuses(StoreException.Reason.UNREADABLE, () -> store.save("a", a.text));
                check(Files.isSymbolicLink(file.toPath()));
            } finally {
                Files.delete(file.toPath());
            }
        } finally {
            Files.move(copy.toPath(), file.toPath());
        }
        holds("a", a);
        // On enforcing Android images the application domain may be unable to
        // create a hard link at all. Distinguish this from testing st_nlink in the store.
        try {
            Os.link(file.getPath(), copy.getPath());
        } catch (ErrnoException denied) {
            if (denied.errno != OsConstants.EACCES && denied.errno != OsConstants.EPERM)
                throw denied;
            check(Files.notExists(copy.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
            check(Os.lstat(file.getPath()).st_nlink == 1);
            holds("a", a);
            hardLinkResult = denied.errno == OsConstants.EACCES ? "EACCES" : "EPERM";
        }
        if (hardLinkResult == null) {
            try {
                check(Os.lstat(file.getPath()).st_nlink == 2);
                unreadable("a");
                refuses(StoreException.Reason.UNREADABLE, () -> store.save("a", a.text));
                hardLinkResult = "store_rejected";
            } finally {
                Files.delete(copy.toPath());
            }
        }
        Os.chmod(file.getPath(), 0400);
        try {
            unreadable("a");
        } finally {
            Os.chmod(file.getPath(), 0600);
        }

        File parked = new File(directory.getParentFile(), "parked-store");
        Files.move(directory.toPath(), parked.toPath());
        try {
            Os.symlink(parked.getPath(), directory.getPath());
            try {
                refuses(StoreException.Reason.FAILED, () -> store.load("a"));
                refuses(StoreException.Reason.FAILED, () -> store.save("a", a.text));
                refuses(StoreException.Reason.FAILED, () -> store.remove("a"));
                refuses(StoreException.Reason.FAILED, store::ids);
            } finally {
                Files.delete(directory.toPath());
            }
        } finally {
            Files.move(parked.toPath(), directory.toPath());
        }
        holds("a", a);
    }

    private void binding() throws Exception {
        Fixture a = new Fixture();
        Fixture b = new Fixture();
        store.save("a", a.text);
        store.save("b", b.text);
        // Control: a file sealed here with the right ID loads.
        write("a", seal("a", "a", a.text));
        holds("a", a);
        // The right key with another ID does not.
        write("a", seal("a", "b", a.text));
        unreadable("a");
        // Neither does a whole file moved between IDs.
        write("a", read("b"));
        unreadable("a");
        holds("b", b);
        // Authenticated data still has to be a valid configuration.
        write("a", seal("a", "a", "[Interface]\n"));
        unreadable("a");
        store.save("a", a.text);
        holds("a", a);
    }

    private void tampering() throws Exception {
        Fixture a = new Fixture();
        store.save("a", a.text);
        byte[] good = read("a");
        int body = 1 + ProfileStore.IV_BYTES;
        for (int offset : new int[] {0, 1, body - 1, body, good.length / 2, good.length - 1}) {
            byte[] bad = good.clone();
            bad[offset] ^= 1;
            write("a", bad);
            unreadable("a");
        }
        for (int length : new int[] {0, 1, body, body + 15, good.length - 1, good.length + 1}) {
            write("a", Arrays.copyOf(good, length));
            unreadable("a");
        }
        write("a", new byte[ProfileStore.MAX_FILE + 1]);
        unreadable("a");
        write("a", good);
        holds("a", a);

        // Simulate provider exceptions without changing device authentication or user settings.
        for (Exception failure :
                new Exception[] {
                    new UnrecoverableKeyException(a.keys.secretText),
                    new KeyPermanentlyInvalidatedException(a.keys.secretText)
                }) {
            refuses(
                    StoreException.Reason.UNREADABLE,
                    () -> {
                        throw ProfileStore.keyFailure(failure);
                    });
            refuses(
                    StoreException.Reason.UNREADABLE,
                    () -> {
                        throw ProfileStore.keyFailure(new ProviderException(failure));
                    });
        }
        refuses(
                StoreException.Reason.FAILED,
                () -> {
                    throw ProfileStore.keyFailure(new ProviderException(a.keys.secretText));
                });

        // Losing the key is reported. Saving must not quietly create another.
        keystore().deleteEntry(ProfileStore.alias("a"));
        unreadable("a");
        refuses(StoreException.Reason.UNREADABLE, () -> store.save("a", a.text));
        check(key("a") == null && Arrays.equals(read("a"), good));
        check(store.remove("a"));
        store.save("a", a.text);
        holds("a", a);
    }

    private void invalid() throws Exception {
        Fixture a = new Fixture();
        store.save("a", a.text);
        byte[] good = read("a");
        Fixture other = new Fixture();
        for (String bad :
                new String[] {
                    "",
                    other.keys.secretText,
                    other.text + "PostUp = " + other.keys.secretText + "\n",
                    other.text.replace("192.0.2.1:", "peer.invalid:"),
                    other.text.replace(other.keys.secretText, other.keys.secretText + "x")
                }) {
            checks.rejected(ProfileException.class, () -> store.save("a", bad));
            checks.rejected(ProfileException.class, () -> store.save("new", bad));
        }
        check(Arrays.equals(read("a"), good));
        holds("a", a);
        check(store.ids().equals(Arrays.asList("a")) && key("new") == null);

        // Unrecognized names never reach callers as IDs or get deleted by a save.
        File directory = store.file("a").getParentFile();
        for (String name : new String[] {".wg", "bad id.wg", "foreign"}) {
            File extra = new File(directory, name);
            check(extra.createNewFile());
            try {
                check(store.ids().equals(Arrays.asList("a")));
                store.save("a", a.text);
                check(extra.isFile());
            } finally {
                Files.delete(extra.toPath());
            }
        }
    }

    private void interrupted() throws Exception {
        Fixture a = new Fixture();
        store.save("a", a.text);
        byte[] good = read("a");
        File pending = new File(store.file("a").getParentFile(), ProfileStore.PENDING);
        // A partial write from a killed process is ignored, then replaced.
        Files.write(pending.toPath(), Arrays.copyOf(good, good.length / 2));
        Os.chmod(pending.getPath(), 0600);
        check(store.ids().equals(Arrays.asList("a")));
        holds("a", a);
        Fixture next = new Fixture();
        store.save("a", next.text);
        holds("a", next);
        check(!pending.exists());

        // A save that cannot write leaves the old file alone.
        good = read("a");
        File blocker = new File(pending, "blocker");
        check(pending.mkdir() && blocker.createNewFile());
        try {
            refuses(StoreException.Reason.FAILED, () -> store.save("a", a.text));
            refuses(StoreException.Reason.FAILED, () -> store.save("new", a.text));
            check(key("new") == null && !store.file("new").exists());
            check(Arrays.equals(read("a"), good));
            holds("a", next);
            check(store.ids().equals(Arrays.asList("a")));
        } finally {
            check(blocker.delete() && pending.delete());
        }
        Os.symlink(store.file("a").getPath(), pending.getPath());
        try {
            refuses(StoreException.Reason.FAILED, () -> store.save("new", a.text));
            check(key("new") == null && Files.isSymbolicLink(pending.toPath()));
            holds("a", next);
        } finally {
            Files.delete(pending.toPath());
        }

        // A process killed after creating a key but before rename cannot run cleanup.
        store.save("new", next.text);
        byte[] interrupted = read("new");
        Files.delete(store.file("new").toPath());
        check(key("new") != null);
        store.save("new", a.text);
        holds("new", a);
        byte[] current = read("new");
        write("new", interrupted);
        unreadable("new");
        write("new", current);
        holds("new", a);
    }

    private void bounds() throws Exception {
        Fixture a = new Fixture();
        // The largest import: 65,536 characters, mostly three-byte ones in a comment.
        char[] filler = new char[64 * 1024 - a.text.length() - 1];
        Arrays.fill(filler, '\u20ac');
        String largest = a.text + "#" + new String(filler);
        store.save("p0", largest);
        holds("p0", a);
        checks.rejected(ProfileException.class, () -> store.save("p0", largest + "x"));
        holds("p0", a);

        for (int i = 1; i < ProfileStore.MAX_PROFILES; i++) store.save("p" + i, a.text);
        check(store.ids().size() == ProfileStore.MAX_PROFILES);
        refuses(StoreException.Reason.FULL, () -> store.save("extra", a.text));
        check(key("extra") == null);
        // A full store still accepts replacements, and removal makes room.
        Fixture next = new Fixture();
        store.save("p1", next.text);
        holds("p1", next);
        check(store.remove("p2"));
        store.save("extra", a.text);
        check(store.ids().size() == ProfileStore.MAX_PROFILES);
    }

    private void removal() throws Exception {
        Fixture a = new Fixture();
        Fixture b = new Fixture();
        store.save("a", a.text);
        store.save("b", b.text);
        byte[] old = read("a");
        check(store.remove("a") && !store.remove("a"));
        check(!store.file("a").exists() && key("a") == null);
        refuses(StoreException.Reason.MISSING, () -> store.load("a"));
        holds("b", b);
        // A recovered copy stays unreadable, even after the ID is used again.
        write("a", old);
        unreadable("a");
        check(store.remove("a"));
        store.save("a", a.text);
        write("a", old);
        unreadable("a");
    }
}
