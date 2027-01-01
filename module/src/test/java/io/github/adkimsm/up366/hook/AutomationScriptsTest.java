package io.github.adkimsm.up366.hook;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class AutomationScriptsTest {

    @Test
    public void fillScriptOnlyTargetsAnsweringSlides() {
        Map<String, String> answers = new LinkedHashMap<>();
        answers.put("Q1", "A");
        answers.put("Q2", "B,C");

        String script = AutomationScripts.fillScript(answers);

        assertTrue(script.contains("'Q1':'A'"));
        assertTrue(script.contains("'Q2':'B,C'"));
        assertTrue(script.contains(".swiper-slide"));
        assertTrue(script.contains("u3-opt-id"));
        assertFalse("The preview list must not be touched", script.contains("first-wrap"));
        assertFalse(script.contains("#first-wrap"));
    }

    @Test
    public void fillScriptSkipsIncompleteEntriesAndEscapesQuotes() {
        Map<String, String> answers = new LinkedHashMap<>();
        answers.put("", "A");
        answers.put("Q3", "");
        answers.put("Q'4", "A");

        String script = AutomationScripts.fillScript(answers);

        assertFalse(script.contains("'':"));
        assertFalse(script.contains("'Q3':"));
        assertTrue(script.contains("'Q\\'4':'A'"));
        assertTrue(script.contains("targetWrong=0"));
    }

    @Test
    public void fillScriptSupportsScoreControlAndExportsForJsdom() throws Exception {
        Map<String, String> answers = new LinkedHashMap<>();
        answers.put("Q1", "A");
        answers.put("Q2", "B");
        answers.put("Q3", "C");
        answers.put("Q4", "D");

        String scriptWrong2 = AutomationScripts.fillScript(answers, 2);
        assertTrue(scriptWrong2.contains("targetWrong=2"));
        assertTrue(scriptWrong2.contains("wrongPool"));

        java.nio.file.Path dir = java.nio.file.Paths.get("build/generated-test-scripts");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.write(dir.resolve("fill-wrong-2.js"),
                scriptWrong2.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dir.resolve("fill-wrong-0.js"),
                AutomationScripts.fillScript(answers, 0).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    public void withRateRewritesOnlyTheRateField() {
        assertEquals("{\"id\":\"a\",\"rate\":8.0}",
                AutomationScripts.withRate("{\"id\":\"a\",\"rate\":1}", "8.0"));
        assertEquals("{\"id\":\"a\",\"rate\":8.0}",
                AutomationScripts.withRate("{\"id\":\"a\"}", "8.0"));
        assertEquals("{\"id\":\"a\",\"rate\":8.0,\"x\":1}",
                AutomationScripts.withRate("{\"id\":\"a\",\"rate\":2,\"x\":1}", "8.0"));
        assertEquals("not-json", AutomationScripts.withRate("not-json", "8.0"));
    }

    @Test
    public void pageHooksCompressTimersAccelerateClockAndRestore() throws Exception {
        String dormant = AutomationScripts.dormantPageHooksScript();
        assertTrue(dormant.contains("active:false"));
        assertTrue(dormant.contains("if(!H.active)return H.dn.call(Date)"));
        assertTrue(dormant.contains("window.setTimeout"));
        assertTrue(dormant.contains("window.setInterval"));
        assertTrue(dormant.contains("Date.now"));
        assertTrue(dormant.contains("performance.now"));

        String hooks = AutomationScripts.pageHooksScript(SpeedProfile.of(2));
        assertTrue(hooks.contains("window.setTimeout"));
        assertTrue(hooks.contains("window.setInterval"));
        assertTrue(hooks.contains("Date.now"));
        assertTrue(hooks.contains("performance.now"));
        assertTrue(hooks.contains("timerCalls"));
        assertTrue(hooks.contains("clockCalls"));
        assertTrue(hooks.contains("timerMaxMs:60"));
        assertTrue(hooks.contains("speed:40"));
        assertTrue(hooks.contains("H.active=true"));

        String restore = AutomationScripts.pageHooksRestoreScript();
        assertTrue(restore.contains("H.active=false"));
        assertTrue(restore.contains("window.setTimeout=H.st"));
        assertTrue(restore.contains("window.setInterval=H.si"));
        assertTrue(restore.contains("Date.now=H.dn"));
        assertTrue(restore.contains("delete window.__up366_hooks"));

        assertTrue(AutomationScripts.pageHooksStatsScript().contains("clockCalls"));

        java.nio.file.Path dir = java.nio.file.Paths.get("build/generated-test-scripts");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.write(dir.resolve("automation-hooks-dormant.js"),
                dormant.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dir.resolve("automation-hooks-activate.js"),
                hooks.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dir.resolve("automation-hooks-restore.js"),
                restore.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    public void listeningQuestionPageUrlRequiresSiblingQuestionsDir() throws Exception {
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("up366-page-scope");
        try {
            java.nio.file.Path listenPage = tmp.resolve("flipbook/bookA/ch1/p1/1.html");
            java.nio.file.Files.createDirectories(listenPage.getParent().resolve("questions"));
            java.nio.file.Files.write(listenPage, "<html></html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));

            java.nio.file.Path pkPage = tmp.resolve("flipbook/0156577C1FC3EBED47B6F91F8CB978DD/study.html");
            java.nio.file.Files.createDirectories(pkPage.getParent());
            java.nio.file.Files.write(pkPage, "<html></html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));

            java.nio.file.Path vocabPage = tmp.resolve("resources/2127689808229695560/index.html");
            java.nio.file.Files.createDirectories(vocabPage.getParent());
            java.nio.file.Files.write(vocabPage, "<html></html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));

            assertTrue(AutomationScripts.isListeningQuestionPageUrl(listenPage.toUri().toString()));
            assertTrue(AutomationScripts.isListeningQuestionPageUrl(listenPage.toUri().toString() + "?t=1#/q1"));
            assertFalse(AutomationScripts.isListeningQuestionPageUrl(pkPage.toUri().toString() + "#/personalPk"));
            assertFalse(AutomationScripts.isListeningQuestionPageUrl(pkPage.toUri().toString() + "#/pking"));
            assertFalse(AutomationScripts.isListeningQuestionPageUrl(vocabPage.toUri().toString() + "?v=1#/personal-vocabulary"));
            assertFalse(AutomationScripts.isListeningQuestionPageUrl("https://regatta.up366.cn/index.html"));
            assertFalse(AutomationScripts.isListeningQuestionPageUrl(null));
            assertFalse(AutomationScripts.isListeningQuestionPageUrl(""));
        } finally {
            java.nio.file.Files.walk(tmp)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
        }
    }

    @Test
    public void forceStopUsesTheCapturedPrefixWhenSafe() {
        String script = AutomationScripts.forceStopScript("audio123", "window.onAudioStateChangeV1&&");

        assertTrue(script.contains("window.onAudioStateChangeV1&&onAudioStateChangeV1(payload)"));
        assertTrue(script.contains("via:'exact'"));
        assertTrue(script.contains("window.jsObj"));
        assertTrue(script.contains("window.jsChapterObj"));
        assertTrue(script.contains("window._android_js_obj_"));
        assertTrue(script.contains("window.onAudioStateChangeV1"));
        assertTrue(script.contains("\"state\":4"));
        assertTrue(script.contains("\"id\":\"audio123\""));
    }

    @Test
    public void unsafePrefixIsRejectedAndOnlyTheProbesRemain() {
        assertEquals("window.onAudioStateChangeV1&&onAudioStateChangeV1(payload)",
                AutomationScripts.exactCallExpression("window.onAudioStateChangeV1&&"));
        assertEquals(null, AutomationScripts.exactCallExpression("alert('x');window."));
        assertEquals(null, AutomationScripts.exactCallExpression("<script>"));
        assertFalse(AutomationScripts.forceStopScript("audio1", "x;alert(1)")
                .contains("alert(1)"));
    }

    @Test
    public void forceStopPayloadSanitisesTheAudioId() {
        assertEquals("{\"duration\":0,\"msg\":\"\",\"id\":\"audio7\",\"state\":4,\"isForce\":0}",
                AutomationScripts.forceStopPayload("audio\"7\\"));
    }

    @Test
    public void forceStopPayloadCarriesKnownDuration() {
        assertEquals("{\"duration\":31500,\"msg\":\"\",\"id\":\"audio7\",\"state\":4,\"isForce\":0}",
                AutomationScripts.forceStopPayload("audio7", 31_500L));
        assertEquals("{\"duration\":0,\"msg\":\"\",\"id\":\"audio7\",\"state\":4,\"isForce\":0}",
                AutomationScripts.forceStopPayload("audio7", -1L));
    }

    @Test
    public void submitScriptConfirmsThePopupBeforeClickingSubmit() {
        String script = AutomationScripts.submitScript(true);
        assertTrue(script.contains("u3compo-popup"));
        assertTrue(script.contains("u3-button:not(.u3-light-button)"));
        assertTrue(script.contains("offsetParent"));
        assertTrue(script.contains("sub.click()"));
        assertTrue(script.indexOf("confirmed") < script.indexOf("sub.click()"));
    }

    @Test
    public void submitScriptCanSkipClickingWhenAlreadySubmitted() {
        assertFalse(AutomationScripts.submitScript(false).contains("sub.click()"));
    }
}
