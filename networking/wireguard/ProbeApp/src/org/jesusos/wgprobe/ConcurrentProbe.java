package org.jesusos.wgprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.DnsResolver;
import android.net.InetAddresses;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Eight concurrent streams from an app UID. Only the selected outage may time out. */
public final class ConcurrentProbe extends Instrumentation {
    private final CompletableFuture<Boolean> firstDnsRound = new CompletableFuture<>();
    private String outage;
    private boolean coldDns;
    private int seconds;

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        outage = args.getString("outage", "");
        coldDns = "true".equals(args.getString("cold_dns"));
        seconds = Integer.parseInt(args.getString("seconds", "3"));
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        result.putInt("uid", Process.myUid());
        boolean ok =
                Process.isApplicationUid(Process.myUid())
                        && seconds >= 1
                        && seconds <= 180
                        && outage.matches("[abcd]?")
                        && (!coldDns || outage.isEmpty());
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            if (ok) {
                long until = SystemClock.elapsedRealtime() + seconds * 1000L;

                java.util.Map<String, Future<Stream>> streams = new java.util.TreeMap<>();
                for (int i = 1; i <= 4; i++) {
                    for (int family : new int[] {4, 6}) {
                        Stream stream = new Stream(i, family);
                        streams.put(stream.id + family, workers.submit(() -> stream.run(until)));
                    }
                }
                if (coldDns) {
                    boolean cold = resolve();
                    result.putBoolean("cold_android_dns", cold);
                    ok &= cold;
                }
                if (outage.isEmpty()) {
                    // The first B/IPv4 round proves this UID can reach the VPN DNS server.
                    // Never retry a failed first round or an earlier cold resolver query.
                    boolean early = firstDnsRound.get(10, TimeUnit.SECONDS) && resolve();
                    result.putBoolean("early_android_dns", early);
                    ok &= early;
                }
                for (String key : streams.keySet()) {
                    Stream stream = streams.get(key).get(seconds + 12, TimeUnit.SECONDS);
                    result.putString(
                            key,
                            stream.ok
                                    + " replies, "
                                    + stream.timeouts
                                    + " paired timeouts, "
                                    + stream.errors
                                    + " errors, "
                                    + stream.partial
                                    + " mixed timeout rounds");
                    ok &=
                            stream.errors == 0
                                    && stream.ok > 0
                                    && (stream.id.equals(outage)
                                            ? stream.timeouts > 0 && stream.lastOK
                                            : stream.timeouts == 0);
                }
                boolean resolved = resolve();
                result.putBoolean("android_dns", resolved);
                ok &= resolved;
            }
        } catch (Exception failure) {
            ok = false;
        } finally {
            workers.shutdownNow();
        }
        result.putString("result", ok ? "PASS" : "FAIL");
        finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private static boolean resolve() {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        DnsResolver.getInstance()
                .query(
                        null,
                        "probe.invalid",
                        DnsResolver.TYPE_A,
                        DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE,
                        Runnable::run,
                        null,
                        new DnsResolver.Callback<List<InetAddress>>() {
                            @Override
                            public void onAnswer(List<InetAddress> answers, int code) {
                                result.complete(
                                        code == 0
                                                && answers.size() == 1
                                                && answers.get(0)
                                                        .getHostAddress()
                                                        .equals("10.73.2.1"));
                            }

                            @Override
                            public void onError(DnsResolver.DnsException failure) {
                                result.complete(false);
                            }
                        });
        try {
            return result.get(8, TimeUnit.SECONDS);
        } catch (Exception failure) {
            return false;
        }
    }

    private final class Stream {
        final String id, url;
        final boolean dnsOwner;
        final InetAddress address;
        int ok, timeouts, errors, partial;
        boolean lastOK;

        Stream(int n, int family) {
            dnsOwner = n == 2 && family == 4;
            id = String.valueOf((char) ('a' + n - 1));
            String host = family == 4 ? "10.73." + n + ".1" : "fd73:" + n + "::1";
            address = InetAddresses.parseNumericAddress(host);
            url = "http://" + (family == 4 ? host : "[" + host + "]") + ":8080/health";
        }

        Stream run(long until) {
            do {
                try {
                    Check.Reply http = Probe.get(url, "peer-" + id + "\n");
                    Check.Reply dns = Dns.check(address, e -> false);
                    lastOK = http == Check.Reply.OK && dns == Check.Reply.OK;
                    if (lastOK) ok++;
                    else if (http == Check.Reply.TIMEOUT && dns == Check.Reply.TIMEOUT) timeouts++;
                    else if (!id.equals(outage)
                            || (http != Check.Reply.OK && http != Check.Reply.TIMEOUT)
                            || (dns != Check.Reply.OK && dns != Check.Reply.TIMEOUT)) errors++;
                    else partial++;
                } catch (Exception failure) {
                    errors++;
                    lastOK = false;
                }
                if (dnsOwner) firstDnsRound.complete(lastOK);
                SystemClock.sleep(200);
            } while (SystemClock.elapsedRealtime() < until);
            return this;
        }
    }
}
