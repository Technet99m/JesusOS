package org.jesusos.assistant;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Opens the unmodified web client shipped with the phone's T3 server. Launch intents carry no
 * authority: only the signed socket peer chooses the origin, session and TLS certificate.
 */
public final class T3Activity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private FrameLayout content;
    private TextView status;
    private WebView browser;
    private String origin, certificate;
    private boolean connecting;
    private boolean refresh;
    private int generation;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setRecentsScreenshotEnabled(false);
        setContentView(R.layout.t3);
        content = findViewById(R.id.t3_content);
        status = findViewById(R.id.t3_status);
        findViewById(R.id.t3_provider_sign_in)
                .setOnClickListener(
                        v ->
                                startActivityForResult(
                                        new Intent(this, ProviderLoginActivity.class), 1));
        findViewById(R.id.t3_reconnect).setOnClickListener(v -> connect(true));
        getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(
                        0,
                        () -> {
                            if (browser != null && browser.canGoBack()) browser.goBack();
                            else finish();
                        });
        fitSystemBars();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 1 && result == RESULT_OK) refresh = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // singleTask clears the sign-in screen on launcher re-entry. onResume follows both
        // onCreate and onNewIntent, so only one replacement is needed.
        if (ProviderLoginActivity.pending()) {
            startActivity(
                    new Intent(this, ProviderLoginActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return;
        }
        boolean reload = refresh;
        refresh = false;
        connect(reload);
    }

    private void connect(boolean reload) {
        if (connecting) {
            refresh |= reload;
            return;
        }
        connecting = true;
        int attempt = ++generation;
        if (browser == null) {
            status.setText(R.string.t3_loading);
            status.setVisibility(View.VISIBLE);
        }
        worker.execute(
                () -> {
                    try {
                        JSONObject reply =
                                T3Runtime.call(getApplicationContext(), "web", null, null);
                        String address = reply.getString("url");
                        String pin = reply.getString("certificateSha256");
                        String cookie = reply.getString("cookie");
                        if (reply.length() != 3
                                || !address.matches(
                                        "https://127([.][0-9]{1,3}){3}:[1-9][0-9]{0,4}/")
                                || !pin.matches("[a-f0-9]{64}")
                                || !cookie.matches(
                                        "__Host-jesusd=[a-f0-9]{64}; Path=/; Secure; HttpOnly; SameSite=Strict"))
                            throw new SecurityException();
                        runOnUiThread(
                                () -> {
                                    if (attempt != generation) return;
                                    connecting = false;
                                    boolean requested = reload || refresh;
                                    refresh = false;
                                    if (browser != null
                                            && address.equals(origin)
                                            && pin.equals(certificate)) {
                                        // A pooled HTTPS connection may not prompt again. Keep the
                                        // verified decision for the next WebSocket handshake.
                                        if (requested) load(browser, address, cookie, true);
                                        return;
                                    }
                                    open(address, pin, cookie);
                                });
                    } catch (Exception ex) {
                        int message =
                                ex instanceof SecurityException
                                        ? R.string.t3_error_blocked
                                        : R.string.t3_error_connect;
                        runOnUiThread(
                                () -> {
                                    if (attempt != generation) return;
                                    // A busy service can miss a background health check while
                                    // the current page is still streaming a reply.
                                    connecting = false;
                                    boolean requested = reload || refresh;
                                    refresh = false;
                                    if (requested || browser == null) fail(message);
                                });
                    }
                });
    }

    private void open(String address, String pin, String cookie) {
        closePage();
        WebView page = new WebView(this);
        browser = page;
        origin = address;
        certificate = pin;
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
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptThirdPartyCookies(page, false);
        page.setWebChromeClient(
                new WebChromeClient() {
                    @Override
                    public boolean onConsoleMessage(ConsoleMessage line) {
                        return true;
                    }
                });
        page.setWebViewClient(new Client(address, pin));
        content.addView(page, new FrameLayout.LayoutParams(-1, -1));
        load(page, address, cookie, false);
    }

    private void load(WebView page, String address, String cookie, boolean reload) {
        CookieManager.getInstance()
                .setCookie(
                        address,
                        cookie,
                        accepted -> {
                            if (page != browser) return;
                            if (!accepted) {
                                fail(R.string.t3_error_blocked);
                                return;
                            }
                            String current = page.getUrl();
                            if (reload && current != null && current.startsWith(address))
                                page.reload();
                            else page.loadUrl(address);
                        });
    }

    private final class Client extends WebViewClient {
        final String address, pin;

        Client(String address, String pin) {
            this.address = address;
            this.pin = pin;
        }

        private boolean local(Uri url) {
            return "https".equals(url.getScheme())
                    && Uri.parse(address).getEncodedAuthority().equals(url.getEncodedAuthority());
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView page, WebResourceRequest request) {
            return !local(request.getUrl());
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(
                WebView page, WebResourceRequest request) {
            Uri url = request.getUrl();
            if (local(url)) return null;
            // Linked servers may use HTTPS. Never send the gateway cookie to another port.
            if (!request.isForMainFrame()
                    && "https".equals(url.getScheme())
                    && !Uri.parse(address).getHost().equals(url.getHost())) return null;
            return new WebResourceResponse(
                    "text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public void onReceivedSslError(WebView page, SslErrorHandler handler, SslError error) {
            try {
                if (page == browser
                        && GatewayPin.matches(
                                address,
                                pin,
                                error.getUrl(),
                                error.getCertificate().getX509Certificate().getEncoded())) {
                    handler.proceed();
                    return;
                }
            } catch (Exception invalid) {
                // A missing or malformed certificate is never trusted.
            }
            handler.cancel();
        }

        @Override
        public void onReceivedError(
                WebView page, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame() && page == browser) fail(R.string.t3_error_connect);
        }

        @Override
        public void onReceivedHttpError(
                WebView page, WebResourceRequest request, WebResourceResponse response) {
            if (request.isForMainFrame() && page == browser) fail(R.string.t3_error_connect);
        }

        @Override
        public void onPageCommitVisible(WebView page, String url) {
            if (page == browser) status.setVisibility(View.GONE);
        }

        @Override
        public boolean onRenderProcessGone(WebView page, RenderProcessGoneDetail detail) {
            if (page == browser) fail(R.string.t3_error_connect);
            return true;
        }
    }

    private void fail(int message) {
        connecting = false;
        closePage();
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private void closePage() {
        if (browser == null) return;
        WebView old = browser;
        browser = null;
        CookieManager.getInstance()
                .setCookie(
                        origin,
                        "__Host-jesusd=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0",
                        null);
        origin = null;
        content.removeView(old);
        old.clearSslPreferences();
        old.destroy();
    }

    @Override
    protected void onDestroy() {
        generation++;
        worker.shutdownNow();
        closePage();
        super.onDestroy();
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.t3_root)
                .setOnApplyWindowInsetsListener(
                        (view, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.displayCutout()
                                                    | WindowInsets.Type.ime());
                            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                            return WindowInsets.CONSUMED;
                        });
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        int light =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow()
                .getInsetsController()
                .setSystemBarsAppearance(
                        night == Configuration.UI_MODE_NIGHT_YES ? 0 : light, light);
    }
}
