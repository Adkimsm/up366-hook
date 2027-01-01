package io.github.adkimsm.up366.hook;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Unit tests for dictionary splitting, tiered Chinese scoring, 2-hop neighbors, POS, and JSON persistence. */
public final class RegattaDictionaryTest {

    @Test
    public void matchesRealRegattaExamplesIncludingSlashAndFusedParens() {
        RegattaDictionary.MatchResult ruin = RegattaDictionary.chooseOption(
                Arrays.asList("废墟", "药"),
                Collections.singletonList("vt. 毁灭，（完全地）毁坏；使破产n. 废墟，遗迹，残余；毁灭，破产"),
                "ed_db");
        assertEquals(0, ruin.index);
        assertEquals("ed_db", ruin.source);
        assertTrue(ruin.score >= 2000);

        RegattaDictionary.MatchResult budget = RegattaDictionary.chooseOption(
                Arrays.asList("报告", "预算"),
                Collections.singletonList("n. 预算（案）"),
                "ed_db");
        assertEquals(1, budget.index);

        RegattaDictionary.MatchResult budgetFused = RegattaDictionary.chooseOption(
                Arrays.asList("报告", "预算案"),
                Collections.singletonList("n. 预算（案）"),
                "ed_db");
        assertEquals(1, budgetFused.index);

        RegattaDictionary.MatchResult article = RegattaDictionary.chooseOption(
                Arrays.asList("一个", "许多"),
                Collections.singletonList("art.（非特指的）一（个）；每一；某一"),
                "ed_db");
        assertEquals(0, article.index);
    }

    @Test
    public void splitsSlashSeparatedAndParentheticalHeadwords() {
        List<String> kg = RegattaDictionary.splitQueryParts("kilogram/kilo");
        assertTrue(kg.contains("kilogram"));
        assertTrue(kg.contains("kilo"));

        List<String> meter = RegattaDictionary.splitQueryParts("metre/meter");
        assertTrue(meter.contains("metre"));
        assertTrue(meter.contains("meter"));

        List<String> air = RegattaDictionary.splitQueryParts("on (the) air");
        assertTrue(air.contains("on air"));
        assertTrue(air.contains("on the air"));
    }

    @Test
    public void parentheticalUsageNotesDoNotOutscoreCoreSynonyms() {
        // Real ed.db paraphrases that previously failed due to parenthetical pollution.
        RegattaDictionary.MatchResult achieve = RegattaDictionary.chooseOption(
                Arrays.asList("达成", "目标"),
                Collections.singletonList("vt.（凭借努力）达到（目标、地位、标准） vi. 获得成功"),
                "ed_db");
        assertEquals(0, achieve.index);

        RegattaDictionary.MatchResult address = RegattaDictionary.chooseOption(
                Arrays.asList("演说", "正式"),
                Collections.singletonList("n. 地址；（正式的）演讲vt. 对……发表演说；写（收信人）姓名地址；向……说话"),
                "ed_db");
        assertEquals(0, address.index);

        RegattaDictionary.MatchResult accept = RegattaDictionary.chooseOption(
                Arrays.asList("同意接受", "指责"),
                Collections.singletonList("vt. & vi. 接受 vt. 忍受；接纳；承担（责任/指责）"),
                "ed_db");
        assertEquals(0, accept.index);

        RegattaDictionary.MatchResult afford = RegattaDictionary.chooseOption(
                Arrays.asList("支付得起", "后果"),
                Collections.singletonList("vt. 买得起；承担得起（后果）；提供，给予"),
                "ed_db");
        assertEquals(0, afford.index);

        RegattaDictionary.MatchResult active = RegattaDictionary.chooseOption(
                Arrays.asList("充满活力的", "火山"),
                Collections.singletonList("adj. 活跃的；积极（参与）的；（火山等）活的；主动的"),
                "ed_db");
        assertEquals(0, active.index);
    }

    @Test
    public void cleansHtmlEntitiesAndAngleBracketTags() {
        RegattaDictionary.MatchResult councilor = RegattaDictionary.chooseOption(
                Arrays.asList("政务会委员", "美国"),
                Collections.singletonList("n. <美&gt;政务会委员，议员"),
                "ed_db");
        assertEquals(0, councilor.index);
        assertTrue(councilor.score >= 2000);

        RegattaDictionary.MatchResult act = RegattaDictionary.chooseOption(
                Arrays.asList("扮演", "汽车"),
                Collections.singletonList("n. 行动；一段表演&#10;vi. 行动vt. & vi. 假装；扮演（角色）"),
                "ed_db");
        assertEquals(0, act.index);
    }

    @Test
    public void chineseStopCharactersDoNotBeatContentCharMatch() {
        RegattaDictionary.MatchResult res = RegattaDictionary.chooseOption(
                Arrays.asList("摧毁", "使人"),
                Collections.singletonList("vt. 毁坏；使破产"),
                "ed_db");
        assertEquals(0, res.index);

        // When no content char overlaps, stop/affix chars still break ties against 0-overlap distractors.
        assertEquals(0, RegattaDictionary.chooseOption(
                Arrays.asList("值得", "离开（某处）"),
                Collections.singletonList("vt. 应受，应得"),
                "ed_db").index);
        assertEquals(0, RegattaDictionary.chooseOption(
                Arrays.asList("拍照者", "支配"),
                Collections.singletonList("n. 摄影师；摄影者"),
                "ed_db").index);
        assertEquals(1, RegattaDictionary.chooseOption(
                Arrays.asList("邮政", "令人惊叹的"),
                Collections.singletonList("adj. 令人畏惧的，可怕的；极好的，了不起的"),
                "ed_db").index);
    }

    @Test
    public void twoHopNeighborScoringBridgesActuallyToDeQue() {
        RegattaDictionary.MatchResult res = RegattaDictionary.chooseOptionFromNeighbors(
                Arrays.asList("片刻", "的确"),
                Arrays.asList(
                        "adv. 实际上；事实上",
                        "（强调真实情况）的确，事实上",
                        "adv. 事实上，其实"),
                "ed_db_2hop");
        assertEquals(1, res.index);
        assertEquals("ed_db_2hop", res.source);
    }

    @Test
    public void extractsPosTagsCleanly() {
        Set<String> advPos = RegattaDictionary.extractPosTags(
                Collections.singletonList("adv. 实际上；事实上"));
        assertTrue(advPos.contains("adv"));
        assertFalse(advPos.contains("n"));

        Set<String> verbNoun = RegattaDictionary.extractPosTags(
                Collections.singletonList("vt. & vi. 毁灭 n. 废墟"));
        assertTrue(verbNoun.contains("v"));
        assertTrue(verbNoun.contains("n"));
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
    public void generatesExpectedMorphologicalHyphenAndSpellingVariants() {
        List<String> abilities = RegattaDictionary.candidateWordVariants("Abilities");
        assertTrue(abilities.contains("ability"));

        List<String> infinitive = RegattaDictionary.candidateWordVariants("to give up");
        assertTrue(infinitive.contains("give up"));

        List<String> stopped = RegattaDictionary.candidateWordVariants("stopped");
        assertTrue(stopped.contains("stop"));

        List<String> happier = RegattaDictionary.candidateWordVariants("happier");
        assertTrue(happier.contains("happy"));

        List<String> wellKnown = RegattaDictionary.candidateWordVariants("well known");
        assertTrue(wellKnown.contains("well-known"));

        List<String> colour = RegattaDictionary.candidateWordVariants("colour");
        assertTrue(colour.contains("color"));

        List<String> organize = RegattaDictionary.candidateWordVariants("organize");
        assertTrue(organize.contains("organise"));
    }

    @Test
    public void learnedJsonRoundTripPreservesUnicodeAndEscapes() {
        Map<String, String> input = new LinkedHashMap<>();
        input.put("kilogram/kilo", "n. [C]千克，公斤");
        input.put("actually", "adv. “的确”，事实上\n口语");
        String json = RegattaDictionary.serializeLearnedJson(input);
        Map<String, String> decoded = RegattaDictionary.parseLearnedJson(json);
        assertEquals(input, decoded);
    }

    @Test
    public void detectsCjkAndNormalizesWhitespace() {
        assertTrue(RegattaDictionary.containsCjk("废墟"));
        assertFalse(RegattaDictionary.containsCjk("ruin"));
        assertEquals("give up", RegattaDictionary.normalizeWord("  Give   Up "));
    }
}
