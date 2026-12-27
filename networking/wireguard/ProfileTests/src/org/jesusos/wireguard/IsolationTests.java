package org.jesusos.wireguard;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One phase of a check that two Android users can each hold a profile with the same ID.
 *
 * <p>The host runs the phases in {@link Phase} order, choosing the user for each. State survives
 * between phases only in this app's private storage and Android Keystore.
 */
public final class IsolationTests extends Instrumentation {
    /** Every phase uses this ID, whichever user it runs as. */
    private static final String ID = "isolation";

    enum Phase {
        owner_seed(true),
        other_seed(false),
        owner_check(true),
        other_clear(false),
        owner_clear(true);

        final boolean owner;

        Phase(boolean owner) {
            this.owner = owner;
        }
    }

    private String phaseName;
    private String stage = "arguments";
    private int network;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phaseName = arguments == null ? null : arguments.getString("phase");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            Phase phase = phase(phaseName);
            stage = "guard";
            requireDisposable(phase);
            network = phase.owner ? 11 : 22;
            switch (phase) {
                case owner_seed:
                case other_seed:
                    seed();
                    break;
                case owner_check:
                    verify();
                    break;
                case other_clear:
                case owner_clear:
                    verify();
                    clear();
                    break;
            }
            result.putString("result", "PASS");
            result.putString("phase", phase.name());
            result.putString("uid", Integer.toString(Process.myUid()));
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            // Report only fixed tokens and a line number, never the failure itself.
            result = new Bundle();
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line(failure));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static Phase phase(String name) {
        for (Phase phase : Phase.values()) if (phase.name().equals(name)) return phase;
        throw new AssertionError();
    }

    /** Nothing is read or written unless this is the test app, on an emulator, as this user. */
    private void requireDisposable(Phase phase) throws Exception {
        Context context = getContext();
        check((context.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        check("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        PackageInfo info =
                context.getPackageManager()
                        .getPackageInfo(context.getPackageName(), PackageManager.GET_PERMISSIONS);
        check(info.requestedPermissions == null);
        UserManager users = context.getSystemService(UserManager.class);
        check(users.isUserUnlocked());
        check(users.isSystemUser() == phase.owner);
    }

    private void seed() throws Exception {
        stage = "empty";
        requireGone();
        stage = "save";
        ProfileChecks checks = new ProfileChecks();
        String text =
                ProfileChecks.file(
                        checks.new Keys().secretText,
                        checks.new Keys().publicText,
                        "DNS = " + resolver() + "\n",
                        ProfileChecks.split(network));
        new ProfileStore(getContext()).save(ID, text);
        // Refuses to replace an existing digest.
        Files.write(
                digestFile().toPath(),
                digest(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        verify();
    }

    /** The saved profile is this user's own and unchanged since it was seeded. */
    private void verify() throws Exception {
        stage = "verify";
        check(new ProfileStore(getContext()).ids().equals(Collections.singletonList(ID)));
        check(keystore().containsAlias(ProfileStore.alias(ID)));
        TunnelProfile profile = new ProfileStore(getContext()).load(ID);
        check(profile.id.equals(ID) && profile.peers.size() == 1);
        List<String> routes = Arrays.asList(ProfileChecks.split(network).split(", "));
        check(profile.routing.allowedIps.equals(routes));
        check(profile.routing.dnsServers.equals(Collections.singletonList(resolver())));
        check(MessageDigest.isEqual(digest(), Files.readAllBytes(digestFile().toPath())));
    }

    private void clear() throws Exception {
        stage = "remove";
        check(new ProfileStore(getContext()).remove(ID));
        Files.delete(digestFile().toPath());
        stage = "gone";
        requireGone();
    }

    private void requireGone() throws Exception {
        ProfileStore store = new ProfileStore(getContext());
        check(store.ids().isEmpty());
        check(!store.file(ID).exists());
        check(!keystore().containsAlias(ProfileStore.alias(ID)));
        check(!digestFile().exists());
    }

    /** Covers the decrypted private key and the exact encrypted file. */
    private byte[] digest() throws Exception {
        ProfileStore store = new ProfileStore(getContext());
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(store.load(ID).privateKey.copyBytes());
        digest.update(Files.readAllBytes(store.file(ID).toPath()));
        return digest.digest();
    }

    /** Outside the store's directory, so the store never sees it. */
    private File digestFile() {
        return new File(getContext().getNoBackupFilesDir(), "isolation.sha256");
    }

    private String resolver() {
        return "10.73." + network + ".53";
    }

    private static KeyStore keystore() throws Exception {
        KeyStore keystore = KeyStore.getInstance(ProfileStore.KEYSTORE);
        keystore.load(null);
        return keystore;
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    /** Innermost line in this file, or 0. Skips {@link #check}. */
    private static int line(Throwable failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().equals(IsolationTests.class.getName())
                    && !frame.getMethodName().equals("check")) {
                return frame.getLineNumber();
            }
        }
        return 0;
    }
}
