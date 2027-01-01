package io.github.adkimsm.up366.hook;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class WordPkSubmitRewriterTest {

    @Test
    public void matchesRegularPkPracticeAndWordKingSubmit() {
        assertTrue(WordPkSubmitRewriter.isTargetUrl(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit"));
        assertTrue(WordPkSubmitRewriter.isTargetUrl(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit/practice"));
        assertTrue(WordPkSubmitRewriter.isTargetUrl(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/word-king/submit"));
        assertEquals("word_king", WordPkSubmitRewriter.kindOf(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/word-king/submit"));
        assertEquals("word_pk_practice", WordPkSubmitRewriter.kindOf(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit/practice"));
        assertEquals("word_pk", WordPkSubmitRewriter.kindOf(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit"));

        assertFalse(WordPkSubmitRewriter.isTargetUrl(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/start"));
        assertFalse(WordPkSubmitRewriter.isTargetUrl(null));
    }

    @Test
    public void rewritesWrongWordPracticePkSubmitBody() throws Exception {
        JSONObject submitJson = new JSONObject()
                .put("duration", 11064)
                .put("score", 50)
                .put("totalNum", 50)
                .put("rightNum", 50)
                .put("wordInfos", new JSONArray()
                        .put(new JSONObject().put("entryId", 3821).put("en", "lab/laboratory")
                                .put("answerStatus", 1).put("answerTime", 1798804119189L))
                        .put(new JSONObject().put("entryId", 351).put("en", "authority")
                                .put("answerStatus", 1).put("answerTime", 1798804137269L)));
        String body = "practiceId=E709839680488854B7C4B758C38BC6CB&submitJson="
                + URLEncoder.encode(submitJson.toString(), StandardCharsets.UTF_8.name());

        long now = 1_750_000_000_000L;
        WordPkSubmitRewriter.Result result =
                WordPkSubmitRewriter.rewriteFormBody(body, 90, now, new Random(5));

        assertNotNull(result);
        assertTrue(result.durationRewritten);
        assertEquals(11064L, result.oldDurationMs);
        assertEquals(90_000L, result.newDurationMs);
        assertEquals(2, result.rewrittenTimes);
        assertTrue(result.rewrittenBody.startsWith("practiceId=E709839680488854B7C4B758C38BC6CB&submitJson="));
        JSONObject parsed = new JSONObject(result.fields.get(1).value);
        assertEquals(90_000L, parsed.getLong("duration"));
        assertEquals(50, parsed.getInt("rightNum"));
        JSONArray infos = parsed.getJSONArray("wordInfos");
        assertTrue(infos.getJSONObject(0).getLong("answerTime") < infos.getJSONObject(1).getLong("answerTime"));
    }

    @Test
    public void rewritesScoringDurationAndMonotonicWordAnswerTimes() throws Exception {
        JSONObject submitJson = new JSONObject()
                .put("totalNum", 3)
                .put("rightNum", 3)
                .put("score", 3)
                .put("duration", 1200)
                .put("wordInfos", new JSONArray()
                        .put(new JSONObject().put("en", "apple").put("answerStatus", 1).put("answerTime", 100L))
                        .put(new JSONObject().put("en", "banana").put("answerStatus", 1).put("answerTime", 200L))
                        .put(new JSONObject().put("en", "cherry").put("answerStatus", 1).put("answerTime", 300L)));
        String body = "courseId=8888066&submitJson="
                + URLEncoder.encode(submitJson.toString(), StandardCharsets.UTF_8.name())
                + "&roleName=Red&score=3";

        long now = 1_750_000_000_000L;
        WordPkSubmitRewriter.Result result =
                WordPkSubmitRewriter.rewriteFormBody(body, 60, now, new Random(7));

        assertNotNull(result);
        assertTrue(result.durationRewritten);
        assertFalse(result.doubleEncoded);
        assertEquals(1200L, result.oldDurationMs);
        assertEquals(60_000L, result.newDurationMs);
        assertEquals(3, result.wordCount);
        assertEquals(3, result.rewrittenTimes);
        assertTrue(result.rewrittenBody.startsWith("courseId=8888066&submitJson="));
        assertTrue(result.rewrittenBody.endsWith("&roleName=Red&score=3"));

        String decodedJson = result.fields.get(1).value;
        JSONObject parsed = new JSONObject(decodedJson);
        assertEquals(60_000L, parsed.getLong("duration"));
        assertEquals(3, parsed.getInt("score"));
        JSONArray infos = parsed.getJSONArray("wordInfos");
        long t0 = infos.getJSONObject(0).getLong("answerTime");
        long t1 = infos.getJSONObject(1).getLong("answerTime");
        long t2 = infos.getJSONObject(2).getLong("answerTime");
        assertTrue("t0 < t1 < t2", t0 < t1 && t1 < t2);
        assertTrue("timeline starts near now - 60s", Math.abs(t0 - (now - 60_000L)) < 500L);
        assertTrue("timeline ends near now", Math.abs(t2 - now) < 500L);
    }

    @Test
    public void preservesEmptyStringDurationInTimedModeWhileRewritingAnswerTimes() throws Exception {
        JSONObject submitJson = new JSONObject()
                .put("totalNum", 2)
                .put("rightNum", 2)
                .put("duration", "")
                .put("wordInfos", new JSONArray()
                        .put(new JSONObject().put("en", "cat").put("answerTime", 10L))
                        .put(new JSONObject().put("en", "dog").put("answerTime", 20L)));
        String body = "courseId=1&submitJson="
                + URLEncoder.encode(submitJson.toString(), StandardCharsets.UTF_8.name());

        WordPkSubmitRewriter.Result result =
                WordPkSubmitRewriter.rewriteFormBody(body, 0, 1_750_000_000_000L, new Random(1));

        assertNotNull(result);
        assertFalse("Empty timed-mode duration must stay empty string", result.durationRewritten);
        assertEquals(2, result.rewrittenTimes);
        JSONObject parsed = new JSONObject(result.fields.get(1).value);
        assertEquals("", parsed.getString("duration"));
        assertTrue(parsed.getJSONArray("wordInfos").getJSONObject(0).getLong("answerTime") > 1_700_000_000_000L);
    }

    @Test
    public void supportsDoubleEncodedSubmitJsonAndPreservesDoubleEncoding() throws Exception {
        JSONObject submitJson = new JSONObject()
                .put("duration", 900)
                .put("wordInfos", new JSONArray()
                        .put(new JSONObject().put("en", "one").put("answerTime", 1L)));
        String once = URLEncoder.encode(submitJson.toString(), StandardCharsets.UTF_8.name());
        String twice = URLEncoder.encode(once, StandardCharsets.UTF_8.name());
        String body = "submitJson=" + twice;

        WordPkSubmitRewriter.Result result =
                WordPkSubmitRewriter.rewriteFormBody(body, 45, 1_750_000_000_000L, new Random(2));

        assertNotNull(result);
        assertTrue(result.doubleEncoded);
        assertEquals(45_000L, result.newDurationMs);
        String decodedOnce = URLDecoder.decode(result.fields.get(0).value, StandardCharsets.UTF_8.name());
        assertEquals(45_000L, new JSONObject(decodedOnce).getLong("duration"));
    }

    @Test
    public void autoComputesReasonableSecondsPerWordAndFailsOpenOnInvalidInput() {
        int auto = WordPkSubmitRewriter.computeTargetSeconds(0, 20, new Random(0));
        assertTrue("20 words should be between 50s and 80s", auto >= 50 && auto <= 80);
        assertEquals(10, WordPkSubmitRewriter.computeTargetSeconds(0, 1, new Random(0)));
        assertEquals(30, WordPkSubmitRewriter.computeTargetSeconds(0, 0, new Random(0)));

        assertNull(WordPkSubmitRewriter.rewriteFormBody("", 60, 1_750_000_000_000L, new Random(0)));
        assertNull(WordPkSubmitRewriter.rewriteFormBody("courseId=1", 60, 1_750_000_000_000L, new Random(0)));
        assertNull(WordPkSubmitRewriter.rewriteFormBody("submitJson=not-json", 60, 1_750_000_000_000L, new Random(0)));
    }
}
