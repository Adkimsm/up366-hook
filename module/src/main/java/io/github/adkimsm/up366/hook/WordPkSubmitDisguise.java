package io.github.adkimsm.up366.hook;

import android.content.Context;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;

/**
 * Runtime OkHttp half of Word PK submit-time disguise. Armed whenever {@link WordPk} is started
 * while {@link Config#SUBMIT_DISGUISE} is enabled. Intercepts {@code wordsbtl/student/submit}
 * (including {@code /submit/practice} for wrong-word PK) and {@code word-king/submit} form POSTs
 * (confirmed to go through {@code JSInterfaceV7.httpRequest} -> OkHttp 4 {@code okhttp3.FormBody})
 * and rewrites {@code submitJson.duration} and {@code wordInfos[].answerTime}. Fails open on every
 * error.
 */
final class WordPkSubmitDisguise {
    private static final long ARM_TTL_MS = 30L * 60_000L;
    private static final Random RANDOM = new Random();

    private static volatile boolean armed;
    private static volatile long armedUntilMs;

    private WordPkSubmitDisguise() {}

    static void arm() {
        armed = true;
        armedUntilMs = SystemClock.elapsedRealtime() + ARM_TTL_MS;
        LogSink.event("word_pk_disguise_armed", "ttl_min", "30");
    }

    static boolean isArmed() {
        if (!armed) return false;
        if (SystemClock.elapsedRealtime() > armedUntilMs) {
            armed = false;
            return false;
        }
        return true;
    }

    /**
     * Rewrites one OkHttp {@code Request} if armed and targeting a Word PK submit endpoint; returns
     * the original {@code request} untouched in all other cases.
     */
    static Object maybeRewriteRequest(ClassLoader loader, Context context, Object request) {
        if (request == null || loader == null || context == null || !isArmed()) return request;
        if (!Config.enabled(context, Config.SUBMIT_DISGUISE)) return request;
        try {
            String method = String.valueOf(OkHttpRecorder.callNoArg(request, "method"));
            if (!"POST".equalsIgnoreCase(method)) return request;
            String url = String.valueOf(OkHttpRecorder.callNoArg(request, "url"));
            if (!WordPkSubmitRewriter.isTargetUrl(url)) return request;

            Object body = OkHttpRecorder.callNoArg(request, "body");
            if (body == null) return request;
            Object contentType = OkHttpRecorder.callNoArg(body, "contentType");
            String ctText = contentType == null ? "" : String.valueOf(contentType).toLowerCase(Locale.US);
            if (!ctText.isEmpty() && !ctText.contains("application/x-www-form-urlencoded")) {
                return request;
            }

            byte[] bytes = OkHttpRecorder.readBodyBytes(body);
            if (bytes == null || bytes.length == 0) return request;
            String bodyText = new String(bytes, StandardCharsets.UTF_8);

            int configuredSec = Config.wordPkTimeSec(context);
            WordPkSubmitRewriter.Result rewritten = WordPkSubmitRewriter.rewriteFormBody(
                    bodyText, configuredSec, System.currentTimeMillis(), RANDOM);
            if (rewritten == null) return request;

            Object newBody = buildFormBody(loader, contentType, rewritten);
            if (newBody == null) return request;

            Object reqBuilder = OkHttpRecorder.callNoArg(request, "newBuilder");
            Class<?> requestBodyClass = Class.forName("okhttp3.RequestBody", false, loader);
            Method methodSetter = reqBuilder.getClass().getMethod("method", String.class, requestBodyClass);
            methodSetter.invoke(reqBuilder, method, newBody);
            Object rebuilt = OkHttpRecorder.callNoArg(reqBuilder, "build");
            if (rebuilt == null) return request;

            LogSink.event("word_pk_submit_disguise",
                    "kind", WordPkSubmitRewriter.kindOf(url),
                    "old_ms", Long.toString(rewritten.oldDurationMs),
                    "new_ms", Long.toString(rewritten.newDurationMs),
                    "duration_rewritten", Boolean.toString(rewritten.durationRewritten),
                    "words", Integer.toString(rewritten.wordCount),
                    "times_rewritten", Integer.toString(rewritten.rewrittenTimes),
                    "double_encoded", Boolean.toString(rewritten.doubleEncoded));
            return rebuilt;
        } catch (Throwable error) {
            LogSink.error("word_pk_submit_disguise", error);
            return request;
        }
    }

    private static Object buildFormBody(ClassLoader loader, Object contentType,
                                        WordPkSubmitRewriter.Result result) {
        try {
            Class<?> formBuilderClass = Class.forName("okhttp3.FormBody$Builder", false, loader);
            Object builder = formBuilderClass.getDeclaredConstructor().newInstance();
            Method add = formBuilderClass.getMethod("add", String.class, String.class);
            for (WordPkSubmitRewriter.FormField field : result.fields) {
                add.invoke(builder, field.name, field.value);
            }
            return formBuilderClass.getMethod("build").invoke(builder);
        } catch (Throwable ignored) {
            // Fall back to RequestBody.create(MediaType, String) below.
        }
        try {
            Class<?> requestBodyClass = Class.forName("okhttp3.RequestBody", false, loader);
            Class<?> mediaTypeClass = Class.forName("okhttp3.MediaType", false, loader);
            Method create = requestBodyClass.getMethod("create", mediaTypeClass, String.class);
            return create.invoke(null, contentType, result.rewrittenBody);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
