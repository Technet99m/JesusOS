package org.jesusos.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.SystemClock;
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
import android.widget.Toast;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * The Agents app shows the phone's bundled T3 client with a native History action for tagged Quick
 * Chats on this phone. A cover takes its place while it starts, if it can't start, and while nobody
 * is signed in. Launch intents carry no authority: only the signed socket peer chooses the origin,
 * session and TLS certificate.
 */
public final class T3Activity extends Activity {
    /** What the cover says. OPEN means there is no cover. */
    private enum Cover {
        STARTING,
        FAILED,
        SIGNED_OUT,
        MISSED,
        OPEN
    }

    private static final String LATER = "sign_in_later";
    // The page's own background as "red,green,blue", in any CSS color format.
    private static final String BACKGROUND =
            "(()=>{const c=document.createElement('canvas').getContext('2d');"
                    + "c.fillStyle=getComputedStyle(document.documentElement).backgroundColor;"
                    + "c.fillRect(0,0,1,1);"
                    + "return [...c.getImageData(0,0,1,1).data].slice(0,3).join()})()";
    // The client applies its saved theme shortly after its first frame.
    private static final int[] PAINT_MS = {0, 600, 2_000, 5_000};

    // The screen whose page uses the session cookie and the accepted certificate, which all pages
    // share. Android can destroy an older screen after a newer one has opened its page, and the
    // older one must not end that session. Main thread only.
    private static T3Activity owner;

    // A restart can change the certificate. Only the signed socket peer can replace the pin.
    private static final long WATCH_MS = 30_000;
    private static final long RECOVER_MS = 3_000;
    private static final int MAX_RELOADS = 3;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable paint = this::paint;
    private final Runnable watch = this::watch;
    private FrameLayout root, content;
    private Dialog history;
    private boolean hasHistory, historyBusy;
    private Cover cover = Cover.STARTING;
    private int failure = R.string.t3_error_connect;
    private boolean pageShown;
    // The last known answer, or null if the phone's service never said.
    private Boolean signedIn;
    private int logins = ProviderLoginActivity.completed();
    private boolean resumed;
    private long recovered = -RECOVER_MS;
    private int reloads;
    private WebView browser;
    private String origin, certificate;
    private boolean connecting;
    private boolean refresh;
    private int generation;

    private static final String LAST_THREAD = "last_thread";
    private final ChatFiles files = new ChatFiles();

    // This activity is exported. Intents can only redeem one in-process handoff. Never
    // accept a host, code, quote, thread URL or script from an external caller.
    private static String ticket;
    private static SharedDraft offered;
    private static String offeredPath;
    private String requestedPath;
    private SharedDraft pending;
    private boolean openConnections, useWithoutAccount;
    private boolean inserting;
    // A named conversation was asked for, but its ticket is gone. Say so, not the last one.
    private boolean missed;

    static void connections(Activity source) {
        quote(source, null);
    }

    static void quote(Activity source, SharedDraft quote) {
        offer(source, quote, null);
    }

    static void openThread(Context source, String environmentId, String threadId) {
        if (environmentId == null
                || threadId == null
                || "local".equals(environmentId)
                || !ScreenCapture.unlocked(source)) return;
        String path = ChatRoute.thread("", environmentId + "/" + threadId);
        if (!path.isEmpty()) offer(source, null, path);
    }

    private static void offer(Context source, SharedDraft quote, String path) {
        String action = path == null ? UUID.randomUUID().toString() : ThreadHandoff.ticket();
        offeredPath = path;
        ticket = action;
        offered = quote;
        new android.os.Handler(source.getMainLooper())
                .postDelayed(
                        () -> {
                            if (action.equals(ticket)) {
                                ticket = null;
                                offered = null;
                                offeredPath = null;
                            }
                        },
                        SharedDraft.HANDOFF_MS);
        Intent intent = new Intent(source, T3Activity.class).setAction(action);
        if (!(source instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        source.startActivity(intent);
    }

    /** Covers the page without closing it, so a stale or foreign intent cannot lose a draft. */
    private void miss(boolean next) {
        if (missed == next) return;
        missed = next;
        if (missed) {
            requestedPath = null;
            openConnections = false;
        } else cover = Cover.STARTING;
        render();
    }

    /** Keeps Try again and restarts on the requested conversation, even if it never loaded. */
    private void remember(String thread) {
        preferences().edit().putString(LAST_THREAD, thread).apply();
    }

    private void handoff(Intent intent, boolean replayed) {
        if (ticket == null || !ticket.equals(intent.getAction())) {
            miss(ThreadHandoff.missed(intent.getAction(), replayed));
            return;
        }
        miss(false);
        ticket = null;
        pending = offered;
        offered = null;
        requestedPath = offeredPath;
        offeredPath = null;
        openConnections = pending == null && requestedPath == null;
        useWithoutAccount = true;
        // onResume refreshes the origin, certificate and cookie before following the route.
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handoff(intent, false);
    }

    /** A single user gesture inserts plain text into the visible composer. Never submits. */
    private void insert() {
        WebView page = browser;
        if (page == null
                || !resumed
                || !hasWindowFocus()
                || inserting
                || pending == null
                || cover != Cover.OPEN
                || !AssistActivity.unlocked(this)) return;
        String url = page.getUrl();
        if (ChatRoute.thread(origin, url).isEmpty()) {
            Toast.makeText(this, R.string.quote_retry, Toast.LENGTH_SHORT).show();
            return;
        }
        SharedDraft quote = pending;
        inserting = true;
        String script =
                "(()=>{if(location.href!=="
                        + JSONObject.quote(url)
                        + "||document.hidden)return false;"
                        + "const fields=[...document.querySelectorAll('[data-testid=composer-editor][contenteditable=true]')].filter(e=>e.getClientRects().length);"
                        + "const e=fields.find(el=>el.contains(document.activeElement))||(fields.length===1&&fields[0]);if(!e)return false;"
                        + "if([...document.querySelectorAll('[role=dialog]')].some(d=>d.getClientRects().length&&!d.contains(e)))return false;"
                        + "e.focus();if(!e.contains(document.activeElement))return false;"
                        + "const s=getSelection();s.selectAllChildren(e);s.collapseToEnd();"
                        + "return document.execCommand('insertText', false, (e.innerText.trim()?'\\n\\n':'')+"
                        + JSONObject.quote(quote.text + "\n\n")
                        + ")})()";
        page.evaluateJavascript(
                script,
                value -> {
                    inserting = false;
                    if (page != browser || pending != quote) return;
                    boolean added = "true".equals(value);
                    if (added) clearQuote();
                    Toast.makeText(
                                    this,
                                    added ? R.string.quote_added : R.string.quote_retry,
                                    Toast.LENGTH_SHORT)
                            .show();
                });
    }

    private void clearQuote() {
        pending = null;
        findViewById(R.id.quote_bar).setVisibility(View.GONE);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (requestedPath != null) state.putString("replyPath", requestedPath);
        state.putBoolean("threadMissed", missed);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setRecentsScreenshotEnabled(false);
        setContentView(R.layout.t3);
        root = findViewById(R.id.t3_root);
        content = findViewById(R.id.t3_content);
        bindCover();
        findViewById(R.id.quick_history).setOnClickListener(v -> loadHistory());
        findViewById(R.id.quote_insert).setOnClickListener(v -> insert());
        findViewById(R.id.quote_discard).setOnClickListener(v -> clearQuote());
        if (state != null) {
            String restore = ChatRoute.thread("", state.getString("replyPath"));
            if (!restore.isEmpty()) requestedPath = restore;
        }
        boolean history =
                (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        handoff(getIntent(), state != null || history);
        if (state != null && state.getBoolean("threadMissed")) miss(true);
        getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(
                        0,
                        () -> {
                            if (browser != null && browser.canGoBack()) browser.goBack();
                            // Keeps the conversation and any draft, like Android's own Back.
                            else if (!moveTaskToBack(true)) finish();
                        });
        fitSystemBars();
        systemBars(getColor(R.color.jos_surface));
    }

    private void loadHistory() {
        quickRequest(null);
    }

    private void promoteQuickChat(QuickChat chat) {
        quickRequest(chat);
    }

    private void quickRequest(QuickChat promote) {
        if (historyBusy || !resumed || cover != Cover.OPEN || !ScreenCapture.unlocked(this)) return;
        historyBusy = true;
        TextView button = findViewById(R.id.quick_history);
        button.setEnabled(false);
        button.setText(R.string.quick_loading);
        int current = generation;
        worker.execute(
                () -> {
                    List<QuickChat> chats = new java.util.ArrayList<>();
                    boolean success;
                    try {
                        if (promote == null) {
                            JSONObject response =
                                    T3Runtime.call(
                                            getApplicationContext(), "quickHistory", null, null);
                            String env = response.getString("environmentId"),
                                    project = response.getString("projectName");
                            org.json.JSONArray rows = response.getJSONArray("chats");
                            for (int i = 0; i < rows.length(); i++) {
                                JSONObject row = rows.getJSONObject(i);
                                String id = row.getString("threadId");
                                if (ChatRoute.thread("", env + "/" + id).isEmpty()) continue;
                                chats.add(
                                        new QuickChat(
                                                env,
                                                id,
                                                row.getString("title"),
                                                "",
                                                row.getLong("updatedAt"),
                                                project,
                                                row.getBoolean("finished")));
                            }
                            success = true;
                        } else {
                            success =
                                    T3Runtime.call(
                                                    getApplicationContext(),
                                                    "quickPromote",
                                                    promote.threadId,
                                                    null)
                                            .getBoolean("promoted");
                        }
                    } catch (Exception unavailable) {
                        success = false;
                    }
                    boolean ok = success;
                    runOnUiThread(
                            () -> {
                                historyBusy = false;
                                button.setEnabled(true);
                                button.setText(R.string.quick_history);
                                if (!resumed
                                        || current != generation
                                        || cover != Cover.OPEN
                                        || !ScreenCapture.unlocked(this)) return;
                                if (!ok)
                                    Toast.makeText(this, R.string.quick_failed, Toast.LENGTH_LONG)
                                            .show();
                                else if (promote == null) showHistory(chats);
                                else
                                    Toast.makeText(
                                                    this,
                                                    R.string.quick_promoted,
                                                    Toast.LENGTH_SHORT)
                                            .show();
                            });
                });
    }

    private void showHistory(List<QuickChat> chats) {
        if (!resumed || cover != Cover.OPEN || history != null || !ScreenCapture.unlocked(this))
            return;
        history =
                QuickHistory.show(
                        this,
                        chats,
                        chat -> openThread(this, chat.environmentId, chat.threadId),
                        this::promoteQuickChat);
        history.setOnDismissListener(
                dialog -> {
                    if (history == dialog) history = null;
                });
    }

    private void bindCover() {
        findViewById(R.id.t3_provider_sign_in)
                .setOnClickListener(
                        v ->
                                startActivityForResult(
                                        new Intent(this, ProviderLoginActivity.class), 1));
        findViewById(R.id.t3_reconnect)
                .setOnClickListener(
                        v -> {
                            boolean reload = !missed;
                            miss(false);
                            connect(reload);
                        });
        findViewById(R.id.t3_later)
                .setOnClickListener(
                        v -> {
                            preferences().edit().putBoolean(LATER, true).apply();
                            render();
                        });
        render();
    }

    private SharedPreferences preferences() {
        return getSharedPreferences("agents", MODE_PRIVATE);
    }

    /** Shows the page, or the one thing that is in its way. */
    private void render() {
        if (missed) cover = Cover.MISSED;
        else if (pageShown)
            cover =
                    Boolean.FALSE.equals(signedIn)
                                    && !useWithoutAccount
                                    && !preferences().getBoolean(LATER, false)
                            ? Cover.SIGNED_OUT
                            : Cover.OPEN;
        boolean open = cover == Cover.OPEN, signedOut = cover == Cover.SIGNED_OUT;
        boolean failed = cover == Cover.FAILED;
        findViewById(R.id.quick_bar).setVisibility(open && hasHistory ? View.VISIBLE : View.GONE);
        if (!open && history != null) history.dismiss();
        findViewById(R.id.quote_bar)
                .setVisibility(open && pending != null ? View.VISIBLE : View.GONE);
        View view = findViewById(R.id.t3_cover);
        view.setVisibility(open ? View.GONE : View.VISIBLE);
        content.setImportantForAccessibility(
                open
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        text(
                R.id.t3_cover_title,
                signedOut
                        ? R.string.t3_sign_in_title
                        : missed
                                ? R.string.thread_missed_title
                                : failed ? R.string.t3_error_title : R.string.t3_title);
        text(
                R.id.t3_status,
                signedOut
                        ? R.string.t3_sign_in_body
                        : missed
                                ? R.string.thread_missed_body
                                : failed ? failure : R.string.t3_loading);
        text(R.id.t3_reconnect, missed ? R.string.thread_missed_continue : R.string.t3_reconnect);
        findViewById(R.id.t3_provider_sign_in).setVisibility(signedOut ? View.VISIBLE : View.GONE);
        findViewById(R.id.t3_later).setVisibility(signedOut ? View.VISIBLE : View.GONE);
        findViewById(R.id.t3_reconnect).setVisibility(failed || missed ? View.VISIBLE : View.GONE);
        paint();
    }

    /** Skips unchanged text, which a screen reader would announce again. */
    private void text(int id, int value) {
        TextView view = findViewById(id);
        String next = getString(value);
        if (!next.contentEquals(view.getText())) view.setText(next);
    }

    /** Extends the page's background behind the system bars, so it reads as one app. */
    private void paint() {
        WebView page = browser;
        if (cover != Cover.OPEN || page == null) {
            systemBars(getColor(R.color.jos_surface));
            return;
        }
        page.evaluateJavascript(
                BACKGROUND,
                value -> {
                    if (page != browser || cover != Cover.OPEN) return;
                    Matcher rgb =
                            Pattern.compile("\"(\\d{1,3}),(\\d{1,3}),(\\d{1,3})\"")
                                    .matcher(value == null ? "" : value);
                    if (rgb.matches())
                        systemBars(
                                Color.rgb(
                                        Integer.parseInt(rgb.group(1)),
                                        Integer.parseInt(rgb.group(2)),
                                        Integer.parseInt(rgb.group(3))));
                });
    }

    private void paintSoon() {
        root.removeCallbacks(paint);
        for (int delay : PAINT_MS) root.postDelayed(paint, delay);
    }

    private void systemBars(int background) {
        root.setBackgroundColor(background);
        int light =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow()
                .getInsetsController()
                .setSystemBarsAppearance(Color.luminance(background) > 0.4 ? light : 0, light);
    }

    /** The page follows the new theme itself. Reloading it would drop a half-written message. */
    @Override
    public void onConfigurationChanged(Configuration next) {
        super.onConfigurationChanged(next);
        root.removeView(findViewById(R.id.t3_cover));
        getLayoutInflater().inflate(R.layout.t3_cover, root);
        bindCover();
        paintSoon();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (files.result(request, result, data)) return;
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
        resumed = true;
        reloads = 0;
        // A sign-in can also finish in a screen that this one didn't open.
        int completed = ProviderLoginActivity.completed();
        boolean reload = refresh || completed != logins;
        logins = completed;
        refresh = false;
        // Avoid starting a new connection just to show the notice.
        if (!missed || browser != null) connect(reload);
        paint();
        root.removeCallbacks(watch);
        root.postDelayed(watch, WATCH_MS);
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (history != null) history.dismiss();
        clearQuote();
        root.removeCallbacks(watch);
        super.onPause();
    }

    /** Notices a restarted service even if the page's own requests don't fail visibly. */
    private void watch() {
        if (!resumed) return;
        // A routine reconnect would invalidate the pending History result.
        if (browser != null && !historyBusy) connect(false);
        root.postDelayed(watch, WATCH_MS);
    }

    /** The page could not reach the service. Asks for its current address, pin and cookie. */
    private void recover(boolean reload) {
        long now = SystemClock.elapsedRealtime();
        if (!resumed || browser == null || now - recovered < RECOVER_MS) return;
        if (reload && ++reloads > MAX_RELOADS) return;
        recovered = now;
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
            cover = Cover.STARTING;
            render();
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
                        Boolean account = AgentsStatus.signedIn();
                        boolean supportsHistory = AgentsStatus.quickChats();
                        runOnUiThread(
                                () -> {
                                    if (attempt != generation) return;
                                    connecting = false;
                                    hasHistory = supportsHistory;
                                    if (account != null) signedIn = account;
                                    if (Boolean.TRUE.equals(account)) {
                                        useWithoutAccount = false;
                                        preferences().edit().remove(LATER).apply();
                                    }
                                    boolean requested = reload || refresh;
                                    refresh = false;
                                    if (browser != null
                                            && address.equals(origin)
                                            && pin.equals(certificate)) {
                                        // A pooled HTTPS connection may not prompt again. Keep the
                                        // verified decision for the next WebSocket handshake.
                                        if (requestedPath != null) {
                                            remember(requestedPath);
                                            String target = address + requestedPath;
                                            requestedPath = null;
                                            load(browser, address, target, cookie, false);
                                        } else if (openConnections) {
                                            openConnections = false;
                                            load(
                                                    browser,
                                                    address,
                                                    address + ChatRoute.CONNECTIONS,
                                                    cookie,
                                                    false);
                                        } else if (requested)
                                            load(browser, address, address, cookie, true);
                                        else
                                            CookieManager.getInstance()
                                                    .setCookie(address, cookie, null);
                                        render();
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
                                    if (requested || browser == null || requestedPath != null)
                                        fail(message);
                                });
                    }
                });
    }

    private void open(String address, String pin, String cookie) {
        // After a restart of the service, return to the same conversation.
        String current = browser == null ? null : browser.getUrl();
        String path = ChatRoute.thread(address, current);
        if (current == null)
            path = ChatRoute.thread(address, address + preferences().getString(LAST_THREAD, ""));
        boolean connections = openConnections || (address + ChatRoute.CONNECTIONS).equals(current);
        String start =
                address
                        + (requestedPath != null
                                ? requestedPath
                                : connections ? ChatRoute.CONNECTIONS : path);
        if (requestedPath != null) remember(requestedPath);
        requestedPath = null;
        openConnections = false;
        closePage();
        WebView page = new WebView(this);
        browser = page;
        owner = this;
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
                    public boolean onShowFileChooser(
                            WebView view,
                            android.webkit.ValueCallback<Uri[]> callback,
                            FileChooserParams params) {
                        if (view != browser
                                || cover != Cover.OPEN
                                || !resumed
                                || !hasWindowFocus()
                                || view.getUrl() == null
                                || !view.getUrl().startsWith(origin)) return false;
                        return files.open(T3Activity.this, callback, params);
                    }

                    @Override
                    public boolean onConsoleMessage(ConsoleMessage line) {
                        return true;
                    }
                });
        page.setWebViewClient(new Client(address, pin));
        content.addView(page, new FrameLayout.LayoutParams(-1, -1));
        load(page, address, start, cookie, false);
    }

    private void load(WebView page, String address, String start, String cookie, boolean reload) {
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
                            files.cancel();
                            String current = page.getUrl();
                            if (reload && current != null && current.startsWith(address))
                                page.reload();
                            else page.loadUrl(start);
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
            if (page == browser) recover(false);
        }

        @Override
        public void onReceivedError(
                WebView page, WebResourceRequest request, WebResourceError error) {
            if (page != browser) return;
            if (request.isForMainFrame()) fail(R.string.t3_error_connect);
            else if (local(request.getUrl())) recover(false);
        }

        @Override
        public void onReceivedHttpError(
                WebView page, WebResourceRequest request, WebResourceResponse response) {
            if (page != browser) return;
            if (request.isForMainFrame()) fail(R.string.t3_error_connect);
            else if (!local(request.getUrl())) return;
            // The gateway marks every answer it passes on. An unmarked 403 means that it refused
            // this page's cookie.
            else if (response.getStatusCode() == 403
                    && !response.getResponseHeaders().containsKey("Referrer-Policy")) recover(true);
            else if (response.getStatusCode() == 502) recover(false);
        }

        @Override
        public void doUpdateVisitedHistory(WebView page, String url, boolean reload) {
            if (page != browser) return;
            files.cancel();
            String thread = ChatRoute.thread(address, url);
            if (!thread.isEmpty()) remember(thread);
            else if (address.equals(url)) preferences().edit().remove(LAST_THREAD).apply();
        }

        @Override
        public void onPageCommitVisible(WebView page, String url) {
            if (page != browser) return;
            pageShown = true;
            render();
            paintSoon();
        }

        @Override
        public boolean onRenderProcessGone(WebView page, RenderProcessGoneDetail detail) {
            if (page == browser) {
                if (detail.didCrash()) preferences().edit().remove(LAST_THREAD).apply();
                fail(R.string.t3_error_connect);
            }
            return true;
        }
    }

    private void fail(int message) {
        connecting = false;
        closePage();
        failure = message;
        cover = Cover.FAILED;
        render();
    }

    private void closePage() {
        pageShown = false;
        if (browser == null) return;
        files.cancel();
        inserting = false;
        WebView old = browser;
        browser = null;
        if (owner == this) {
            owner = null;
            CookieManager.getInstance()
                    .setCookie(
                            origin,
                            "__Host-jesusd=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0",
                            null);
            old.clearSslPreferences();
        }
        origin = null;
        content.removeView(old);
        old.destroy();
    }

    private PeerRelay.Lease relay;

    @Override
    protected void onStart() {
        super.onStart();
        relay = PeerSettings.lease(this);
    }

    @Override
    protected void onStop() {
        if (relay != null) relay.close();
        relay = null;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        generation++;
        root.removeCallbacks(paint);
        root.removeCallbacks(watch);
        worker.shutdownNow();
        closePage();
        super.onDestroy();
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    Insets bars =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout()
                                            | WindowInsets.Type.ime());
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return WindowInsets.CONSUMED;
                });
    }
}
