package io.github.adkimsm.up366.hook;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standalone AutoBoat (百舸争流 / Cocos Creator 3.8 {@code regatta.up366.cn}) controller.
 * Locates the active Cocos WebView, injects {@link AutoBoatScripts}, and polls lightweight status
 * for the injected panel.
 */
final class AutoBoat {
    interface Callback {
        void onResult(String json);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int MAX_TRACKED = 8;
    private static final long POLL_MS = 500L;

    private static final List<WeakReference<WebView>> TRACKED =
            Collections.synchronizedList(new ArrayList<>());

    private static volatile Run active;
    private static volatile boolean starting;
    private static int generation;

    private static volatile boolean lastInArea;
    private static volatile int lastAnswered;
    private static volatile int lastCorrect;
    private static volatile int lastWrong;
    private static volatile int lastSkipped;

    private AutoBoat() {}

    /** Tracks any loaded WebView as fallback when not found in the foreground DecorView. */
    static void onWebViewSeen(WebView webView, String url) {
        if (webView == null) return;
        synchronized (TRACKED) {
            for (WeakReference<WebView> ref : TRACKED) {
                if (ref.get() == webView) return;
            }
            TRACKED.add(new WeakReference<>(webView));
            while (TRACKED.size() > MAX_TRACKED) TRACKED.remove(0);
        }
    }

    static boolean isRunning() {
        Run run = active;
        return (run != null && !run.stopped.get()) || starting;
    }

    /** Human-readable status line for the injected panel's AutoBoat section. */
    static String statusLine() {
        if (starting) return "状态：定位百舸页面中…";
        Run run = active;
        if (run == null || run.stopped.get()) {
            if (lastAnswered > 0) {
                return "状态：已停止 · 上次已答 " + lastAnswered
                        + "（对 " + lastCorrect + " / 错 " + lastWrong + "）";
            }
            return "状态：未运行";
        }
        String areaLabel = lastInArea ? "答题中" : "等待进入";
        return "状态：运行中[" + areaLabel + "] · 已答 " + lastAnswered
                + "（对 " + lastCorrect + " / 错 " + lastWrong + "）";
    }

    /** Starts or stops AutoBoat in one tap. */
    static void toggle(final Activity activity, final Callback callback) {
        if (isRunning()) {
            stop(callback);
        } else {
            start(activity, callback);
        }
    }

    /** Locates the AutoBoat WebView and launches the in-page Cocos answering controller. */
    static void start(final Activity activity, final Callback callback) {
        final int gen = ++generation;
        starting = true;
        final Run previous = active;
        if (previous != null && !previous.stopped.get()) {
            stopRun(previous, null);
        }
        InjectedUi.refreshAutoBoatState();

        resolveTarget(activity, (webView, hasAreaHint) -> {
            if (gen != generation) {
                deliver(callback, "{\"reason\":\"superseded\"}");
                return;
            }
            if (webView == null) {
                starting = false;
                InjectedUi.refreshAutoBoatState();
                deliver(callback, "{\"error\":\"no_webview\"}");
                return;
            }
            Context context = webView.getContext();
            AutoBoatScripts.Options options = optionsFor(context);
            Run run = new Run(webView, gen);
            active = run;
            starting = false;
            lastInArea = hasAreaHint;
            lastAnswered = 0;
            lastCorrect = 0;
            lastWrong = 0;
            lastSkipped = 0;
            LogSink.event("auto_boat_start",
                    "has_area", Boolean.toString(hasAreaHint),
                    "skip_anim", Boolean.toString(options.skipAnim),
                    "accuracy", Integer.toString(options.accuracy),
                    "answer_delay_ms", Integer.toString(options.answerDelayMs),
                    "next_delay_ms", Integer.toString(options.nextDelayMs));

            evaluate(webView, AutoBoatScripts.startScript(options), json -> {
                if (gen != generation || run.stopped.get()) return;
                updateCountersFromJson(json);
                InjectedUi.refreshAutoBoatState();
                deliver(callback, json);
                schedulePoll(run);
            });
        });
    }

    /** Stops the active AutoBoat run, restores Cocos durations and returns final stats. */
    static boolean stop(final Callback callback) {
        boolean wasActive = isRunning();
        generation++;
        starting = false;
        Run run = active;
        if (run != null && !run.stopped.get()) {
            stopRun(run, callback);
        } else if (callback != null) {
            deliver(callback, "{\"running\":false,\"reason\":\"not_running\"}");
        }
        InjectedUi.refreshAutoBoatState();
        return wasActive;
    }

    /** Pushes updated AutoBoat preferences into an already-running page controller. */
    static void updateConfigIfRunning(Context context) {
        Run run = active;
        if (run == null || run.stopped.get() || context == null) return;
        evaluate(run.webView, AutoBoatScripts.updateScript(optionsFor(context)), json -> {
            updateCountersFromJson(json);
            InjectedUi.refreshAutoBoatState();
        });
    }

    private static void stopRun(final Run run, final Callback callback) {
        if (!run.stopped.compareAndSet(false, true)) return;
        if (active == run) active = null;
        evaluate(run.webView, AutoBoatScripts.stopScript(), json -> {
            updateCountersFromJson(json);
            LogSink.event("auto_boat_stop",
                    "answered", Integer.toString(lastAnswered),
                    "correct", Integer.toString(lastCorrect),
                    "wrong", Integer.toString(lastWrong),
                    "skipped", Integer.toString(lastSkipped));
            InjectedUi.refreshAutoBoatState();
            deliver(callback, json);
        });
    }

    private static void schedulePoll(final Run run) {
        MAIN.postDelayed(() -> {
            if (run.stopped.get() || run.gen != generation) return;
            evaluate(run.webView, AutoBoatScripts.statusScript(), json -> {
                if (run.stopped.get() || run.gen != generation) return;
                if (json == null || json.contains("\"error\":\"evaluate_failed\"")) {
                    // WebView detached or destroyed; stop quietly.
                    run.stopped.set(true);
                    if (active == run) active = null;
                    InjectedUi.refreshAutoBoatState();
                    return;
                }
                try {
                    JSONObject obj = new JSONObject(json);
                    if (!obj.optBoolean("installed", false)) {
                        // Page reloaded inside the same WebView: re-arm automatically if still running.
                        Context ctx = run.webView.getContext();
                        evaluate(run.webView, AutoBoatScripts.startScript(optionsFor(ctx)),
                                restarted -> {
                                    updateCountersFromJson(restarted);
                                    InjectedUi.refreshAutoBoatState();
                                    schedulePoll(run);
                                });
                        return;
                    }
                    updateCountersFromJson(json);
                    InjectedUi.refreshAutoBoatState();
                } catch (Throwable ignored) {
                    // Malformed poll result must not crash the loop.
                }
                schedulePoll(run);
            });
        }, POLL_MS);
    }

    private static void updateCountersFromJson(String json) {
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(json);
            if (obj.has("inArea")) lastInArea = obj.optBoolean("inArea", lastInArea);
            if (obj.has("answered")) lastAnswered = obj.optInt("answered", lastAnswered);
            if (obj.has("correct")) lastCorrect = obj.optInt("correct", lastCorrect);
            if (obj.has("wrong")) lastWrong = obj.optInt("wrong", lastWrong);
            if (obj.has("skipped")) lastSkipped = obj.optInt("skipped", lastSkipped);
        } catch (Throwable ignored) {
            // Keep prior stats on parse failure.
        }
    }

    static AutoBoatScripts.Options optionsFor(Context context) {
        int delayMs = Config.autoBoatDelayMs(context);
        return new AutoBoatScripts.Options(
                Config.autoBoatSkipAnim(context),
                Config.autoBoatAccuracy(context),
                delayMs,
                delayMs
        );
    }

    private interface TargetCallback {
        void onTarget(WebView webView, boolean hasAreaHint);
    }

    private static void resolveTarget(final Activity activity, final TargetCallback callback) {
        MAIN.post(() -> {
            List<WebView> candidates = collectCandidates(activity);
            if (candidates.isEmpty()) {
                callback.onTarget(null, false);
                return;
            }
            int[] bestScore = {Integer.MIN_VALUE};
            WebView[] bestView = {null};
            boolean[] bestHasArea = {false};
            probeNext(candidates, 0, bestScore, bestView, bestHasArea,
                    () -> callback.onTarget(bestView[0], bestHasArea[0]));
        });
    }

    private static void probeNext(final List<WebView> candidates, final int index,
                                  final int[] bestScore, final WebView[] bestView,
                                  final boolean[] bestHasArea, final Runnable done) {
        if (index >= candidates.size()) {
            done.run();
            return;
        }
        final WebView webView = candidates.get(index);
        final AtomicBoolean settled = new AtomicBoolean(false);
        final Runnable timeout = () -> {
            if (settled.compareAndSet(false, true)) {
                LogSink.event("auto_boat_probe_timeout", "index", Integer.toString(index));
                probeNext(candidates, index + 1, bestScore, bestView, bestHasArea, done);
            }
        };
        MAIN.postDelayed(timeout, 600L);
        try {
            webView.evaluateJavascript(AutoBoatScripts.probeScript(), value -> {
                if (!settled.compareAndSet(false, true)) return;
                MAIN.removeCallbacks(timeout);
                try {
                    JSONObject probed = new JSONObject(PageDevTools.unwrapJson(value));
                    int score = scoreProbe(probed, webView);
                    if (score > bestScore[0]) {
                        bestScore[0] = score;
                        bestView[0] = webView;
                        bestHasArea[0] = probed.optBoolean("hasArea");
                    }
                } catch (Throwable ignored) {
                    // Ignore unreadable candidate.
                }
                probeNext(candidates, index + 1, bestScore, bestView, bestHasArea, done);
            });
        } catch (Throwable ignored) {
            if (settled.compareAndSet(false, true)) {
                MAIN.removeCallbacks(timeout);
                probeNext(candidates, index + 1, bestScore, bestView, bestHasArea, done);
            }
        }
    }

    private static int scoreProbe(JSONObject probed, WebView webView) {
        int score = 0;
        if (probed.optBoolean("hasArea")) score += 2500;
        if (probed.optBoolean("hasCc")) score += 1500;
        String href = probed.optString("href", "").toLowerCase(Locale.US);
        if (href.contains("regatta.up366.cn")) score += 1500;
        if (probed.optBoolean("hasCanvas")) score += 600;
        if (probed.optBoolean("running")) score += 300;
        if (webView.isShown()) score += 300;
        score += Math.min(Math.max(probed.optInt("bodyLen"), 0), 20_000) / 200;
        return score;
    }

    private static List<WebView> collectCandidates(Activity activity) {
        List<WebView> foreground = WebViewFinder.collect(activity);
        if (!foreground.isEmpty()) return foreground;
        List<WebView> result = new ArrayList<>();
        synchronized (TRACKED) {
            for (int i = TRACKED.size() - 1; i >= 0; i--) {
                WebView webView = TRACKED.get(i).get();
                if (webView == null) {
                    TRACKED.remove(i);
                    continue;
                }
                if (webView.isAttachedToWindow() && webView.isShown()
                        && !result.contains(webView) && result.size() < MAX_TRACKED) {
                    result.add(webView);
                }
            }
        }
        return result;
    }

    private static void evaluate(WebView webView, String script,
                                 java.util.function.Consumer<String> onJson) {
        MAIN.post(() -> {
            try {
                webView.evaluateJavascript(script,
                        value -> onJson.accept(PageDevTools.unwrapJson(value)));
            } catch (Throwable error) {
                LogSink.error("auto_boat_evaluate", error);
                onJson.accept("{\"error\":\"evaluate_failed\"}");
            }
        });
    }

    private static void deliver(Callback callback, String json) {
        if (callback == null) return;
        MAIN.post(() -> {
            try {
                callback.onResult(json);
            } catch (Throwable error) {
                LogSink.error("auto_boat_callback", error);
            }
        });
    }

    private static final class Run {
        final WebView webView;
        final int gen;
        final AtomicBoolean stopped = new AtomicBoolean(false);

        Run(WebView webView, int gen) {
            this.webView = webView;
            this.gen = gen;
        }
    }
}
