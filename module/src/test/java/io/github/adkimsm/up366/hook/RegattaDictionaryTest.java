package io.github.adkimsm.up366.hook;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Unit tests for pure dictionary normalization, variant generation, and Chinese option scoring. */
public final class RegattaDictionaryTest {

    @Test
    public void matchesRealRegattaExamples() {
        RegattaDictionary.MatchResult ruin = RegattaDictionary.chooseOption(
                Arrays.asList("废墟", "药"),
                Collections.singletonList("vt. 毁灭，（完全地）毁坏；使破产n. 废墟，遗迹，残余；毁灭，破产"),
                "ed_db");
        assertEquals(0, ruin.index);
        assertEquals("ed_db", ruin.source);
        assertTrue(ruin.score >= 1000);

        RegattaDictionary.MatchResult budget = RegattaDictionary.chooseOption(
                Arrays.asList("报告", "预算"),
                Collections.singletonList("n. 预算（案）"),
                "ed_db");
        assertEquals(1, budget.index);

        RegattaDictionary.MatchResult article = RegattaDictionary.chooseOption(
                Arrays.asList("一个", "许多"),
                Collections.singletonList("art.（非特指的）一（个）；每一；某一"),
                "ed_db");
        assertEquals(0, article.index);
    }

    @Test
    public void returnsMissOnAmbiguousOrUnmatchedOptions() {
        RegattaDictionary.MatchResult miss = RegattaDictionary.chooseOption(
                Arrays.asList("苹果", "香蕉"),
                Collections.singletonList("n. 预算（案）"),
                "ed_db");
        assertEquals(-1, miss.index);

        RegattaDictionary.MatchResult tie = RegattaDictionary.chooseOption(
                Arrays.asList("市场", "市场"),
                Collections.singletonList("n. 市场，集市"),
                "ed_db");
        assertEquals(-1, tie.index);
    }

    @Test
    public void generatesExpectedEnglishMorphologicalVariants() {
        List<String> abilities = RegattaDictionary.candidateWordVariants("Abilities");
        assertTrue(abilities.contains("ability"));

        List<String> infinitive = RegattaDictionary.candidateWordVariants("to give up");
        assertTrue(infinitive.contains("give up"));

        List<String> running = RegattaDictionary.candidateWordVariants("making");
        assertTrue(running.contains("make"));
    }

    @Test
    public void detectsCjkAndNormalizesWhitespace() {
        assertTrue(RegattaDictionary.containsCjk("废墟"));
        assertFalse(RegattaDictionary.containsCjk("ruin"));
        assertEquals("give up", RegattaDictionary.normalizeWord("  Give   Up "));
    }
}
