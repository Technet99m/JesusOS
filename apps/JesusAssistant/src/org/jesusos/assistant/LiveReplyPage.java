package org.jesusos.assistant;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * One conversation as the phone's own T3 client draws it: tables, code, diagrams, pictures and
 * files, also while an answer is still arriving. It is the unmodified client at the address of that
 * thread. {@code res/raw/live_page.js} hides what the card already has and lets the page only read.
 * Until the page is ready, and if it never is, the card shows its own plain text.
 */
final class LiveReplyPage extends FrameLayout {
    interface Listener {
        /** The page can be shown now, or has been lost. */
        void onPage();

        /** The user tapped a link that leads out of T3. */
        void onLink(Uri link);
    }

    private static final String ENVIRONMENT = ".well-known/t3/environment";
    private static final long READY_MS = 30_000;
    private static final long POLL_MS = 120;
    // A page that was fine may fall behind for this long before the card's text takes over, and
    // for the second time before it is given up.
    private static final long BEHIND_MS = 1500;
    private static final long LOST_MS = 6000;
    private static final long WORKED_MS = 10_000;
    // The page answers Back itself. If it hangs, Back must still work.
    private static final long BACK_MS = 400;

    private static String script;

    final String environmentId, threadId;
    private final boolean linked;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable check = this::check;
    // The page blends into a dark card. In a light one it keeps its own background.
    private final String color;
    private volatile String code;
    private final JSONArray paths = new JSONArray();
    private PeerRelay.Lease relay;
    private WebView browser;
    private T3Session session;
    private long began;
    private int turns, generation;
    private String question = "";
    private boolean finished, ready, worked, closed;
    // When the page was first and last known to be good.
    private long since, good;
    // Whether the current touch began at the very top of the text.
    private boolean top;

    LiveReplyPage(
            Context window,
            String environmentId,
            String threadId,
            boolean linked,
            Listener listener) {
        super(window);
        this.environmentId = environmentId;
        this.threadId = threadId;
        this.linked = linked;
        this.listener = listener;
        began = SystemClock.uptimeMillis();
        setAlpha(0);
        int card = window.getColor(R.color.jos_card);
        color =
                Color.luminance(card) < .2f
                        ? String.format("#%06x", card & 0xffffff)
                        : "var(--card)";
        Context app = window.getApplicationContext();
        // The phone's server reaches the linked machine through this app.
        if (linked) relay = PeerSettings.lease(app);
        new Thread(
                        () -> {
                            T3Session found = null;
                            try {
                                if (script == null) script = read(app);
                                code = script.replace("CARD_COLOR", color);
                                found = T3Session.ask(app);
                            } catch (Exception unavailable) {
                                // The card's own text stays.
                            }
                            T3Session session = found;
                            main.post(() -> open(session));
                        },
                        "reply-page")
                .start();
    }

    private static String read(Context app) throws Exception {
        try (InputStream in = app.getResources().openRawResource(R.raw.live_page)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    boolean ready() {
        return ready;
    }

    boolean closed() {
        return closed;
    }

    boolean shows(String environment, String thread) {
        return environmentId.equals(environment) && threadId.equals(thread);
    }

    /** What the card knows about the conversation. A new answer is again read from its start. */
    void follow(int turns, boolean finished, String question) {
        boolean next = turns != this.turns || !question.equals(this.question);
        this.turns = turns;
        this.finished = finished;
        this.question = question;
        if (!next) return;
        // The previous question must never cover a new plain-text answer.
        hidePage();
        if (browser != null && isShown()) {
            main.removeCallbacks(check);
            main.post(check);
        }
    }

    private void hidePage() {
        generation++;
        ready = false;
        setAlpha(0);
    }

    /** Whether it worked for a while, so that a new page is worth a try. */
    boolean worked() {
        return worked && good - since > WORKED_MS;
    }

    private void open(T3Session found) {
        if (closed) return;
        String path = ChatRoute.thread("", environmentId + "/" + threadId);
        if (found == null || path.isEmpty()) {
            close();
            return;
        }
        session = found;
        try {
            browser = new WebView(getContext());
        } catch (RuntimeException noWebView) {
            close();
            return;
        }
        T3Session.open(this, session.address);
        T3Session.restrict(browser);
        browser.setBackgroundColor(0);
        browser.setWebChromeClient(
                new WebChromeClient() {
                    @Override
                    public boolean onConsoleMessage(ConsoleMessage line) {
                        if ("josReply:top".equals(line.message())) top = true;
                        return true;
                    }
                });
        browser.setWebViewClient(new Client());
        addView(browser, new LayoutParams(-1, -1));
        // Agents may be paired with that machine itself. Then the client goes on to its thread.
        paths.put("/" + path);
        if (!isShown()) browser.onPause();
        load(linked ? ENVIRONMENT : path);
    }

    private void load(String path) {
        WebView page = browser;
        CookieManager.getInstance()
                .setCookie(
                        session.address,
                        session.cookie,
                        accepted -> {
                            if (page != browser) return;
                            if (accepted) page.loadUrl(session.address + path);
                            else close();
                        });
        main.removeCallbacks(check);
        if (isShown()) main.postDelayed(check, POLL_MS);
    }

    /** The phone's own ID leads to the linked machine's thread. */
    private void linkedFrom(String document) {
        try {
            String text = new JSONTokener(document).nextValue().toString();
            String phone = new JSONObject(text).getString("environmentId");
            String path = ChatRoute.linked(phone, environmentId, threadId);
            if (path.isEmpty()) throw new IllegalArgumentException();
            if (paths.length() > 1) return;
            paths.put("/" + path);
            load(path);
        } catch (Exception invalid) {
            close();
        }
    }

    private void check() {
        if (closed || browser == null || !isShown()) return;
        int expected = generation;
        long now = SystemClock.uptimeMillis();
        if (worked ? now - good > LOST_MS : now - began > READY_MS) {
            close();
            return;
        }
        main.removeCallbacks(check);
        // Also if the page never answers.
        main.postDelayed(check, ready ? 1000 : 500);
        // The script does nothing the second time. This way no page is ever shown without it.
        run(
                code
                        + "josReply.ready("
                        + paths
                        + ","
                        + turns
                        + ","
                        + finished
                        + ","
                        + JSONObject.quote(question)
                        + ")",
                value -> {
                    if (expected != generation || !isShown()) return;
                    boolean fine = "true".equals(value);
                    if (fine) {
                        good = SystemClock.uptimeMillis();
                        if (!worked) since = good;
                        worked = true;
                    }
                    boolean show = fine || ready && SystemClock.uptimeMillis() - good < BEHIND_MS;
                    if (show != ready) {
                        ready = show;
                        setAlpha(ready ? 1 : 0);
                        listener.onPage();
                    }
                    main.removeCallbacks(check);
                    // It can still reload itself or go elsewhere.
                    if (!closed) main.postDelayed(check, fine ? 1000 : POLL_MS);
                });
    }

    private void run(String code, Consumer<String> result) {
        WebView page = browser;
        if (page == null) return;
        page.evaluateJavascript(
                code,
                value -> {
                    if (page == browser && result != null) result.accept(value);
                });
    }

    /** Closes an open picture, file or menu in the page. Otherwise runs {@code other}. */
    void back(Runnable other) {
        boolean[] answered = {false};
        Consumer<Boolean> done =
                handled -> {
                    if (answered[0]) return;
                    answered[0] = true;
                    if (!handled) other.run();
                };
        main.postDelayed(() -> done.accept(false), BACK_MS);
        run("josReply.back()", value -> done.accept("true".equals(value)));
    }

    /** Ends the page. The card goes on with its own text. */
    void close() {
        if (closed) return;
        closed = true;
        boolean attached = getParent() != null;
        ready = false;
        main.removeCallbacksAndMessages(null);
        if (relay != null) relay.close();
        relay = null;
        WebView old = browser;
        browser = null;
        if (old != null) {
            T3Session.close(this, old);
            removeView(old);
            old.destroy();
        }
        if (attached) listener.onPage();
    }

    @Override
    protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (browser == null) return;
        if (isShown()) {
            browser.onResume();
            began = good = SystemClock.uptimeMillis();
            main.removeCallbacks(check);
            main.post(check);
        } else {
            generation++;
            browser.onPause();
            main.removeCallbacks(check);
        }
    }

    /** Touches before it can be seen belong to the text below. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) top = false;
        return ready && super.dispatchTouchEvent(event);
    }

    /** Whether a pull downwards has nothing left to scroll. */
    boolean atTop() {
        return top;
    }

    /** It takes the room it gets, and never asks for any. */
    @Override
    protected void onMeasure(int width, int height) {
        if (MeasureSpec.getMode(height) == MeasureSpec.EXACTLY) super.onMeasure(width, height);
        else setMeasuredDimension(MeasureSpec.getSize(width), 0);
    }

    private final class Client extends WebViewClient {
        @Override
        public void onPageStarted(WebView page, String url, Bitmap icon) {
            if (page != browser) return;
            boolean visible = ready;
            hidePage();
            if (visible) listener.onPage();
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView page, WebResourceRequest request) {
            Uri url = request.getUrl();
            if (page != browser) return true;
            if (T3Session.local(session.address, url)) {
                if (!request.isForMainFrame() || url.getQuery() != null) return true;
                for (int i = 0; i < paths.length(); i++)
                    if (paths.optString(i).equals(url.getEncodedPath())) return false;
                return true;
            }
            if (ready && request.hasGesture() && "https".equals(url.getScheme()))
                listener.onLink(url);
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(
                WebView page, WebResourceRequest request) {
            String method = request.getMethod();
            if (T3Session.allows(session.address, request)
                    && ("GET".equals(method) || "HEAD".equals(method))) return null;
            return new WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    403,
                    "Forbidden",
                    null,
                    new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public void onReceivedSslError(WebView page, SslErrorHandler handler, SslError error) {
            if (page == browser && T3Session.trusts(session.address, session.pin, error))
                handler.proceed();
            else handler.cancel();
        }

        @Override
        public void onPageFinished(WebView page, String url) {
            if (page == browser && url.equals(session.address + ENVIRONMENT))
                run("document.body.innerText", LiveReplyPage.this::linkedFrom);
        }

        @Override
        public void onReceivedError(
                WebView page, WebResourceRequest request, WebResourceError error) {
            if (page == browser && request.isForMainFrame()) close();
        }

        @Override
        public void onReceivedHttpError(
                WebView page, WebResourceRequest request, WebResourceResponse response) {
            if (page == browser && request.isForMainFrame()) close();
        }

        @Override
        public boolean onRenderProcessGone(WebView page, RenderProcessGoneDetail detail) {
            if (page == browser) close();
            return true;
        }
    }
}
