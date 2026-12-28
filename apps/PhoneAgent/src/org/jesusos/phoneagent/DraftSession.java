package org.jesusos.phoneagent;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * One Insert tap from the signed assistant. No app launch, gesture, Enter or arbitrary node choice.
 * The main thread owns the session. Only the calling Binder thread waits for a result.
 */
final class DraftSession {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long LIFETIME = 30_000;

    final String app;
    private final String source;
    private final boolean remembering;
    private final String id;
    private final AgentService service;
    private final long deadline;
    private CompletableFuture<String> reply;
    private Observation bound;
    private boolean dispatched;
    private DraftEdit edit;
    private String replacement;

    private DraftSession(
            AgentService service,
            String id,
            String app,
            String source,
            boolean remembering,
            CompletableFuture<String> reply) {
        this.service = service;
        this.id = id;
        this.source = source;
        this.remembering = remembering;
        this.app = app;
        this.reply = reply;
        deadline = SystemClock.elapsedRealtime() + LIFETIME;
    }

    static String call(String method, String id, Bundle extras) {
        return call(method, id, extras, null);
    }

    static String call(String method, String id, Bundle extras, Bundle preview) {
        boolean undo = "undoDraft".equals(method);
        boolean cancel = "cancelDraft".equals(method);
        boolean remember = "rememberDraft".equals(method) || "inspectDraft".equals(method);
        boolean prepare = "prepareDraft".equals(method) || remember;
        String key = prepare ? "package" : "text";
        String source = prepare && extras != null ? extras.getString("source") : null;
        if (prepare && !remember && source == null) return "invalid";
        if (cancel || undo
                ? extras != null
                : extras == null
                        || extras.size() != (source == null ? 1 : 2)
                        || extras.getString(key) == null) return invalid(method, id);
        String value = cancel || undo ? null : extras.getString(key);
        if (!cancel
                && !undo
                && (value.isBlank()
                        || value.length() > (prepare ? 100 : 2000)
                        || !Fields.input(value)
                        || !Fields.visible(value))) return invalid(method, id);
        CompletableFuture<String> result = new CompletableFuture<>();
        MAIN.post(
                () -> {
                    if (result.isDone() && !cancel) return;
                    AgentService service = AgentService.instance();
                    if (service == null) {
                        result.complete("unavailable");
                        return;
                    }
                    try {
                        handle(service, id, method, value, source, result, preview);
                    } catch (RuntimeException unavailable) {
                        if (service.draft != null && id.equals(service.draft.id))
                            service.draft.end("unavailable");
                        result.complete("unavailable");
                    }
                });
        try {
            return result.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException unavailable) {
            // A pending callback must not dispatch an action after this call has returned.
        }
        result.cancel(false);
        MAIN.post(
                () -> {
                    AgentService service = AgentService.instance();
                    if (service != null && service.draft != null && service.draft.reply == result)
                        service.draft.end("unavailable");
                });
        return prepare || cancel ? "unavailable" : "unverified";
    }

    private static String invalid(String method, String id) {
        if ("applyDraft".equals(method) || "undoDraft".equals(method)) {
            // Consume an invalid edit too. Do not leave a writable, visible permit behind.
            call("cancelDraft", id, null);
        }
        return "invalid";
    }

    private static void handle(
            AgentService service,
            String id,
            String method,
            String value,
            String source,
            CompletableFuture<String> result,
            Bundle preview) {
        DraftSession current = service.draft;
        SharedPreferences claims = service.getSharedPreferences("tasks", 0);
        if ("cancelDraft".equals(method)) {
            if (current != null && id.equals(current.id)) current.end("stopped");
            // Cancellation can arrive before prepare on the Binder pool.
            if (!claims.contains(id)) claims.edit().putBoolean(id, true).apply();
            result.complete("stopped");
        } else if ("rememberDraft".equals(method) || "inspectDraft".equals(method)) {
            if (current != null || AgentService.running()) result.complete("busy");
            else if (!permitted(service, value)) result.complete("disabled");
            else {
                DraftSession session = new DraftSession(service, id, value, source, true, result);
                service.draft = session;
                session.read(screen -> session.remember(screen, preview));
            }
        } else if ("prepareDraft".equals(method)) {
            if (claims.contains(id)) result.complete("duplicate");
            else if (!service.draftSources.valid(source, SystemClock.elapsedRealtime()))
                result.complete("stale");
            else if (current != null || AgentService.running()) result.complete("busy");
            else if (!permitted(service, value)) result.complete("disabled");
            else if (!claims.edit().putBoolean(id, true).commit() || result.isDone())
                result.complete("unavailable");
            else {
                DraftSession session = new DraftSession(service, id, value, source, false, result);
                // Let the card and its keyboard disappear before checking the original field.
                service.showDraft(session, () -> MAIN.postDelayed(session::prepare, 300));
                MAIN.postDelayed(() -> session.end("stale"), LIFETIME);
            }
        } else if (current == null
                || !id.equals(current.id)
                || current.bound == null
                || !"ready".equals(current.reply.getNow(""))) result.complete("stale");
        else {
            // Replace the completed prepare reply before any asynchronous work. No second apply.
            current.reply = result;
            current.read(now -> current.apply(now, value));
        }
    }

    private static boolean permitted(AgentService service, String app) {
        return Access.builtIn(service)
                && Access.enabled(service)
                && AppCatalog.launch(service, app) != null;
    }

    boolean boundToWindow() {
        return remembering || bound != null;
    }

    private void remember(Observation screen, Bundle preview) {
        byte[] identity = screen.draftIdentity();
        if (identity == null) end("ambiguous");
        else if (service.draftSources.valid(id, SystemClock.elapsedRealtime())) end("duplicate");
        else if (!screen.draftMatches("")) {
            // Only a verified write can advance an empty source to this exact occupied field.
            // Return the old handle without creating an alias or renewing its lifetime.
            boolean same =
                    source != null
                            && service.draftSources.matches(
                                    source, identity, SystemClock.elapsedRealtime());
            DraftEdit captured = preview == null ? null : screen.draftEdit();
            if (same
                    && service.draftSources.edit(source) == null
                    && (preview == null || (captured != null && !captured.selection))) {
                end("same");
            } else if (captured == null || !screen.draftStillFocused()) {
                end("occupied");
            } else {
                // A fresh, read-only handle. Never give the caller surrounding text.
                rememberSource(identity, captured);
                preview.putString("excerpt", captured.excerpt);
                preview.putBoolean("selection", captured.selection);
                end("rewrite");
            }
        } else {
            rememberSource(identity, null);
            end("remembered");
        }
    }

    private void rememberSource(byte[] identity, DraftEdit captured) {
        service.draftSources.add(id, identity, SystemClock.elapsedRealtime());
        service.draftSources.setEdit(id, captured);
        MAIN.postDelayed(
                () -> service.draftSources.expire(SystemClock.elapsedRealtime()),
                DraftSources.LIFETIME);
    }

    private boolean live() {
        if (service.draft != this) return false;
        try {
            if (!reply.isDone()
                    && SystemClock.elapsedRealtime() < deadline
                    && (remembering
                            || (service.showingDraft()
                                    && service.draftSources.valid(
                                            source, SystemClock.elapsedRealtime())))
                    && !AgentService.running()
                    && permitted(service, app)) return true;
        } catch (RuntimeException unavailable) {
            // Fail closed on a package or service change.
        }
        end("stale");
        return false;
    }

    private void read(Consumer<Observation> next) {
        if (live()) service.readDraft(() -> inspect(next));
    }

    private void inspect(Consumer<Observation> next) {
        try {
            Observation screen =
                    Observation.read(service, app, Set.of(app), false, null, AppTasks.NONE);
            MAIN.post(() -> capture(screen, next));
        } catch (RuntimeException blocked) {
            MAIN.post(() -> end("protected"));
        }
    }

    private void capture(Observation screen, Consumer<Observation> next) {
        if (!live()) return;
        // Require Android's secure-window check even for a text-only preview.
        screen.capture(
                service,
                png -> {
                    if (!live()) return;
                    try {
                        if (png == null || !screen.focused()) end("protected");
                        else next.accept(screen);
                    } catch (RuntimeException unavailable) {
                        end("stale");
                    }
                });
    }

    private void prepare() {
        read(
                screen -> {
                    if (!service.draftSources.matches(
                            source, screen.draftIdentity(), SystemClock.elapsedRealtime())) {
                        end("stale");
                        return;
                    }
                    edit = service.draftSources.edit(source);
                    if (!selectionMatches(screen)) {
                        end("stale");
                        return;
                    }
                    bound = screen;
                    if (!reply.complete("ready")) end("stale");
                });
    }

    private boolean selectionMatches(Observation screen) {
        if (edit == null) return true;
        DraftEdit current = screen.draftEdit();
        return current != null && edit.matches(current.anchor, current.caret);
    }

    private void apply(Observation now, String value) {
        if (!now.revision.equals(bound.revision)
                || !now.sameDraftField(bound)
                || !selectionMatches(now)
                || !service.draftSources.matches(
                        source, now.draftIdentity(), SystemClock.elapsedRealtime())) {
            end("stale");
            return;
        }
        replacement = value;
        String text = edit == null ? value : edit.replace(now.draftText(), value);
        if (text == null) {
            end("stale");
            return;
        }
        if (now.draftMatches(text)) {
            end("applied");
            return;
        }
        service.readDraft(
                () -> {
                    BooleanSupplier action = now.prepare("type", now.draftField(), text, 0, 0);
                    MAIN.post(() -> commit(now, text, action));
                });
    }

    private void commit(Observation now, String text, BooleanSupplier action) {
        if (!live()) return;
        try {
            if (action == null || !now.draftStillFocused()) {
                end("stale");
                return;
            }
            dispatched = true;
            if (!action.getAsBoolean()) {
                end("unverified");
                return;
            }
            MAIN.postDelayed(() -> read(after -> verify(now, after, text)), 250);
        } catch (RuntimeException unavailable) {
            end("unverified");
        }
    }

    private void verify(Observation before, Observation after, String text) {
        byte[] identity = after.draftIdentity();
        if (identity == null
                || !after.sameDraftField(before)
                || !after.draftMatches(text)
                || !Arrays.equals(before.draftIdentity(text), identity)) {
            end("unverified");
            return;
        }
        if (edit != null) {
            DraftEdit current = after.draftEdit();
            if (current == null) {
                end("unverified");
                return;
            }
            if (replacement == null) {
                service.draftSources.remove(source);
                end("applied");
                return;
            }
            service.draftSources.setEdit(
                    source, edit.verified(replacement, current.anchor, current.caret));
        }
        service.draftSources.advance(source, identity);
        end("applied");
    }

    void end(String state) {
        if (service.draft != this) return;
        if (remembering) service.draft = null;
        else service.closeDraft(this);
        if (dispatched && !"applied".equals(state)) service.draftSources.clear();
        bound = null;
        reply.complete(dispatched && !"applied".equals(state) ? "unverified" : state);
    }
}
