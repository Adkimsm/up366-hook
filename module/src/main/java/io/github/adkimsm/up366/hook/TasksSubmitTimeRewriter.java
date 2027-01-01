package io.github.adkimsm.up366.hook;

import org.json.JSONObject;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java OkHttp body rewriter for {@code tasksJson} submission endpoints
 * ({@code task/score/submit}, {@code task/score/gzip/submit}, {@code task/score/submit/v2}).
 * Rewrites {@code seconds} and shifts {@code studyDate} accordingly, while cryptographically
 * verifying the {@code ut} MD5 signature salt before mutating signed payloads (fail-open via
 * {@link Status#SALT_UNVERIFIED} when no candidate salt matches).
 */
final class TasksSubmitTimeRewriter {
    static final int MAX_SECONDS = 86_400;

    static final String[] DEFAULT_SALTS = {
            "submitTaskToken-pc-987654",
            "submitTaskToken-android-987654",
            "submitTaskToken-mobile-987654"
    };

    private static final Pattern SECONDS_PATTERN = Pattern.compile("\"seconds\"\\s*:\\s*(\\d+)");
    private static final Pattern STUDY_DATE_PATTERN = Pattern.compile("\"studyDate\"\\s*:\\s*(\\d+)");
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    enum Status {
        REWRITTEN,
        SKIPPED,
        SALT_UNVERIFIED
    }

    static final class FormField {
        final String name;
        final String value;

        FormField(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    static final class Result {
        final Status status;
        final String rewrittenBody;
        final List<FormField> formFields;
        final boolean isJsonBody;
        final long oldSeconds;
        final long newSeconds;
        final long studyDateDeltaMs;
        final boolean utRecomputed;

        Result(Status status, String rewrittenBody, List<FormField> formFields,
               boolean isJsonBody, long oldSeconds, long newSeconds,
               long studyDateDeltaMs, boolean utRecomputed) {
            this.status = status;
            this.rewrittenBody = rewrittenBody;
            this.formFields = formFields == null || formFields.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(formFields);
            this.isJsonBody = isJsonBody;
            this.oldSeconds = oldSeconds;
            this.newSeconds = newSeconds;
            this.studyDateDeltaMs = studyDateDeltaMs;
            this.utRecomputed = utRecomputed;
        }

        static Result skipped(boolean isJsonBody) {
            return new Result(Status.SKIPPED, null, Collections.emptyList(),
                    isJsonBody, -1L, -1L, 0L, false);
        }

        static Result saltUnverified(boolean isJsonBody) {
            return new Result(Status.SALT_UNVERIFIED, null, Collections.emptyList(),
                    isJsonBody, -1L, -1L, 0L, false);
        }
    }

    private static final class RewrittenTasksJson {
        final String text;
        final long oldSeconds;
        final long newSeconds;
        final long studyDateDeltaMs;

        RewrittenTasksJson(String text, long oldSeconds, long newSeconds, long studyDateDeltaMs) {
            this.text = text;
            this.oldSeconds = oldSeconds;
            this.newSeconds = newSeconds;
            this.studyDateDeltaMs = studyDateDeltaMs;
        }
    }

    private TasksSubmitTimeRewriter() {}

    /** Matches task score submission endpoints (case-insensitive). */
    static boolean isTargetUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.contains("task/score/submit/v2")
                || lower.contains("task/score/gzip/submit")
                || lower.contains("task/score/submit");
    }

    /**
     * Computes the 64-hex-character {@code ut} signature:
     * {@code r = md5(timestampMs)}, {@code i = md5(tasksJsonRaw)}, {@code n = md5(i + salt + r)},
     * returning {@code r[0..10) + n + r[10..32)}.
     */
    static String calculateUt(String tasksJsonRaw, String salt, long timestampMs) {
        String r = md5Hex(String.valueOf(timestampMs));
        String i = md5Hex(tasksJsonRaw);
        String n = md5Hex(i + (salt == null ? "" : salt) + r);
        return r.substring(0, 10) + n + r.substring(10);
    }

    /**
     * Verifies {@code existingUt} against {@code candidateSalts} using the embedded {@code r}
     * nonce and returns the first matching salt, or {@code null} if none matches.
     */
    static String verifySalt(String tasksJsonRaw, String existingUt, String[] candidateSalts) {
        if (existingUt == null || existingUt.length() != 64
                || tasksJsonRaw == null || candidateSalts == null) {
            return null;
        }
        String r = existingUt.substring(0, 10) + existingUt.substring(42, 64);
        String expectedN = existingUt.substring(10, 42);
        String i = md5Hex(tasksJsonRaw);
        for (String salt : candidateSalts) {
            if (salt == null) continue;
            if (md5Hex(i + salt + r).equalsIgnoreCase(expectedN)) {
                return salt;
            }
        }
        return null;
    }

    static Result rewrite(String bodyText, String contentType, int targetSeconds, long nowMs) {
        return rewrite(bodyText, contentType, targetSeconds, nowMs, DEFAULT_SALTS);
    }

    static Result rewrite(String bodyText, String contentType, int targetSeconds,
                          long nowMs, String[] candidateSalts) {
        if (targetSeconds <= 0 || bodyText == null || bodyText.isEmpty()) {
            return Result.skipped(false);
        }
        int clampedTargetSeconds = Math.max(1, Math.min(MAX_SECONDS, targetSeconds));
        String lowerContentType = contentType == null ? "" : contentType.toLowerCase(Locale.US);

        if (lowerContentType.contains("application/json") || bodyText.trim().startsWith("{")) {
            return rewriteJsonBody(bodyText, clampedTargetSeconds, nowMs, candidateSalts);
        }
        if (lowerContentType.contains("application/x-www-form-urlencoded")
                || bodyText.contains("tasksJson=")) {
            return rewriteFormBody(bodyText, clampedTargetSeconds, nowMs, candidateSalts);
        }
        return Result.skipped(false);
    }

    private static Result rewriteJsonBody(String bodyText, int targetSeconds,
                                          long nowMs, String[] candidateSalts) {
        try {
            String trimmed = bodyText.trim();
            if (!trimmed.startsWith("{")) {
                return Result.skipped(true);
            }
            JSONObject obj = new JSONObject(trimmed);
            String tasksJsonField = optNonNullString(obj, "tasksJson");
            if (tasksJsonField.isEmpty()) {
                return Result.skipped(true);
            }
            String existingUt = optNonNullString(obj, "ut");

            boolean urlEncoded = false;
            String decodedTasksJson = tasksJsonField;
            if (!looksLikeJsonContainer(tasksJsonField)) {
                String candidateDecoded = safeDecode(tasksJsonField);
                if (looksLikeJsonContainer(candidateDecoded)) {
                    urlEncoded = true;
                    decodedTasksJson = candidateDecoded;
                }
            }

            String verifiedSalt = null;
            boolean hashEncodedField = true;
            if (!existingUt.isEmpty()) {
                verifiedSalt = verifySalt(tasksJsonField, existingUt, candidateSalts);
                if (verifiedSalt != null) {
                    hashEncodedField = true;
                } else if (urlEncoded) {
                    verifiedSalt = verifySalt(decodedTasksJson, existingUt, candidateSalts);
                    if (verifiedSalt != null) {
                        hashEncodedField = false;
                    }
                }
                if (verifiedSalt == null) {
                    return Result.saltUnverified(true);
                }
            }

            RewrittenTasksJson rewritten = rewriteTasksJsonContent(decodedTasksJson, targetSeconds);
            if (rewritten == null) {
                return Result.skipped(true);
            }

            String finalFieldValue = urlEncoded ? encode(rewritten.text) : rewritten.text;
            obj.put("tasksJson", finalFieldValue);

            boolean utRecomputed = false;
            if (verifiedSalt != null) {
                String utInput = (urlEncoded && !hashEncodedField) ? rewritten.text : finalFieldValue;
                obj.put("ut", calculateUt(utInput, verifiedSalt, nowMs));
                utRecomputed = true;
            }

            return new Result(Status.REWRITTEN, obj.toString(), Collections.emptyList(),
                    true, rewritten.oldSeconds, rewritten.newSeconds,
                    rewritten.studyDateDeltaMs, utRecomputed);
        } catch (Throwable ignored) {
            return Result.skipped(true);
        }
    }

    private static Result rewriteFormBody(String bodyText, int targetSeconds,
                                          long nowMs, String[] candidateSalts) {
        try {
            String[] pairs = bodyText.split("&", -1);
            List<String> rawParts = new ArrayList<>(pairs.length);
            List<FormField> decodedFields = new ArrayList<>(pairs.length);
            int tasksJsonIndex = -1;
            int utIndex = -1;
            String tasksJsonDecoded = null;
            String tasksJsonRawWire = null;
            String existingUt = "";

            for (String pair : pairs) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
                String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
                String key = safeDecode(rawKey);
                String val = safeDecode(rawVal);
                if ("tasksJson".equals(key) && tasksJsonIndex < 0) {
                    tasksJsonIndex = rawParts.size();
                    tasksJsonDecoded = val;
                    tasksJsonRawWire = rawVal;
                } else if ("ut".equals(key) && utIndex < 0) {
                    utIndex = rawParts.size();
                    existingUt = val;
                }
                rawParts.add(pair);
                decodedFields.add(new FormField(key, val));
            }

            if (tasksJsonIndex < 0 || tasksJsonDecoded == null || tasksJsonDecoded.isEmpty()) {
                return Result.skipped(false);
            }

            boolean doubleEncoded = false;
            String workingTasksJson = tasksJsonDecoded;
            if (!looksLikeJsonContainer(tasksJsonDecoded)) {
                String secondDecode = safeDecode(tasksJsonDecoded);
                if (looksLikeJsonContainer(secondDecode)) {
                    doubleEncoded = true;
                    workingTasksJson = secondDecode;
                }
            }

            String verifiedSalt = null;
            // 0 = hash tasksJsonDecoded (standard), 1 = hash workingTasksJson (inner JSON), 2 = hash wire-encoded
            int hashMode = 0;
            if (!existingUt.isEmpty()) {
                verifiedSalt = verifySalt(tasksJsonDecoded, existingUt, candidateSalts);
                if (verifiedSalt != null) {
                    hashMode = 0;
                } else if (doubleEncoded) {
                    verifiedSalt = verifySalt(workingTasksJson, existingUt, candidateSalts);
                    if (verifiedSalt != null) {
                        hashMode = 1;
                    }
                }
                if (verifiedSalt == null && tasksJsonRawWire != null
                        && !tasksJsonRawWire.equals(tasksJsonDecoded)) {
                    verifiedSalt = verifySalt(tasksJsonRawWire, existingUt, candidateSalts);
                    if (verifiedSalt != null) {
                        hashMode = 2;
                    }
                }
                if (verifiedSalt == null) {
                    return Result.saltUnverified(false);
                }
            }

            RewrittenTasksJson rewritten = rewriteTasksJsonContent(workingTasksJson, targetSeconds);
            if (rewritten == null) {
                return Result.skipped(false);
            }

            String fieldValue = doubleEncoded ? encode(rewritten.text) : rewritten.text;
            String wireValue = encode(fieldValue);
            rawParts.set(tasksJsonIndex, "tasksJson=" + wireValue);
            decodedFields.set(tasksJsonIndex, new FormField("tasksJson", fieldValue));

            boolean utRecomputed = false;
            if (verifiedSalt != null && utIndex >= 0) {
                String utInput;
                if (hashMode == 1) {
                    utInput = rewritten.text;
                } else if (hashMode == 2) {
                    utInput = wireValue;
                } else {
                    utInput = fieldValue;
                }
                String newUt = calculateUt(utInput, verifiedSalt, nowMs);
                rawParts.set(utIndex, "ut=" + encode(newUt));
                decodedFields.set(utIndex, new FormField("ut", newUt));
                utRecomputed = true;
            }

            StringBuilder joined = new StringBuilder(bodyText.length() + 32);
            for (int i = 0; i < rawParts.size(); i++) {
                if (i > 0) joined.append('&');
                joined.append(rawParts.get(i));
            }

            return new Result(Status.REWRITTEN, joined.toString(), decodedFields,
                    false, rewritten.oldSeconds, rewritten.newSeconds,
                    rewritten.studyDateDeltaMs, utRecomputed);
        } catch (Throwable ignored) {
            return Result.skipped(false);
        }
    }

    private static RewrittenTasksJson rewriteTasksJsonContent(String tasksJson, int targetSeconds) {
        if (tasksJson == null || tasksJson.isEmpty()) return null;
        Matcher secondsMatcher = SECONDS_PATTERN.matcher(tasksJson);
        if (!secondsMatcher.find()) return null;

        long originalSeconds;
        try {
            originalSeconds = Long.parseLong(secondsMatcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }

        String rewritten = secondsMatcher.replaceAll("\"seconds\":" + targetSeconds);

        long candidateDeltaMs = (targetSeconds - originalSeconds) * 1000L;
        long appliedDeltaMs = 0L;
        Matcher studyDateMatcher = STUDY_DATE_PATTERN.matcher(rewritten);
        if (studyDateMatcher.find()) {
            try {
                long originalStudyDate = Long.parseLong(studyDateMatcher.group(1));
                long shiftedStudyDate = originalStudyDate + candidateDeltaMs;
                if (shiftedStudyDate > 0L) {
                    StringBuffer sb = new StringBuffer(rewritten.length() + 16);
                    studyDateMatcher.appendReplacement(sb, "\"studyDate\":" + shiftedStudyDate);
                    studyDateMatcher.appendTail(sb);
                    rewritten = sb.toString();
                    appliedDeltaMs = candidateDeltaMs;
                }
            } catch (NumberFormatException ignored) {
                // Leave studyDate untouched if unparseable.
            }
        }

        return new RewrittenTasksJson(rewritten, originalSeconds, targetSeconds, appliedDeltaMs);
    }

    private static boolean looksLikeJsonContainer(String text) {
        if (text == null) return false;
        String trimmed = text.trim();
        return trimmed.startsWith("[") || trimmed.startsWith("{");
    }

    private static String optNonNullString(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return "";
        Object val = obj.opt(key);
        return val instanceof String ? (String) val : "";
    }

    private static String safeDecode(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (Throwable ignored) {
            return value;
        }
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
    }

    private static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            char[] chars = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int b = digest[i] & 0xFF;
                chars[i * 2] = HEX_DIGITS[b >>> 4];
                chars[i * 2 + 1] = HEX_DIGITS[b & 0x0F];
            }
            return new String(chars);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 algorithm unavailable", e);
        }
    }
}
