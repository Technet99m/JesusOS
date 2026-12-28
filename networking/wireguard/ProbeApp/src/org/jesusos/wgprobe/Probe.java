package org.jesusos.wgprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.InetAddresses;
import android.os.Bundle;
import android.os.Process;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.Locale;

/** Concurrent, fixed-destination health checks from the test APK's own UID. */
public final class Probe extends Instrumentation {
    /** Null if the scenario argument is unknown. */
    private Check.Scenario scenario;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        scenario =
                arguments == null || !arguments.containsKey("scenario")
                        ? Check.Scenario.NORMAL
                        : Check.Scenario.parse(arguments.getString("scenario"));
        start();
    }

    @Override
    public void onStart() {
        int uid = Process.myUid();
        Bundle result = new Bundle();
        result.putInt("uid", uid);
        Check check = new Check();
        boolean passed = false;
        if (Process.isApplicationUid(uid) && scenario != null) {
            try {
                passed = check.run(Probe::get, scenario);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (Check.Target target : Check.Target.values()) {
            result.putString(
                    target.name().toLowerCase(Locale.ROOT),
                    check.replies.getOrDefault(target, Check.Reply.ERROR).status);
        }
        Dns dns = new Dns();
        if (passed) {
            passed =
                    dns.run(
                            scenario,
                            target ->
                                    Dns.check(
                                            InetAddresses.parseNumericAddress(target.address),
                                            Probe::unreachable));
            for (Check.Target target : Check.Target.values()) {
                result.putString(
                        "dns_" + target.name().toLowerCase(Locale.ROOT),
                        dns.replies.get(target).status);
            }
        }
        result.putInt("dns_a_timeout", dns.timeoutsA);
        result.putInt("dns_a_no_route", dns.noRoutesA);
        result.putInt("dns_b_timeout", dns.timeoutsB);
        result.putInt("dns_b_no_route", dns.noRoutesB);
        result.putInt("rounds", check.rounds);
        result.putInt("a_timeout", check.timeoutsA);
        result.putInt("a_no_route", check.noRoutesA);
        result.putInt("b_timeout", check.timeoutsB);
        result.putInt("b_no_route", check.noRoutesB);
        result.putInt("a_other_down", check.otherDownA);
        result.putInt("b_other_down", check.otherDownB);
        result.putString("result", passed ? "PASS" : "FAIL");
        finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private static boolean unreachable(Throwable error) {
        if (!(error instanceof ErrnoException)) return false;
        int errno = ((ErrnoException) error).errno;
        return errno == OsConstants.EHOSTUNREACH || errno == OsConstants.ENETUNREACH;
    }

    private static Check.Reply get(Check.Target target) throws IOException {
        return get(target.url, target.expected);
    }

    static Check.Reply get(String url, String expected) throws IOException {
        HttpURLConnection request = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
        try {
            request.setInstanceFollowRedirects(false);
            request.setUseCaches(false);
            request.setRequestProperty("User-Agent", "wgprobe");
            request.setRequestProperty("Connection", "close");
            request.setRequestProperty("Accept-Encoding", "identity");
            request.setConnectTimeout(4500);
            request.setReadTimeout(2000);
            try {
                request.connect();
            } catch (ConnectException | NoRouteToHostException | SocketTimeoutException e) {
                return Check.Reply.down(e);
            }
            // Once connected, even a timeout or a truncated reply disproves a clean outage.
            if (request.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return Check.Reply.ERROR;
            }
            try (InputStream body = request.getInputStream()) {
                for (int i = 0; i < expected.length(); i++) {
                    if (body.read() != expected.charAt(i)) {
                        return Check.Reply.ERROR;
                    }
                }
                return body.read() == -1 ? Check.Reply.OK : Check.Reply.ERROR;
            }
        } finally {
            request.disconnect();
        }
    }
}
