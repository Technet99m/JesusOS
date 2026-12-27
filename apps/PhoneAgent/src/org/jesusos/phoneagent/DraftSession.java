package org.jesusos.phoneagent;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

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
    private final String id;
    private final AgentService service;
    private final long deadline;
    private CompletableFuture<String> reply;
    private Observation bound;
    private boolean dispatched;

    private DraftSession(
            AgentService service, String id, String app, CompletableFuture<String> reply) {
        this.service = service;
        this.id = id;
        this.app = app;
        this.reply = reply;
        deadline = SystemClock.elapsedRealtime() + LIFETIME;
    }

    static String call(String method, String id, Bundle extras) {
        boolean cancel = "cancelDraft".equals(method);
        boolean prepare = "prepareDraft".equals(method);
        String key = prepare ? "package" : "text";
        if (cancel
                ? extras != null
                : extras == null || extras.size() != 1 || extras.getString(key) == null)
            return "invalid";
        String value = cancel ? null : extras.getString(key);
        if (!cancel
                && (value.isBlank()
                        || value.length() > (prepare ? 100 : 2000)
                        || !Fields.input(value))) return "invalid";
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
                        handle(service, id, prepare, cancel, value, result);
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

    private static void handle(
            AgentService service,
            String id,
            boolean prepare,
            boolean cancel,
            String value,
            CompletableFuture<String> result) {
        DraftSession current = service.draft;
        SharedPreferences claims = service.getSharedPreferences("tasks", 0);
        if (cancel) {
            if (current != null && id.equals(current.id)) current.end("stopped");
            // Cancellation can arrive before prepare on the Binder pool.
            if (!claims.contains(id)) claims.edit().putBoolean(id, true).apply();
            result.complete("stopped");
        } else if (prepare) {
            if (claims.contains(id)) result.complete("duplicate");
            else if (current != null || AgentService.running()) result.complete("busy");
            else if (!permitted(service, value)) result.complete("disabled");
            else if (!claims.edit().putBoolean(id, true).commit() || result.isDone())
                result.complete("unavailable");
            else {
                DraftSession session = new DraftSession(service, id, value, result);
                service.showDraft(session, session::prepare);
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

    private boolean live() {
        if (service.draft != this) return false;
        try {
            if (!reply.isDone()
                    && SystemClock.elapsedRealtime() < deadline
                    && service.showingDraft()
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
        // Require Android's secure-window check. No image or field leaves this process.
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
                    if (screen.draftField() < 0) {
                        end("ambiguous");
                        return;
                    }
                    bound = screen;
                    if (!reply.complete("ready")) end("stale");
                });
    }

    private void apply(Observation now, String text) {
        if (!now.revision.equals(bound.revision) || !now.sameDraftField(bound)) {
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
            if (action == null || !now.focused()) {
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
        end(after.sameDraftField(before) && after.draftMatches(text) ? "applied" : "unverified");
    }

    void end(String state) {
        if (service.draft != this) return;
        service.closeDraft(this);
        bound = null;
        reply.complete(dispatched && !"applied".equals(state) ? "unverified" : state);
    }
}
