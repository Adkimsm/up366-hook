package io.github.adkimsm.up366.hook;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertTrue;

/** Verifies Word PK script generation and exports exact scripts for Node/JSDOM execution. */
public final class WordPkScriptsTest {

    @Test
    public void probeScriptDetectsChoiceSpellAndLobbyShell() {
        String probe = WordPkScripts.probeScript();
        assertTrue(probe.contains(".u3-pk-core"));
        assertTrue(probe.contains(".u3-spell"));
        assertTrue(probe.contains("#app.word"));
        assertTrue(probe.contains(".word-pk"));
        assertTrue(probe.contains(".u3-page-index"));
    }

    @Test
    public void startScriptCoversChoiceSpellSkipAnimAndSubmitFallback() {
        WordPkScripts.Options opts = new WordPkScripts.Options(true, 100, 0, true, 90);
        String start = WordPkScripts.startScript(opts);

        assertTrue(start.contains(WordPkScripts.CONTROLLER_KEY));
        assertTrue(start.contains(WordPkScripts.SKIP_STYLE_ID));
        assertTrue(start.contains("chineseAnswer"));
        assertTrue(start.contains("displayedMeaning"));
        assertTrue(start.contains("isPlus"));
        assertTrue(start.contains("showToastWrong"));
        assertTrue(start.contains("charList"));
        assertTrue(start.contains(".u3-spell__complex-content"));
        assertTrue(start.contains(".u3-spell__answer-right.is-clicked"));
        assertTrue(start.contains("wordsbtl/student/submit"));
        assertTrue(start.contains("word-king/submit"));
        assertTrue(start.contains("disguiseSeconds:90"));
    }

    @Test
    public void exportsScriptsForJsdomIntegrationTests() throws Exception {
        Path dir = Paths.get("build/generated-test-scripts");
        Files.createDirectories(dir);

        Files.write(dir.resolve("word-pk-probe.js"),
                WordPkScripts.probeScript().getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("word-pk-start-100.js"),
                WordPkScripts.startScript(new WordPkScripts.Options(true, 100, 0, true, 60))
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("word-pk-start-0.js"),
                WordPkScripts.startScript(new WordPkScripts.Options(true, 0, 0, false, 0))
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("word-pk-status.js"),
                WordPkScripts.statusScript().getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("word-pk-stop.js"),
                WordPkScripts.stopScript().getBytes(StandardCharsets.UTF_8));
    }
}
