package org.jesusos.wireguard;

import android.content.Context;
import android.os.Process;
import android.os.UserManager;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.UnrecoverableKeyException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypted configurations for the Android user this process runs as.
 *
 * <p>Each profile has its own non-exportable Android Keystore key and one file in
 * credential-protected, no-backup storage. Use from one process only. Calls block on disk and
 * Keystore, so keep them off the main thread.
 */
public final class ProfileStore {
    static final int MAX_PROFILES = 32;
    static final String KEYSTORE = "AndroidKeyStore";
    static final String TRANSFORMATION = "AES/GCM/NoPadding";
    static final int TAG_BITS = 128;

    // File layout: version byte, IV, then ciphertext with its GCM tag.
    static final byte VERSION = 1;
    static final int IV_BYTES = 12;
    private static final int HEADER = 1 + IV_BYTES;
    // The importer accepts 65,536 characters, each at most three UTF-8 bytes.
    static final int MAX_FILE = HEADER + 3 * 64 * 1024 + TAG_BITS / 8;

    private static final String NAMESPACE = "org.jesusos.wireguard.profile.v1:";
    private static final String SUFFIX = ".wg";
    /** Has no suffix, so it can never be mistaken for a saved profile. */
    static final String PENDING = "pending";

    // Every instance in the process shares the same files and keys.
    private static final Object LOCK = new Object();

    private final Context context;

    /**
     * @throws IllegalArgumentException for another app's or user's context, or one using
     *     device-protected storage
     */
    public ProfileStore(Context context) {
        if (context.isDeviceProtectedStorage()
                || context.getApplicationInfo().uid != Process.myUid()) {
            throw new IllegalArgumentException("Expected own credential-protected storage");
        }
        this.context = context.getApplicationContext();
        if (this.context.isDeviceProtectedStorage()
                || this.context.getApplicationInfo().uid != Process.myUid()) {
            throw new IllegalArgumentException("Expected own credential-protected storage");
        }
    }

    /**
     * Validate, encrypt and atomically save a configuration, replacing any earlier one with this
     * ID. Nothing is touched if the text is invalid.
     *
     * <p>After a {@link StoreException}, the ID holds either its complete old or complete new data.
     *
     * @throws IllegalArgumentException if the caller-supplied ID is invalid
     */
    public TunnelProfile save(String id, String text) throws ProfileException, StoreException {
        TunnelProfile profile = TunnelProfile.parse(id, text);
        byte[] plain = text.getBytes(StandardCharsets.UTF_8);
        try {
            synchronized (LOCK) {
                File directory = directory();
                File file = new File(directory, id + SUFFIX);
                StructStat current = stat(file);
                boolean replacing = current != null;
                if (replacing) requirePrivateFile(current);
                if (!replacing && list(directory).size() >= MAX_PROFILES) {
                    throw new StoreException(StoreException.Reason.FULL);
                }
                // Publication happens at rename. Never roll a key back after that point,
                // even if the subsequent directory sync fails.
                boolean published = false;
                try {
                    SecretKey key = replacing ? existingKey(id) : newKey(id);
                    Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                    cipher.init(Cipher.ENCRYPT_MODE, key);
                    cipher.updateAAD(associatedData(id));
                    byte[] sealed = cipher.doFinal(plain);
                    byte[] iv = cipher.getIV();
                    if (iv.length != IV_BYTES) throw new GeneralSecurityException();
                    replace(directory, file, new byte[] {VERSION}, iv, sealed);
                    published = true;
                } finally {
                    if (!replacing && !published) keystore().deleteEntry(alias(id));
                }
                sync(directory);
            }
            return profile;
        } catch (GeneralSecurityException
                | IOException
                | ErrnoException
                | RuntimeException failure) {
            // Drop the cause. Provider text is outside our control.
            throw keyFailure(failure);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /**
     * Decrypt, authenticate and parse one saved configuration.
     *
     * @throws IllegalArgumentException if the caller-supplied ID is invalid
     */
    public TunnelProfile load(String id) throws StoreException {
        TunnelPolicy.Config.validateId(id);
        byte[] plain = null;
        try {
            synchronized (LOCK) {
                byte[] data = read(new File(directory(), id + SUFFIX));
                if (data[0] != VERSION) throw new StoreException(StoreException.Reason.UNREADABLE);
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(
                        Cipher.DECRYPT_MODE,
                        existingKey(id),
                        new GCMParameterSpec(TAG_BITS, data, 1, IV_BYTES));
                cipher.updateAAD(associatedData(id));
                plain = cipher.doFinal(data, HEADER, data.length - HEADER);
            }
            return TunnelProfile.parse(id, new String(plain, StandardCharsets.UTF_8));
        } catch (AEADBadTagException | ProfileException damaged) {
            throw new StoreException(StoreException.Reason.UNREADABLE);
        } catch (GeneralSecurityException
                | IOException
                | ErrnoException
                | RuntimeException failure) {
            throw keyFailure(failure);
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    /** Saved IDs in sorted order, including any that can no longer be read. */
    public List<String> ids() throws StoreException {
        try {
            synchronized (LOCK) {
                return Collections.unmodifiableList(list(directory()));
            }
        } catch (IOException | ErrnoException | RuntimeException failure) {
            throw new StoreException(StoreException.Reason.FAILED);
        }
    }

    /**
     * Delete a profile's key, then its file. Repeat the call if it throws.
     *
     * @return whether a saved file existed
     * @throws IllegalArgumentException if the caller-supplied ID is invalid
     */
    public boolean remove(String id) throws StoreException {
        TunnelPolicy.Config.validateId(id);
        try {
            synchronized (LOCK) {
                File directory = directory();
                // Without its key, a copy left on flash or in the pending file is useless.
                keystore().deleteEntry(alias(id));
                boolean existed = Files.deleteIfExists(new File(directory, id + SUFFIX).toPath());
                sync(directory);
                return existed;
            }
        } catch (GeneralSecurityException
                | IOException
                | ErrnoException
                | RuntimeException failure) {
            throw new StoreException(StoreException.Reason.FAILED);
        }
    }

    static String alias(String id) {
        return NAMESPACE + id;
    }

    /** Ties the ciphertext to its format and profile ID. */
    static byte[] associatedData(String id) {
        return (NAMESPACE + id).getBytes(StandardCharsets.UTF_8);
    }

    File file(String id) {
        return new File(path(), id + SUFFIX);
    }

    private File path() {
        return new File(context.getNoBackupFilesDir(), "wireguard");
    }

    private File directory() throws StoreException, ErrnoException {
        if (!context.getSystemService(UserManager.class).isUserUnlocked()) {
            throw new StoreException(StoreException.Reason.LOCKED);
        }
        File directory = path();
        File parent = directory.getParentFile();
        requireDirectory(Os.lstat(parent.getPath()), false);
        StructStat existing = stat(directory);
        if (existing == null) {
            Os.mkdir(directory.getPath(), 0700);
            sync(parent);
            existing = Os.lstat(directory.getPath());
        }
        requireDirectory(existing, true);
        return directory;
    }

    /** Only ENOENT permits creation. In particular, a dangling link is an existing entry. */
    private static StructStat stat(File file) throws ErrnoException {
        try {
            return Os.lstat(file.getPath());
        } catch (ErrnoException failure) {
            if (failure.errno == OsConstants.ENOENT) return null;
            throw failure;
        }
    }

    private static void requireDirectory(StructStat info, boolean privateMode)
            throws StoreException {
        if (!OsConstants.S_ISDIR(info.st_mode)
                || info.st_uid != Process.myUid()
                || (privateMode && (info.st_mode & 0777) != 0700)) {
            throw new StoreException(StoreException.Reason.FAILED);
        }
    }

    private static void requirePrivateFile(StructStat info) throws StoreException {
        if (!OsConstants.S_ISREG(info.st_mode)
                || info.st_uid != Process.myUid()
                || info.st_nlink != 1
                || (info.st_mode & 0777) != 0600) {
            throw new StoreException(StoreException.Reason.UNREADABLE);
        }
    }

    private static final int READ_FLAGS =
            OsConstants.O_RDONLY
                    | OsConstants.O_CLOEXEC
                    | OsConstants.O_NOFOLLOW
                    | OsConstants.O_NONBLOCK;

    private static byte[] read(File file) throws ErrnoException, IOException, StoreException {
        StructStat before = stat(file);
        if (before == null) throw new StoreException(StoreException.Reason.MISSING);
        requirePrivateFile(before);
        FileDescriptor descriptor = Os.open(file.getPath(), READ_FLAGS, 0);
        try {
            StructStat actual = Os.fstat(descriptor);
            requirePrivateFile(actual);
            if (actual.st_dev != before.st_dev
                    || actual.st_ino != before.st_ino
                    || actual.st_size < HEADER + TAG_BITS / 8
                    || actual.st_size > MAX_FILE) {
                throw new StoreException(StoreException.Reason.UNREADABLE);
            }
            byte[] data = new byte[(int) actual.st_size];
            for (int done = 0; done < data.length; ) {
                int n = Os.read(descriptor, data, done, data.length - done);
                if (n <= 0) throw new StoreException(StoreException.Reason.UNREADABLE);
                done += n;
            }
            if (Os.read(descriptor, new byte[1], 0, 1) != 0) {
                throw new StoreException(StoreException.Reason.UNREADABLE);
            }
            return data;
        } finally {
            Os.close(descriptor);
        }
    }

    private static List<String> list(File directory) throws IOException {
        String[] names = directory.list();
        if (names == null) throw new IOException();
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            if (name.endsWith(SUFFIX)) {
                String id = name.substring(0, name.length() - SUFFIX.length());
                try {
                    TunnelPolicy.Config.validateId(id);
                    ids.add(id);
                } catch (IllegalArgumentException invalid) {
                    // A foreign file is not a profile. Never return its name to a caller.
                }
            }
        }
        Collections.sort(ids);
        return ids;
    }

    /** Providers may wrap the actual key failure. Never expose their exception text. */
    static StoreException keyFailure(Throwable failure) {
        boolean unrecoverable = false;
        for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause()) {
            if (failure instanceof KeyPermanentlyInvalidatedException) {
                return new StoreException(StoreException.Reason.UNREADABLE);
            }
            if (failure instanceof android.security.KeyStoreException) {
                int code = ((android.security.KeyStoreException) failure).getNumericErrorCode();
                if (code == android.security.KeyStoreException.ERROR_KEY_DOES_NOT_EXIST
                        || code == android.security.KeyStoreException.ERROR_KEY_CORRUPTED) {
                    return new StoreException(StoreException.Reason.UNREADABLE);
                }
                // A service or authentication error can surface as UnrecoverableKeyException.
                return new StoreException(StoreException.Reason.FAILED);
            }
            if (failure instanceof UnrecoverableKeyException) unrecoverable = true;
        }
        return new StoreException(
                unrecoverable ? StoreException.Reason.UNREADABLE : StoreException.Reason.FAILED);
    }

    private static KeyStore keystore() throws GeneralSecurityException, IOException {
        KeyStore keystore = KeyStore.getInstance(KEYSTORE);
        keystore.load(null);
        return keystore;
    }

    private static SecretKey existingKey(String id)
            throws GeneralSecurityException, IOException, StoreException {
        SecretKey key = (SecretKey) keystore().getKey(alias(id), null);
        if (key == null) throw new StoreException(StoreException.Reason.UNREADABLE);
        return key;
    }

    /** Replaces any key left behind by an interrupted first save. */
    private static SecretKey newKey(String id) throws GeneralSecurityException {
        KeyGenerator generator =
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(
                new KeyGenParameterSpec.Builder(
                                alias(id),
                                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build());
        return generator.generateKey();
    }

    /** AtomicFile only logs a failed sync or rename, so do each step here and report failures. */
    private static void replace(File directory, File file, byte[]... parts)
            throws IOException, ErrnoException {
        File pending = new File(directory, PENDING);
        StructStat previous = stat(pending);
        if (previous != null) {
            // Only discard a private staging file left by an interrupted save.
            if (!OsConstants.S_ISREG(previous.st_mode)
                    || previous.st_uid != Process.myUid()
                    || previous.st_nlink != 1
                    || (previous.st_mode & 0777) != 0600) {
                throw new IOException();
            }
            Files.delete(pending.toPath());
        }
        int flags =
                OsConstants.O_WRONLY
                        | OsConstants.O_CREAT
                        | OsConstants.O_EXCL
                        | OsConstants.O_NOFOLLOW
                        | OsConstants.O_CLOEXEC;
        FileDescriptor out = Os.open(pending.getPath(), flags, 0600);
        boolean renamed = false;
        try {
            try {
                for (byte[] part : parts) {
                    for (int done = 0; done < part.length; ) {
                        int n = Os.write(out, part, done, part.length - done);
                        if (n <= 0) throw new IOException();
                        done += n;
                    }
                }
                Os.fsync(out);
            } finally {
                Os.close(out);
            }
            Os.rename(pending.getPath(), file.getPath());
            renamed = true;
        } finally {
            if (!renamed) Files.deleteIfExists(pending.toPath());
        }
    }

    /** Make a rename or deletion survive power loss. */
    private static void sync(File directory) throws ErrnoException, StoreException {
        FileDescriptor descriptor = Os.open(directory.getPath(), READ_FLAGS, 0);
        try {
            requireDirectory(Os.fstat(descriptor), false);
            Os.fsync(descriptor);
        } finally {
            Os.close(descriptor);
        }
    }
}
