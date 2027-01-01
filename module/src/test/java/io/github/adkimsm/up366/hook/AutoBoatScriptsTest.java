package io.github.adkimsm.up366.hook;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertTrue;

/** Verifies AutoBoat script generation (v1 + v2 protocols) and exports scripts for Node/JSDOM. */
public final class AutoBoatScriptsTest {

    @Test
    public void probeScriptDetectsCocosSceneV1AndV2AnswerAreaAndCanvas() {
        String probe = AutoBoatScripts.probeScript();
        assertTrue(probe.contains("window.cc"));
        assertTrue(probe.contains("getScene"));
        assertTrue(probe.contains("getComponentsInChildren"));
        assertTrue(probe.contains("_answerIndex"));
        assertTrue(probe.contains("_question"));
        assertTrue(probe.contains("onSelect"));
        assertTrue(probe.contains("GameCanvas"));
        assertTrue(probe.contains(AutoBoatScripts.CONTROLLER_KEY));
    }

    @Test
    public void startProvideUpdateStatusAndStopScriptsCoverBothProtocols() {
        AutoBoatScripts.Options opts = new AutoBoatScripts.Options(true, 100, 120, 240);
        String start = AutoBoatScripts.startScript(opts);
        assertTrue(start.contains(AutoBoatScripts.CONTROLLER_KEY));
        assertTrue(start.contains("bgTweenDuration"));
        assertTrue(start.contains("__u366_bg"));
        assertTrue(start.contains("nextClickAnimDuration"));
        assertTrue(start.contains("__u366_next"));
        assertTrue(start.contains("clickAnimDuration"));
        assertTrue(start.contains("__u366_click"));
        assertTrue(start.contains("canAnswer"));
        assertTrue(start.contains("cannot_answer"));
        assertTrue(start.contains("onSelect"));
        assertTrue(start.contains("onNext"));
        assertTrue(start.contains("tickV2"));
        assertTrue(start.contains("_selectedIndex"));
        assertTrue(start.contains("pendingLookup"));
        assertTrue(start.contains("_wordMeaning"));
        assertTrue(start.contains("lastWrong"));
        assertTrue(start.contains("splitCnTokens"));
        assertTrue(start.contains("provideAnswer"));
        assertTrue(start.contains("answerDelayMs:120"));
        assertTrue(start.contains("nextDelayMs:240"));

        String provide = AutoBoatScripts.provideAnswerScript("Q1|100", 0, "ed_db", 2040, 0);
        assertTrue(provide.contains("c.provideAnswer(\"Q1|100\",0,\"ed_db\",2040,0)"));

        String update = AutoBoatScripts.updateScript(new AutoBoatScripts.Options(false, 80, 50, 60));
        assertTrue(update.contains(AutoBoatScripts.CONTROLLER_KEY));
        assertTrue(update.contains("skipAnim:false"));
        assertTrue(update.contains("accuracy:80"));

        String status = AutoBoatScripts.statusScript();
        assertTrue(status.contains(AutoBoatScripts.CONTROLLER_KEY));
        assertTrue(status.contains("c.status"));

        String stop = AutoBoatScripts.stopScript();
        assertTrue(stop.contains(AutoBoatScripts.CONTROLLER_KEY));
        assertTrue(stop.contains("c.stop"));
    }

    @Test
    public void exportsScriptsForJsdomIntegrationTests() throws Exception {
        Path dir = Paths.get("build/generated-test-scripts");
        Files.createDirectories(dir);

        Files.write(dir.resolve("auto-boat-probe.js"),
                AutoBoatScripts.probeScript().getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("auto-boat-start-100.js"),
                AutoBoatScripts.startScript(new AutoBoatScripts.Options(true, 100, 0, 0))
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("auto-boat-start-0.js"),
                AutoBoatScripts.startScript(new AutoBoatScripts.Options(true, 0, 0, 0))
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("auto-boat-status.js"),
                AutoBoatScripts.statusScript().getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("auto-boat-stop.js"),
                AutoBoatScripts.stopScript().getBytes(StandardCharsets.UTF_8));
    }
}
