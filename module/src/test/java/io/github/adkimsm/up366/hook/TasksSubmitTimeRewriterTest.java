package io.github.adkimsm.up366.hook;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class TasksSubmitTimeRewriterTest {

    @Test
    public void matchesTargetSubmitUrlsCaseInsensitively() {
        assertTrue(TasksSubmitTimeRewriter.isTargetUrl(
                "https://api.up366.cn/api/task/score/submit"));
        assertTrue(TasksSubmitTimeRewriter.isTargetUrl(
                "https://api.up366.cn/api/task/score/gzip/submit?foo=1"));
        assertTrue(TasksSubmitTimeRewriter.isTargetUrl(
                "https://api.up366.cn/api/TASK/SCORE/SUBMIT/V2"));

        assertFalse(TasksSubmitTimeRewriter.isTargetUrl(
                "https://api.up366.cn/api/task/score/list"));
        assertFalse(TasksSubmitTimeRewriter.isTargetUrl(
                "https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit"));
        assertFalse(TasksSubmitTimeRewriter.isTargetUrl(""));
        assertFalse(TasksSubmitTimeRewriter.isTargetUrl(null));
    }

    @Test
    public void calculateUtAndVerifySaltRoundTripAndDetectMismatch() {
        String tasksJson = "[{\"taskId\":\"101\",\"seconds\":12,\"studyDate\":1750000000000}]";
        long ts = 1_750_000_123_456L;

        for (String salt : TasksSubmitTimeRewriter.DEFAULT_SALTS) {
            String ut = TasksSubmitTimeRewriter.calculateUt(tasksJson, salt, ts);
            assertEquals(64, ut.length());
            assertTrue(ut.matches("[0-9a-f]{64}"));
            assertEquals(salt, TasksSubmitTimeRewriter.verifySalt(
                    tasksJson, ut, TasksSubmitTimeRewriter.DEFAULT_SALTS));
        }

        String pcUt = TasksSubmitTimeRewriter.calculateUt(
                tasksJson, TasksSubmitTimeRewriter.DEFAULT_SALTS[0], ts);
        assertNull(TasksSubmitTimeRewriter.verifySalt(
                tasksJson + " ", pcUt, TasksSubmitTimeRewriter.DEFAULT_SALTS));
        assertNull(TasksSubmitTimeRewriter.verifySalt(
                tasksJson, pcUt, new String[]{"other-salt"}));
        assertNull(TasksSubmitTimeRewriter.verifySalt(
                tasksJson, pcUt.substring(0, 63), TasksSubmitTimeRewriter.DEFAULT_SALTS));
        assertNull(TasksSubmitTimeRewriter.verifySalt(
                null, pcUt, TasksSubmitTimeRewriter.DEFAULT_SALTS));
        assertNull(TasksSubmitTimeRewriter.verifySalt(
                tasksJson, null, TasksSubmitTimeRewriter.DEFAULT_SALTS));
        assertNull(TasksSubmitTimeRewriter.verifySalt(
                tasksJson, pcUt, null));
    }

    @Test
    public void rewritesFormBodySecondsStudyDateUtAndPreservesUntouchedFields() throws Exception {
        String tasksJson = "[{\"taskId\":\"t1\",\"seconds\":15,\"studyDate\":1750000000000,"
                + "\"details\":[{\"seconds\":15,\"score\":100}]}]";
        String salt = TasksSubmitTimeRewriter.DEFAULT_SALTS[1];
        String originalUt = TasksSubmitTimeRewriter.calculateUt(tasksJson, salt, 1_750_000_001_000L);
        String body = "token=abc123&tasksJson="
                + URLEncoder.encode(tasksJson, StandardCharsets.UTF_8.name())
                + "&ut=" + originalUt
                + "&extraFlag=keepMe";

        long nowMs = 1_750_000_200_000L;
        TasksSubmitTimeRewriter.Result result = TasksSubmitTimeRewriter.rewrite(
                body, "application/x-www-form-urlencoded", 180, nowMs);

        assertEquals(TasksSubmitTimeRewriter.Status.REWRITTEN, result.status);
        assertFalse(result.isJsonBody);
        assertNotNull(result.rewrittenBody);
        assertTrue(result.utRecomputed);
        assertEquals(15L, result.oldSeconds);
        assertEquals(180L, result.newSeconds);
        assertEquals(165_000L, result.studyDateDeltaMs);
        assertEquals(4, result.formFields.size());
        assertEquals("token", result.formFields.get(0).name);
        assertEquals("abc123", result.formFields.get(0).value);
        assertEquals("extraFlag", result.formFields.get(3).name);
        assertEquals("keepMe", result.formFields.get(3).value);
        assertTrue(result.rewrittenBody.startsWith("token=abc123&tasksJson="));
        assertTrue(result.rewrittenBody.endsWith("&extraFlag=keepMe"));

        String newTasksJson = result.formFields.get(1).value;
        String newUt = result.formFields.get(2).value;
        assertEquals(salt, TasksSubmitTimeRewriter.verifySalt(
                newTasksJson, newUt, TasksSubmitTimeRewriter.DEFAULT_SALTS));
        assertEquals(TasksSubmitTimeRewriter.calculateUt(newTasksJson, salt, nowMs), newUt);

        JSONArray parsed = new JSONArray(newTasksJson);
        JSONObject first = parsed.getJSONObject(0);
        assertEquals(180, first.getInt("seconds"));
        assertEquals(1_750_000_165_000L, first.getLong("studyDate"));
        assertEquals(180, first.getJSONArray("details").getJSONObject(0).getInt("seconds"));
        assertEquals(100, first.getJSONArray("details").getJSONObject(0).getInt("score"));
    }

    @Test
    public void rewritesJsonBodySecondsStudyDateUtAndPreservesTopLevelKeys() throws Exception {
        String tasksJson = "[{\"taskId\":\"t2\",\"seconds\":20,\"studyDate\":1750000500000}]";
        String salt = TasksSubmitTimeRewriter.DEFAULT_SALTS[0];
        String originalUt = TasksSubmitTimeRewriter.calculateUt(tasksJson, salt, 1_750_000_510_000L);
        JSONObject request = new JSONObject()
                .put("submitType", 2)
                .put("device", "android")
                .put("tasksJson", tasksJson)
                .put("ut", originalUt);

        long nowMs = 1_750_000_600_000L;
        TasksSubmitTimeRewriter.Result result = TasksSubmitTimeRewriter.rewrite(
                request.toString(), "application/json; charset=utf-8", 300, nowMs);

        assertEquals(TasksSubmitTimeRewriter.Status.REWRITTEN, result.status);
        assertTrue(result.isJsonBody);
        assertTrue(result.formFields.isEmpty());
        assertNotNull(result.rewrittenBody);
        assertTrue(result.utRecomputed);
        assertEquals(20L, result.oldSeconds);
        assertEquals(300L, result.newSeconds);
        assertEquals(280_000L, result.studyDateDeltaMs);

        JSONObject rewrittenObj = new JSONObject(result.rewrittenBody);
        assertEquals(2, rewrittenObj.getInt("submitType"));
        assertEquals("android", rewrittenObj.getString("device"));

        String newTasksJson = rewrittenObj.getString("tasksJson");
        String newUt = rewrittenObj.getString("ut");
        assertEquals(salt, TasksSubmitTimeRewriter.verifySalt(
                newTasksJson, newUt, TasksSubmitTimeRewriter.DEFAULT_SALTS));
        assertEquals(TasksSubmitTimeRewriter.calculateUt(newTasksJson, salt, nowMs), newUt);

        JSONObject task = new JSONArray(newTasksJson).getJSONObject(0);
        assertEquals(300, task.getInt("seconds"));
        assertEquals(1_750_000_780_000L, task.getLong("studyDate"));
    }

    @Test
    public void rewritesJsonBodyWithUrlEncodedTasksJsonHashingRawField() throws Exception {
        String rawTasksJson = "[{\"taskId\":\"t3\",\"seconds\":10,\"studyDate\":1750000100000}]";
        String encodedTasksJson = URLEncoder.encode(rawTasksJson, StandardCharsets.UTF_8.name())
                .replace("+", "%20");
        String salt = TasksSubmitTimeRewriter.DEFAULT_SALTS[2];
        String originalUt = TasksSubmitTimeRewriter.calculateUt(
                encodedTasksJson, salt, 1_750_000_105_000L);
        JSONObject request = new JSONObject()
                .put("submitType", 1)
                .put("tasksJson", encodedTasksJson)
                .put("ut", originalUt);

        long nowMs = 1_750_000_250_000L;
        TasksSubmitTimeRewriter.Result result = TasksSubmitTimeRewriter.rewrite(
                request.toString(), "application/json", 90, nowMs);

        assertEquals(TasksSubmitTimeRewriter.Status.REWRITTEN, result.status);
        assertTrue(result.utRecomputed);
        JSONObject rewrittenObj = new JSONObject(result.rewrittenBody);
        String newEncodedTasksJson = rewrittenObj.getString("tasksJson");
        String newUt = rewrittenObj.getString("ut");
        assertTrue(newEncodedTasksJson.startsWith("%5B"));
        assertEquals(salt, TasksSubmitTimeRewriter.verifySalt(
                newEncodedTasksJson, newUt, TasksSubmitTimeRewriter.DEFAULT_SALTS));

        String decoded = URLDecoder.decode(newEncodedTasksJson, StandardCharsets.UTF_8.name());
        JSONObject task = new JSONArray(decoded).getJSONObject(0);
        assertEquals(90, task.getInt("seconds"));
        assertEquals(1_750_000_180_000L, task.getLong("studyDate"));
    }

    @Test
    public void failsOpenWithSaltUnverifiedWhenSaltUnknown() throws Exception {
        String tasksJson = "[{\"taskId\":\"t1\",\"seconds\":15,\"studyDate\":1750000000000}]";
        String unknownUt = TasksSubmitTimeRewriter.calculateUt(
                tasksJson, "unknown-server-salt-v99", 1_750_000_001_000L);

        String formBody = "tasksJson="
                + URLEncoder.encode(tasksJson, StandardCharsets.UTF_8.name())
                + "&ut=" + unknownUt;
        TasksSubmitTimeRewriter.Result formResult = TasksSubmitTimeRewriter.rewrite(
                formBody, "application/x-www-form-urlencoded", 120, 1_750_000_100_000L);
        assertEquals(TasksSubmitTimeRewriter.Status.SALT_UNVERIFIED, formResult.status);
        assertNull(formResult.rewrittenBody);
        assertTrue(formResult.formFields.isEmpty());
        assertFalse(formResult.utRecomputed);

        String jsonBody = new JSONObject()
                .put("tasksJson", tasksJson)
                .put("ut", unknownUt)
                .toString();
        TasksSubmitTimeRewriter.Result jsonResult = TasksSubmitTimeRewriter.rewrite(
                jsonBody, "application/json", 120, 1_750_000_100_000L);
        assertEquals(TasksSubmitTimeRewriter.Status.SALT_UNVERIFIED, jsonResult.status);
        assertNull(jsonResult.rewrittenBody);
        assertTrue(jsonResult.formFields.isEmpty());
        assertFalse(jsonResult.utRecomputed);
    }

    @Test
    public void skipsWhenMissingTasksJsonOrSecondsOrInvalidTarget() throws Exception {
        TasksSubmitTimeRewriter.Result missingTasksJson = TasksSubmitTimeRewriter.rewrite(
                "token=abc&foo=bar", "application/x-www-form-urlencoded", 120, 1_750_000_000_000L);
        assertEquals(TasksSubmitTimeRewriter.Status.SKIPPED, missingTasksJson.status);
        assertNull(missingTasksJson.rewrittenBody);

        String noSecondsTasksJson = "[{\"taskId\":\"t1\",\"score\":100}]";
        String jsonBody = new JSONObject().put("tasksJson", noSecondsTasksJson).toString();
        TasksSubmitTimeRewriter.Result missingSeconds = TasksSubmitTimeRewriter.rewrite(
                jsonBody, "application/json", 120, 1_750_000_000_000L);
        assertEquals(TasksSubmitTimeRewriter.Status.SKIPPED, missingSeconds.status);
        assertNull(missingSeconds.rewrittenBody);

        TasksSubmitTimeRewriter.Result nonPositiveTarget = TasksSubmitTimeRewriter.rewrite(
                "{\"tasksJson\":\"[{\\\"seconds\\\":10}]\"}",
                "application/json", 0, 1_750_000_000_000L);
        assertEquals(TasksSubmitTimeRewriter.Status.SKIPPED, nonPositiveTarget.status);
        assertNull(nonPositiveTarget.rewrittenBody);
    }

    @Test
    public void clampsTargetSecondsAndRewritesWithoutUt() throws Exception {
        String tasksJson = "[{\"taskId\":\"t4\",\"seconds\":5,\"studyDate\":1000}]";
        String jsonBody = new JSONObject().put("tasksJson", tasksJson).toString();

        TasksSubmitTimeRewriter.Result result = TasksSubmitTimeRewriter.rewrite(
                jsonBody, "application/json", 100_000, 1_750_000_000_000L);

        assertEquals(TasksSubmitTimeRewriter.Status.REWRITTEN, result.status);
        assertFalse(result.utRecomputed);
        assertEquals(5L, result.oldSeconds);
        assertEquals(86_400L, result.newSeconds);
        assertEquals((86_400L - 5L) * 1000L, result.studyDateDeltaMs);
    }
}
