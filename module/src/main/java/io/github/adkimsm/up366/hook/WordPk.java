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
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Independent Word PK controller. Completely decoupled from question-package parsing
 * ({@link QuestionPackageRecorder}) and the local answer database ({@link AnswerStore}): it locates
 * the visible Word PK WebView (both in-game {@code .u3-pk-core}/{@code .u3-spell} and pre-start
 * lobby {@code #app.word}/{@code .word-pk}), injects {@link WordPkScripts}, polls lightweight
 * status for the injected panel, and arms {@link WordPkSubmitDisguise} when disguise is enabled.
 */
final class WordPk {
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

    private static volatile String lastMode = "";
    private static volatile int lastAnswered;
    private static volatile int lastCorrect;
    private static volatile int lastWrong;
    private static volatile int lastFailed;

    private WordPk() {}

    /** Tracks any loaded WebView (file:// or http(s)://) as fallback when not in DecorView. */
    static void onWebViewSeen(WebView webView, String url) {
        if (webView == null) return;
        synchronized (TRACKED) {
            boolean exists = false;
            for (WeakReference<WebView> ref : TRACKED) {
                if (ref.get() == webView) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                TRACKED.add(new WeakReference<>(webView));
                while (TRACKED.size() > MAX_TRACKED) TRACKED.remove(0);
            }
        }
        maybeHandoff(webView, url);
    }

    /**
     * When the user pre-started Word PK on an entry page (e.g. 个性化词本首页) and tapping
     * "开始PK" opens {@code study.html} in a new WebView/Activity via {@code openWebView}, migrate
     * the active waiting session onto the new Word PK WebView automatically.
     */
    private static void maybeHandoff(final WebView webView, final String url) {
        if (!WordPkScripts.isWordPkPageUrl(url)) return;
        final Run current = active;
        if (current == null || current.stopped.get() || current.webView == webView) return;
        if (!"waiting".equals(lastMode)) return;
        MAIN.post(() -> {
            Run latest = active;
            if (latest == null || latest.stopped.get() || latest.webView == webView) return;
            if (!"waiting".equals(lastMode)) return;
            if (latest.stopped.compareAndSet(false, true)) {
                evaluate(latest.webView, WordPkScripts.stopScript(), ignored -> { });
            }
            final int gen = ++generation;
            Context context = webView.getContext();
            if (Config.enabled(context, Config.SUBMIT_DISGUISE)) {
                WordPkSubmitDisguise.arm();
            }
            WordPkScripts.Options options = optionsFor(context);
            Run next = new Run(webView, gen);
            active = next;
            lastMode = "waiting";
            LogSink.event("word_pk_handoff",
                    "url", LogSink.limit(LogSink.redact(url), 160));
            evaluate(webView, WordPkScripts.startScript(options), json -> {
                if (gen != generation || next.stopped.get()) return;
                updateCountersFromJson(json);
                InjectedUi.refreshWordPkState();
                schedulePoll(next);
            });
        });
    }

    static boolean isRunning() {
        Run run = active;
        return (run != null && !run.stopped.get()) || starting;
    }

    /** Human-readable status line for the injected panel's Word PK section. */
    static String statusLine() {
        if (starting) return "状态：定位 PK 页面中…";
        Run run = active;
        if (run == null || run.stopped.get()) {
            if (lastAnswered > 0) {
                return "状态：已停止 · 上次已答 " + lastAnswered
                        + "（对 " + lastCorrect + " / 错 " + lastWrong + "）";
            }
            return "状态：未运行";
        }
        String modeLabel;
        if ("choice".equals(lastMode)) modeLabel = "选择题";
        else if ("spell".equals(lastMode)) modeLabel = "拼写";
        else modeLabel = "等待开局";
        return "状态：运行中[" + modeLabel + "] · 已答 " + lastAnswered
                + "（对 " + lastCorrect + " / 错 " + lastWrong
                + (lastFailed > 0 ? " / 失败 " + lastFailed : "") + "）";
    }

    /** Starts or stops Word PK in one tap (used by the top hot-action button). */
    static void toggle(final Activity activity, final Callback callback) {
        if (isRunning()) {
            stop(callback);
        } else {
            start(activity, callback);
        }
    }

    /** Locates the Word PK WebView and launches the in-page skip/answering controller. */
    static void start(final Activity activity, final Callback callback) {
        final int gen = ++generation;
        starting = true;
        final Run previous = active;
        if (previous != null && !previous.stopped.get()) {
            stopRun(previous, null);
        }
        InjectedUi.refreshWordPkState();

        resolveTarget(activity, (webView, modeHint) -> {
            if (gen != generation) {
                deliver(callback, "{\"reason\":\"superseded\"}");
                return;
            }
            if (webView == null) {
                starting = false;
                InjectedUi.refreshWordPkState();
                deliver(callback, "{\"error\":\"no_webview\"}");
                return;
            }
            Context context = webView.getContext();
            if (Config.enabled(context, Config.SUBMIT_DISGUISE)) {
                WordPkSubmitDisguise.arm();
            }
            WordPkScripts.Options options = optionsFor(context);
            Run run = new Run(webView, gen);
            active = run;
            starting = false;
            lastMode = modeHint;
            lastAnswered = 0;
            lastCorrect = 0;
            lastWrong = 0;
            lastFailed = 0;
            LogSink.event("word_pk_start",
                    "hint", modeHint,
                    "skip_anim", Boolean.toString(options.skipAnim),
                    "accuracy", Integer.toString(options.accuracy),
                    "interval_ms", Integer.toString(options.intervalMs),
                    "disguise", Boolean.toString(options.disguiseEnabled));

            evaluate(webView, WordPkScripts.startScript(options), json -> {
                if (gen != generation || run.stopped.get()) return;
                updateCountersFromJson(json);
                InjectedUi.refreshWordPkState();
                deliver(callback, json);
                schedulePoll(run);
            });
        });
    }

    /** Stops the active Word PK run, cleans up injected skip CSS and returns final stats. */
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
        InjectedUi.refreshWordPkState();
        return wasActive;
    }

    /** Pushes updated Word PK preferences into an already-running page controller. */
    static void updateConfigIfRunning(Context context) {
        Run run = active;
        if (run == null || run.stopped.get() || context == null) return;
        if (Config.enabled(context, Config.SUBMIT_DISGUISE)) {
            WordPkSubmitDisguise.arm();
        }
        evaluate(run.webView, WordPkScripts.updateScript(optionsFor(context)), json -> {
            updateCountersFromJson(json);
            InjectedUi.refreshWordPkState();
        });
    }

    private static void stopRun(final Run run, final Callback callback) {
        if (!run.stopped.compareAndSet(false, true)) return;
        if (active == run) active = null;
        evaluate(run.webView, WordPkScripts.stopScript(), json -> {
            updateCountersFromJson(json);
            LogSink.event("word_pk_stop",
                    "answered", Integer.toString(lastAnswered),
                    "correct", Integer.toString(lastCorrect),
                    "wrong", Integer.toString(lastWrong),
                    "failed", Integer.toString(lastFailed));
            InjectedUi.refreshWordPkState();
            deliver(callback, json);
        });
    }

    private static void schedulePoll(final Run run) {
        MAIN.postDelayed(() -> {
            if (run.stopped.get() || run.gen != generation) return;
            evaluate(run.webView, WordPkScripts.statusScript(), json -> {
                if (run.stopped.get() || run.gen != generation) return;
                if (json == null || json.contains("\"error\":\"evaluate_failed\"")) {
                    // WebView detached or destroyed; stop quietly.
                    run.stopped.set(true);
                    if (active == run) active = null;
                    InjectedUi.refreshWordPkState();
                    return;
                }
                try {
                    JSONObject obj = new JSONObject(json);
                    if (!obj.optBoolean("installed", false)) {
                        // Page reloaded inside the same WebView: re-arm automatically if still running.
                        Context ctx = run.webView.getContext();
                        evaluate(run.webView, WordPkScripts.startScript(optionsFor(ctx)),
                                restarted -> {
                                    updateCountersFromJson(restarted);
                                    InjectedUi.refreshWordPkState();
                                    schedulePoll(run);
                                });
                        return;
                    }
                    updateCountersFromJson(json);
                    InjectedUi.refreshWordPkState();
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
            if (obj.has("mode")) lastMode = obj.optString("mode", lastMode);
            if (obj.has("answered")) lastAnswered = obj.optInt("answered", lastAnswered);
            if (obj.has("correct")) lastCorrect = obj.optInt("correct", lastCorrect);
            if (obj.has("wrong")) lastWrong = obj.optInt("wrong", lastWrong);
            if (obj.has("failed")) lastFailed = obj.optInt("failed", lastFailed);
        } catch (Throwable ignored) {
            // Keep prior stats on parse failure.
        }
    }

    static WordPkScripts.Options optionsFor(Context context) {
        return new WordPkScripts.Options(
                Config.wordPkSkipAnim(context),
                Config.wordPkAccuracy(context),
                Config.wordPkIntervalMs(context),
                Config.enabled(context, Config.SUBMIT_DISGUISE),
                Config.wordPkTimeSec(context)
        );
    }

    private interface TargetCallback {
        void onTarget(WebView webView, String modeHint);
    }

    private static void resolveTarget(final Activity activity, final TargetCallback callback) {
        MAIN.post(() -> {
            List<WebView> candidates = collectCandidates(activity);
            if (candidates.isEmpty()) {
                callback.onTarget(null, "");
                return;
            }
            int[] bestScore = {Integer.MIN_VALUE};
            WebView[] bestView = {null};
            String[] bestHint = {"waiting"};
            probeNext(candidates, 0, bestScore, bestView, bestHint,
                    () -> callback.onTarget(bestView[0], bestHint[0]));
        });
    }

    private static void probeNext(final List<WebView> candidates, final int index,
                                  final int[] bestScore, final WebView[] bestView,
                                  final String[] bestHint, final Runnable done) {
        if (index >= candidates.size()) {
            done.run();
            return;
        }
        final WebView webView = candidates.get(index);
        final AtomicBoolean settled = new AtomicBoolean(false);
        final Runnable timeout = () -> {
            if (settled.compareAndSet(false, true)) {
                LogSink.event("word_pk_probe_timeout", "index", Integer.toString(index));
                probeNext(candidates, index + 1, bestScore, bestView, bestHint, done);
            }
        };
        MAIN.postDelayed(timeout, 600L);
        try {
            webView.evaluateJavascript(WordPkScripts.probeScript(), value -> {
                if (!settled.compareAndSet(false, true)) return;
                MAIN.removeCallbacks(timeout);
                try {
                    JSONObject probed = new JSONObject(PageDevTools.unwrapJson(value));
                    int score = scoreProbe(probed, webView);
                    if (score > bestScore[0]) {
                        bestScore[0] = score;
                        bestView[0] = webView;
                        bestHint[0] = probed.optBoolean("choice") ? "choice"
                                : probed.optBoolean("spell") ? "spell" : "waiting";
                    }
                } catch (Throwable ignored) {
                    // Ignore unreadable candidate.
                }
                probeNext(candidates, index + 1, bestScore, bestView, bestHint, done);
            });
        } catch (Throwable ignored) {
            if (settled.compareAndSet(false, true)) {
                MAIN.removeCallbacks(timeout);
                probeNext(candidates, index + 1, bestScore, bestView, bestHint, done);
            }
        }
    }

    private static int scoreProbe(JSONObject probed, WebView webView) {
        int score = 0;
        if (probed.optBoolean("choice")) score += 2000;
        if (probed.optBoolean("spell")) score += 1800;
        if (probed.optBoolean("pkShell")) score += 1200;
        if (probed.optBoolean("running")) score += 300;
        String href = probed.optString("href", "").toLowerCase(java.util.Locale.US);
        if (href.contains("pk") || href.contains("study.html")) score += 200;
        if (webView.isShown()) score += 150;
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
                LogSink.error("word_pk_evaluate", error);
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
                LogSink.error("word_pk_callback", error);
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
