package org.jesusos.assistant;

import android.content.Context;
import android.net.Uri;
import android.net.http.SslError;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/**
 * Where the phone's own T3 client is, and the only certificate and cookie that open it. They come
 * from the signed socket peer alone. All pages of this app share the cookie and the accepted
 * certificate, so the last page to close ends them.
 */
final class T3Session {
    final String address, pin, cookie;

    // Main thread only.
    private static final Map<Object, String> pages = new HashMap<>();

    private T3Session(String address, String pin, String cookie) {
        this.address = address;
        this.pin = pin;
        this.cookie = cookie;
    }

    /** Can take a minute while the service starts. Never on the main thread. */
    static T3Session ask(Context app) throws Exception {
        JSONObject reply = T3Runtime.call(app.getApplicationContext(), "web", null, null);
        String address = reply.getString("url");
        String pin = reply.getString("certificateSha256");
        String cookie = reply.getString("cookie");
        if (reply.length() != 3
                || !address.matches("https://127([.][0-9]{1,3}){3}:[1-9][0-9]{0,4}/")
                || !pin.matches("[a-f0-9]{64}")
                || !cookie.matches(
                        "__Host-jesusd=[a-f0-9]{64}; Path=/; Secure; HttpOnly; SameSite=Strict"))
            throw new SecurityException();
        return new T3Session(address, pin, cookie);
    }

    static void open(Object page, String address) {
        pages.put(page, address);
    }

    static void close(Object page, WebView view) {
        String address = pages.remove(page);
        if (address != null && !pages.containsValue(address))
            CookieManager.getInstance()
                    .setCookie(
                            address,
                            "__Host-jesusd=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0",
                            null);
        if (address != null && pages.isEmpty()) view.clearSslPreferences();
    }

    static void restrict(WebView page) {
        page.setSaveEnabled(false);
        page.setSaveFromParentEnabled(false);
        WebSettings settings = page.getSettings();
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        // Establish trust over HTTPS even on a cold start with a cached document.
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, false);
    }

    static boolean local(String address, Uri url) {
        return "https".equals(url.getScheme())
                && Uri.parse(address).getEncodedAuthority().equals(url.getEncodedAuthority());
    }

    /** Linked servers may use HTTPS. Never send the gateway cookie to another port. */
    static boolean allows(String address, WebResourceRequest request) {
        Uri url = request.getUrl();
        return local(address, url)
                || !request.isForMainFrame()
                        && "https".equals(url.getScheme())
                        && !Uri.parse(address).getHost().equals(url.getHost());
    }

    static boolean trusts(String address, String pin, SslError error) {
        try {
            return GatewayPin.matches(
                    address,
                    pin,
                    error.getUrl(),
                    error.getCertificate().getX509Certificate().getEncoded());
        } catch (Exception invalid) {
            // A missing or malformed certificate is never trusted.
            return false;
        }
    }
}
