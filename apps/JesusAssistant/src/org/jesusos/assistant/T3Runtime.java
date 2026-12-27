package org.jesusos.assistant;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.SystemClock;
import android.os.UserManager;
import android.system.Os;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONObject;

/** Owns a loopback T3 server and an authenticated local client under this app's profile UID. */
final class T3Runtime {
    private static final String BIN = "/product/bin/jos";
    private static final File DISCARD = new File("/dev/null");
    private static Process server;
    private static int port;
    private static String readiness;

    private static String secret() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder result = new StringBuilder(64);
        for (byte b : bytes) result.append(Integer.toHexString((b & 255) | 256).substring(1));
        return result.toString();
    }

    private static final Object requests = new Object();

    private T3Runtime() {}

    private static File directory(File parent, String name) throws Exception {
        File dir = new File(parent, name);
        if ((!dir.mkdir() && !dir.isDirectory()) || !dir.equals(dir.getCanonicalFile()))
            throw new IOException();
        Os.chmod(dir.getPath(), 0700);
        return dir;
    }

    private static ProcessBuilder process(Context app, String... command) throws Exception {
        File home = directory(app.getNoBackupFilesDir(), "local");
        File base = directory(home, "t3");
        File work = directory(home, "Projects");
        File state = directory(base, "userdata");
        File settings = new File(state, "settings.json");
        if (settings.createNewFile()) {
            try (FileOutputStream config = new FileOutputStream(settings)) {
                config.write(
                        "{\"enableProviderUpdateChecks\":false}".getBytes(StandardCharsets.UTF_8));
            }
        }
        ProcessBuilder pb = new ProcessBuilder(command).directory(work).redirectError(DISCARD);
        Map<String, String> env = pb.environment();
        env.clear();
        env.put("HOME", home.getPath());
        env.put("TMPDIR", directory(home, "tmp").getPath());
        env.put("PATH", BIN + ":/system/bin");
        env.put("LD_LIBRARY_PATH", BIN);
        env.put("T3_BIN", BIN + "/t3");
        env.put("T3_BASE_DIR", base.getPath());
        env.put("T3_WORK", work.getPath());
        env.put("T3_PORT", Integer.toString(port));
        env.put("T3CODE_TELEMETRY_ENABLED", "false");
        env.put("DO_NOT_TRACK", "1");
        env.put("LANG", "C.UTF-8");
        return pb;
    }

    static synchronized void start(Context app) throws Exception {
        if (!"lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                || !"userdebug".equals(Build.TYPE)
                || (app.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || !app.getSystemService(UserManager.class).isUserUnlocked())
            throw new SecurityException();
        if (server != null && server.isAlive()) return;
        if (!new File(BIN, "t3").canExecute()) throw new FileNotFoundException();
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        String base = new File(app.getNoBackupFilesDir(), "local/t3").getPath();
        ProcessBuilder pb =
                process(
                        app,
                        BIN + "/t3",
                        "serve",
                        "--mode",
                        "web",
                        "--host",
                        "127.0.0.1",
                        "--port",
                        Integer.toString(port),
                        "--base-dir",
                        base,
                        "--no-browser",
                        "--bootstrap-fd",
                        "0");
        String unused = secret();
        readiness = secret();
        JSONObject boot =
                new JSONObject()
                        .put("mode", "desktop")
                        .put("noBrowser", true)
                        .put("port", port)
                        .put("host", "127.0.0.1")
                        .put("desktopBootstrapToken", unused)
                        .put("desktopBootstrapSecret", unused)
                        .put("desktopReadinessSecret", readiness)
                        .put("tailscaleServeEnabled", false)
                        .put("tailscaleServePort", 443);
        server = pb.redirectOutput(DISCARD).start();
        try (java.io.OutputStream in = server.getOutputStream()) {
            in.write((boot.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            server.destroyForcibly();
            throw e;
        }
        Log.i("LocalRuntime", "started");
    }

    static JSONObject call(Context app, String op, String thread, String title) throws Exception {
        synchronized (requests) {
            start(app);
            JSONObject request =
                    new JSONObject()
                            .put("operation", op)
                            .put("threadId", thread)
                            .put("title", title);
            long until = SystemClock.elapsedRealtime() + 20000;
            do {
                if (!server.isAlive()) {
                    Log.w("LocalRuntime", "server exited " + server.exitValue());
                    throw new IOException();
                }
                JSONObject reply = query(app, request);
                if (!reply.has("error")) {
                    Log.i("LocalRuntime", "connected");
                    return reply;
                }
                String error = reply.optString("error");
                if (!"server_unavailable".equals(error) || !"list".equals(op)) {
                    if (error.matches(
                            "bad_request|bad_config|server_unavailable|server_untrusted|auth_failed|project_failed|thread_not_found|thread_failed|timeout|internal"))
                        Log.w("LocalRuntime", error);
                    throw new IOException();
                }
                Thread.sleep(400);
            } while (SystemClock.elapsedRealtime() < until);
            Log.w("LocalRuntime", "readiness timeout");
            throw new TimeoutException();
        }
    }

    private static JSONObject query(Context app, JSONObject request) throws Exception {
        ProcessBuilder client = process(app, BIN + "/t3bridge");
        client.environment().put("T3_READINESS_SECRET", readiness);
        Process bridge = client.start();
        try {
            try (java.io.OutputStream in = bridge.getOutputStream()) {
                in.write((request.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            FutureTask<String> read =
                    new FutureTask<>(
                            () -> {
                                try (InputStream in = bridge.getInputStream()) {
                                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                                    byte[] buf = new byte[8192];
                                    for (int n; (n = in.read(buf)) != -1; ) {
                                        if (out.size() + n > 4194304) throw new IOException();
                                        out.write(buf, 0, n);
                                    }
                                    return out.toString("UTF-8");
                                }
                            });
            new Thread(read, "local-response").start();
            String raw = read.get(50, TimeUnit.SECONDS);
            if (!bridge.waitFor(2, TimeUnit.SECONDS)) throw new TimeoutException();
            if (raw.isEmpty()) {
                Log.w("LocalRuntime", "client exited " + bridge.exitValue());
                throw new IOException();
            }
            return new JSONObject(raw);
        } finally {
            if (bridge.isAlive()) bridge.destroyForcibly();
        }
    }
}
