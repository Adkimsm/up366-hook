package io.github.adkimsm.up366.hook;

import android.content.Context;
import android.os.SystemClock;
import android.webkit.WebView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Parses downloaded flipbook pages and XML papers inside the target process.
 */
final class QuestionPackageRecorder {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "up366-question-metadata");
        thread.setDaemon(true);
        return thread;
    });
    private static final Object REQUESTS = new Object();
    private static Request currentRequest;
    private static CurrentQuestionSet.Snapshot publishedSnapshot;

    private QuestionPackageRecorder() {}

    /** Records readiness of the target-process parser and its target-private store. */
    static void install(Context context) {
        if (context == null) return;
        LogSink.event("question_recorder_ready", "status", "ok");
    }

    static void schedule(WebView webView, String pageUrl) {
        if (webView == null || pageUrl == null || !pageUrl.startsWith("file://")) return;
        File pageFile = QuestionDataParser.pageFileFromUrl(pageUrl);
        if (pageFile == null) {
            LogSink.event("question_parse_schedule", "status", "invalid_file_url",
                    "url", LogSink.redact(pageUrl), "context", TaskContext.snapshot(webView));
            return;
        }
        if (!pageFile.isFile()) {
            LogSink.event("question_parse_schedule", "status", "page_file_missing",
                    "page", LogSink.hash(pageFile.getAbsolutePath()), "context", TaskContext.snapshot(webView));
            return;
        }
        // Common-answer WebView URLs point at the renderer, not the paper package.
        if (!new File(pageFile.getParentFile(), "questions").isDirectory()) return;
        final Request request;
        synchronized (REQUESTS) {
            if (currentRequest != null && currentRequest.matches(webView, pageFile, false)) {
                LogSink.event("question_parse_schedule", "status", "duplicate",
                        "page", LogSink.hash(pageFile.getAbsolutePath()));
                return;
            }
            request = select(webView, pageFile, false);
        }
        final String traceId = Trace.newTraceId();
        LogSink.diagnostic("question_parse_schedule", traceId, "", "queued", "", 0,
                "page", LogSink.hash(pageFile.getAbsolutePath()), "context", TaskContext.snapshot(webView));
        WORKER.execute(() -> parse(webView, pageFile, traceId, request));
    }

    static void onPaperRead(WebView webView, Object argument) {
        Context context = webView.getContext();
        if (!Config.enabled(context, Config.QUESTION_METADATA)) return;
        File directory = XmlQuestionPackage.directoryForPaperRead(context.getFilesDir(), argument);
        if (directory == null) return;
        final Request request;
        synchronized (REQUESTS) {
            if (currentRequest != null && currentRequest.matches(webView, directory, true)) return;
            request = select(webView, directory, true);
        }
        PackageIdentity identity = TaskContext.xmlPackageIdentity(webView, directory.getName());
        String traceId = Trace.newTraceId();
        WORKER.execute(() -> parseXml(context, directory, identity, traceId, request));
    }

    // Called under REQUESTS. Clearing at selection time avoids showing the previous paper while loading.
    private static Request select(WebView webView, File source, boolean xml) {
        currentRequest = new Request(webView, source, xml);
        publishedSnapshot = null;
        CurrentQuestionSet.publish(null);
        InjectedUi.refreshVisiblePanels();
        return currentRequest;
    }

    private static boolean publish(Request request, CurrentQuestionSet.Snapshot snapshot) {
        synchronized (REQUESTS) {
            if (currentRequest != request) return false;
            CurrentQuestionSet.publish(snapshot);
            publishedSnapshot = snapshot;
            InjectedUi.refreshVisiblePanels();
            return true;
        }
    }

    /** Resolves only the WebView that produced this exact snapshot, never a preloaded candidate. */
    static WebView fillTarget(CurrentQuestionSet.Snapshot snapshot) {
        synchronized (REQUESTS) {
            return currentRequest != null && publishedSnapshot == snapshot
                    && CurrentQuestionSet.snapshot() == snapshot ? currentRequest.webView.get() : null;
        }
    }

    private static void parseXml(Context context, File directory, PackageIdentity identity,
                                 String traceId, Request request) {
        long started = SystemClock.elapsedRealtime();
        try {
            XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, identity);
            CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(identity, result.roots, true);
            if (snapshot.isEmpty()) throw new IllegalArgumentException("no_xml_questions");
            if (!publish(request, snapshot)) return;
            if (Config.enabled(context, Config.ANSWER_INDEX)) {
                writeIndex(context, result.records, result.report, identity.packageVersion, traceId, started);
            }
            LogSink.diagnostic("xml_question_parsed", traceId, "", "ok", "",
                    SystemClock.elapsedRealtime() - started,
                    "fileIdHash", Trace.hash(directory.getName()), "coverage", result.report.toString());
            recordParse(context, identity, traceId, result.roots.size(), result.records.size(),
                    0, result.report.answersPresent, "parsed", "");
        } catch (Exception error) {
            synchronized (REQUESTS) {
                if (currentRequest == request) currentRequest = null; // Allow a later read to retry.
            }
            String reason = error.getClass().getSimpleName();
            LogSink.diagnostic("xml_question_parsed", traceId, "", "failed", reason,
                    SystemClock.elapsedRealtime() - started, "fileIdHash", Trace.hash(directory.getName()));
            recordParse(context, identity, traceId, 0, 0, 0, 0, "failed", reason);
        }
    }

    private static void parse(WebView webView, File pageFile, String traceId, Request request) {
        long started = SystemClock.elapsedRealtime();
        Context context = context(webView);
        PackageIdentity identity = PackageIdentity.of(pageFile);
        try {
            List<QuestionModel> questions = QuestionDataParser.parsePage(pageFile);
            List<QuestionModel> flattened = CompositeQuestionExpander.flatten(questions);
            Map<String, ListeningResourceMapper.Resource> resources =
                    ListeningResourceMapper.index(questions);
            ReadOnlyTaskMonitor.registerQuestions(webView, questions);
            SubmitDisguise.registerPackage(webView, questions);
            CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(identity, questions);
            if (publish(request, snapshot)) {
                LogSink.diagnostic("current_question_set_updated", traceId, "", "ok", "",
                        SystemClock.elapsedRealtime() - started,
                        "bookNameHash", Trace.hash(QuestionSetNameRegistry.bookName(identity.bookId)),
                        "navigationTitleHash", Trace.hash(QuestionSetNameRegistry.lastNavigationTitle()),
                        "items", Integer.toString(snapshot.itemCount()));
            }
            int roots = 0;
            for (QuestionModel question : questions) {
                if (question.parentQuestionId.length() == 0) roots++;
            }
            String pageId = identity.pageId;
            int answersPresent = -1;
            if (context != null && Config.enabled(context, Config.ANSWER_INDEX)) {
                AnswerIndexer.Result result = AnswerIndexer.index(pageFile);
                answersPresent = result.report.answersPresent;
                writeIndex(context, result.records, result.report, result.packageVersion, traceId, started);
            }
            LogSink.diagnostic("question_parsed", traceId, "", "ok", "",
                    SystemClock.elapsedRealtime() - started,
                    "page", LogSink.hash(pageFile.getAbsolutePath()),
                    "pageId", pageId,
                    "context", TaskContext.snapshot(webView),
                    "roots", Integer.toString(roots),
                    "flattened", Integer.toString(flattened.size()),
                    "mapped", Integer.toString(resources.size()),
                    "answersPresent", Integer.toString(answersPresent),
                    "resources", ListeningResourceMapper.summarize(flattened));
            recordParse(context, identity, traceId, roots, flattened.size(), resources.size(),
                    answersPresent, "parsed", "");
        } catch (Throwable error) {
            LogSink.diagnostic("question_parsed", traceId, "", "failed",
                    error.getClass().getSimpleName(), SystemClock.elapsedRealtime() - started,
                    "page", LogSink.hash(pageFile.getAbsolutePath()));
            LogSink.error("parse_question_package", error);
        }
    }

    private static void writeIndex(Context context, List<AnswerRecord> records, AnswerCoverageReport report,
                                   String packageVersion, String traceId, long started) {
        if (records.isEmpty()) return;
        try {
            int written = AnswerStore.get(context).upsert(records);
            LogSink.diagnostic("answer_index_built", traceId, "", "ok", "",
                    SystemClock.elapsedRealtime() - started, "packageVersionHash", Trace.hash(packageVersion),
                    "written", Integer.toString(written), "coverage", report.toString());
        } catch (Throwable error) {
            LogSink.diagnostic("answer_index_built", traceId, "", "failed", error.getClass().getSimpleName(),
                    SystemClock.elapsedRealtime() - started, "packageVersionHash", Trace.hash(packageVersion));
        }
    }

    private static void recordParse(Context context, PackageIdentity identity, String traceId, int roots,
                                    int flattened, int mapped, int answersPresent, String status, String reason) {
        if (context == null) return;
        try {
            AnswerStore.get(context).recordParseEvent(System.currentTimeMillis(), traceId,
                    Trace.hash(identity.packageVersion), identity.pageId, roots, flattened, mapped,
                    answersPresent, status, reason);
        } catch (Throwable error) {
            LogSink.error("parse_event_write", error);
        }
    }

    private static final class Request {
        final WeakReference<WebView> webView;
        final File source;
        final boolean xml;

        Request(WebView webView, File source, boolean xml) {
            this.webView = new WeakReference<>(webView);
            this.source = source;
            this.xml = xml;
        }

        boolean matches(WebView view, File file, boolean isXml) {
            return webView.get() == view && source.equals(file) && xml == isXml;
        }
    }

    private static Context context(WebView webView) {
        try {
            return webView == null ? null : webView.getContext();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
