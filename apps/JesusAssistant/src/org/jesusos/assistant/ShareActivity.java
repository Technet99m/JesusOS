package org.jesusos.assistant;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Previews text the user shared or selected. Nothing is stored here. Leaving in any way discards
 * the preview. Confirmation offers the quote to a draft or to the T3 composer. No result is ever
 * set, so an app that offered its selection gets RESULT_CANCELED without data and keeps its text.
 */
public final class ShareActivity extends Activity {
    private static final long SETTLE_MS = 500;

    /** Exactly the quote on screen, or null once it is discarded or confirmed. */
    private SharedDraft shared;

    private boolean resumed;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        Intent intent = getIntent();
        setIntent(new Intent());
        if (!AssistActivity.unlocked(this)) return;
        if (state != null) {
            finish();
            return;
        }
        shared = read(intent);
        if (shared == null) {
            Toast.makeText(this, R.string.share_rejected, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        setContentView(R.layout.share);
        AssistActivity.placePanel(this);
        show(shared);
        offerSource(shared);
        findViewById(R.id.share_shortened)
                .setVisibility(shared.shortened ? View.VISIBLE : View.GONE);
        findViewById(R.id.share_links)
                .setVisibility(shared.linksChanged ? View.VISIBLE : View.GONE);
        findViewById(R.id.share_discard).setOnClickListener(view -> finish());
        findViewById(R.id.share_chat)
                .setOnClickListener(
                        view -> {
                            if (shared == null
                                    || !resumed
                                    || !hasWindowFocus()
                                    || !AssistActivity.unlocked(this)
                                    || !view.isEnabled()) return;
                            T3Activity.quote(this, shared);
                            shared = null;
                            finish();
                        });
        findViewById(R.id.share_create)
                .setOnClickListener(
                        view -> {
                            if (view.isEnabled()) create();
                        });
    }

    private void show(SharedDraft draft) {
        shared = draft;
        ((TextView) findViewById(R.id.share_text)).setText(draft.text);
    }

    /** Lets the user leave out the separate source link. Links inside the excerpt stay. */
    private void offerSource(SharedDraft full) {
        CheckBox include = findViewById(R.id.share_include_source);
        include.setVisibility(full.source == null ? View.GONE : View.VISIBLE);
        if (full.source == null) return;
        SharedDraft bare = full.withoutSource();
        View create = findViewById(R.id.share_create);
        View chat = findViewById(R.id.share_chat);
        Runnable settled =
                () -> {
                    if (shared != null) {
                        chat.setEnabled(true);
                        chat.setAlpha(1f);
                        create.setEnabled(true);
                        create.setAlpha(1f);
                    }
                };
        include.setOnCheckedChangeListener(
                (view, checked) -> {
                    // A discarded or confirmed preview must not come back.
                    if (shared == null) return;
                    // The panel resizes, so a tap already under way must not confirm either action.
                    create.removeCallbacks(settled);
                    chat.cancelPendingInputEvents();
                    chat.setEnabled(false);
                    chat.setAlpha(0.5f);
                    create.cancelPendingInputEvents();
                    create.setEnabled(false);
                    create.setAlpha(0.5f);
                    show(checked ? full : bare);
                    create.postDelayed(settled, SETTLE_MS);
                });
    }

    /** Reads only the action's own text extra. Other extras, ClipData and URIs are ignored. */
    private static SharedDraft read(Intent intent) {
        String extra;
        if (Intent.ACTION_SEND.equals(intent.getAction())) extra = Intent.EXTRA_TEXT;
        else if (Intent.ACTION_PROCESS_TEXT.equals(intent.getAction()))
            extra = Intent.EXTRA_PROCESS_TEXT;
        else return null;
        if (!"text/plain".equals(intent.getType()) || intent.getData() != null) return null;
        try {
            return SharedDraft.from(intent.getCharSequenceExtra(extra));
        } catch (RuntimeException malformed) {
            // A hostile sender can supply extras that fail to unparcel.
            return null;
        }
    }

    private void create() {
        if (shared == null || !resumed || !hasWindowFocus() || !AssistActivity.unlocked(this))
            return;
        try {
            // Read only. The panel is the sole writer, so its open drafts cannot be lost.
            if (LocalThreads.restore(getSharedPreferences("threads", MODE_PRIVATE).getAll())
                            .ids()
                            .size()
                    >= LocalThreads.MAX_THREADS) {
                Toast.makeText(this, R.string.no_space, Toast.LENGTH_LONG).show();
                return;
            }
        } catch (IllegalArgumentException malformed) {
            Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        SharedDraft.confirm(shared, SystemClock.elapsedRealtime());
        shared = null;
        startActivity(new Intent(this, AssistActivity.class));
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = AssistActivity.unlocked(this);
    }

    private void discard() {
        shared = null;
        if (!isFinishing()) finish();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && resumed && shared != null) discard();
    }

    @Override
    protected void onPause() {
        resumed = false;
        discard();
        super.onPause();
    }
}
