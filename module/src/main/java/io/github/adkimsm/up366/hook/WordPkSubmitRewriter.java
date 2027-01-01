package io.github.adkimsm.up366.hook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Pure-Java rewriter for Word PK submission form payloads ({@code wordsbtl/student/submit},
 * {@code wordsbtl/student/submit/practice} for wrong-word PK, and {@code word-king/submit}).
 * Rewrites {@code submitJson.duration} (milliseconds, only when numeric so timed non-scoring rounds
 * keep their empty string) and {@code submitJson.wordInfos[].answerTime} onto a plausible monotonic
 * timeline ending near {@code nowMs}. Fails open (returns {@code null}) on any unknown or
 * unparseable body.
 */
final class WordPkSubmitRewriter {
    static final int MIN_AUTO_SECONDS = 10;
    static final int DEFAULT_EMPTY_SECONDS = 30;
    static final int MAX_SECONDS = 86_400;

    static final class FormField {
        final String name;
        final String value;

        FormField(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    static final class Result {
        final String rewrittenBody;
        final List<FormField> fields;
        final long oldDurationMs;
        final long newDurationMs;
        final boolean durationRewritten;
        final int wordCount;
        final int rewrittenTimes;
        final boolean doubleEncoded;

        Result(String rewrittenBody, List<FormField> fields, long oldDurationMs, long newDurationMs,
               boolean durationRewritten, int wordCount, int rewrittenTimes,
               boolean doubleEncoded) {
            this.rewrittenBody = rewrittenBody;
            this.fields = Collections.unmodifiableList(fields);
            this.oldDurationMs = oldDurationMs;
            this.newDurationMs = newDurationMs;
            this.durationRewritten = durationRewritten;
            this.wordCount = wordCount;
            this.rewrittenTimes = rewrittenTimes;
            this.doubleEncoded = doubleEncoded;
        }
    }

    private WordPkSubmitRewriter() {}

    /** Matches regular Word PK, wrong-word practice PK, and Word King submit endpoints. */
    static boolean isTargetUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.contains("word-king/submit")
                || lower.contains("wordsbtl/student/submit");
    }

    static String kindOf(String url) {
        if (url == null) return "word_pk";
        String lower = url.toLowerCase(Locale.US);
        if (lower.contains("word-king/submit")) {
            return "word_king";
        }
        if (lower.contains("/submit/practice")) {
            return "word_pk_practice";
        }
        return "word_pk";
    }

    /**
     * Resolves target total duration in seconds. Positive configured values are clamped; {@code <=0}
     * computes a natural pace of 2.5–4.0s per word.
     */
    static int computeTargetSeconds(int configuredSeconds, int wordCount, Random random) {
        if (configuredSeconds > 0) {
            return Math.max(1, Math.min(MAX_SECONDS, configuredSeconds));
        }
        if (wordCount <= 0) return DEFAULT_EMPTY_SECONDS;
        double sample = random == null ? 0.5 : random.nextDouble();
        double rate = 2.5 + sample * 1.5;
        return Math.max(MIN_AUTO_SECONDS, (int) Math.round(wordCount * rate));
    }

    /**
     * Rewrites {@code submitJson} inside a {@code application/x-www-form-urlencoded} request body.
     * Returns {@code null} when the body does not contain a parseable {@code submitJson} or nothing
     * changed.
     */
    static Result rewriteFormBody(String bodyText, int configuredSeconds, long nowMs,
                                  Random random) {
        if (bodyText == null || bodyText.isEmpty() || !bodyText.contains("submitJson")) {
            return null;
        }
        try {
            String[] pairs = bodyText.split("&", -1);
            List<String> rawParts = new ArrayList<>(pairs.length);
            List<FormField> decodedFields = new ArrayList<>(pairs.length);
            int submitIndex = -1;
            String submitDecoded = null;

            for (int i = 0; i < pairs.length; i++) {
                String pair = pairs[i];
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
                String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
                String key = decode(rawKey);
                String val = decode(rawVal);
                if ("submitJson".equals(key) && submitIndex < 0) {
                    submitIndex = rawParts.size();
                    submitDecoded = val;
                }
                rawParts.add(pair);
                decodedFields.add(new FormField(key, val));
            }
            if (submitIndex < 0 || submitDecoded == null || submitDecoded.isEmpty()) {
                return null;
            }

            boolean doubleEncoded = false;
            JSONObject submitJson = parseJson(submitDecoded);
            if (submitJson == null) {
                String secondDecode = decode(submitDecoded);
                submitJson = parseJson(secondDecode);
                if (submitJson == null) return null;
                doubleEncoded = true;
            }

            JSONArray wordInfos = submitJson.optJSONArray("wordInfos");
            int wordCount = wordInfos == null ? 0 : wordInfos.length();
            int targetSeconds = computeTargetSeconds(configuredSeconds, wordCount, random);
            long targetMs = targetSeconds * 1000L;

            long oldDurationMs = -1L;
            boolean durationRewritten = false;
            if (submitJson.has("duration")) {
                Object rawDuration = submitJson.opt("duration");
                if (rawDuration instanceof Number) {
                    oldDurationMs = ((Number) rawDuration).longValue();
                    submitJson.put("duration", targetMs);
                    durationRewritten = true;
                } else if (rawDuration instanceof String) {
                    String trimmed = ((String) rawDuration).trim();
                    if (!trimmed.isEmpty()) {
                        try {
                            oldDurationMs = Long.parseLong(trimmed);
                            submitJson.put("duration", targetMs);
                            durationRewritten = true;
                        } catch (NumberFormatException ignored) {
                            // Non-numeric string (or empty string in timed mode): keep verbatim.
                        }
                    }
                }
            }

            int rewrittenTimes = 0;
            if (wordCount > 0) {
                long spanMs = Math.max(0L, targetMs);
                long baseStart = nowMs - spanMs;
                double gap = wordCount > 1 ? ((double) spanMs) / (wordCount - 1) : 0.0;
                long prev = Long.MIN_VALUE;
                for (int i = 0; i < wordCount; i++) {
                    JSONObject item = wordInfos.optJSONObject(i);
                    if (item == null || !item.has("answerTime")) continue;
                    long t = Math.round(baseStart + gap * i);
                    if (gap > 40.0) {
                        double jitterUnit = random == null ? 0.5 : random.nextDouble();
                        long jitter = (long) Math.floor(
                                (jitterUnit - 0.5) * Math.min(gap * 0.3, 200.0));
                        t += jitter;
                    }
                    if (t <= prev) t = prev + 1;
                    prev = t;
                    item.put("answerTime", t);
                    rewrittenTimes++;
                }
            }

            if (!durationRewritten && rewrittenTimes == 0) return null;

            String serialized = submitJson.toString();
            String fieldValue = doubleEncoded ? encode(serialized) : serialized;
            String wireValue = encode(fieldValue);

            rawParts.set(submitIndex, "submitJson=" + wireValue);
            decodedFields.set(submitIndex, new FormField("submitJson", fieldValue));

            StringBuilder joined = new StringBuilder(bodyText.length() + 32);
            for (int i = 0; i < rawParts.size(); i++) {
                if (i > 0) joined.append('&');
                joined.append(rawParts.get(i));
            }
            return new Result(joined.toString(), decodedFields, oldDurationMs,
                    durationRewritten ? targetMs : oldDurationMs, durationRewritten,
                    wordCount, rewrittenTimes, doubleEncoded);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONObject parseJson(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (!trimmed.startsWith("{")) return null;
        try {
            return new JSONObject(trimmed);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String decode(String value) throws Exception {
        return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
    }
}
