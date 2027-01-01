package io.github.adkimsm.up366.hook;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public final class XmlQuestionPackageTest {
    private static final String FILE_ID = "9876543210123456789";
    private static final PackageIdentity IDENTITY = new PackageIdentity("pkg", "book", "chapter", FILE_ID);

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void matchesAnswersByElementIdAndGroupsQuestionsByReference() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        write(directory, "paper.xml", "<elements><element id='title' type='0'/>"
                + question("q1", "q1", "First question")
                + "<element id='material' type='1'><element_text>Listen</element_text></element>"
                + question("q2", "material", "Second question")
                + question("q3", "material", "Third question")
                + question("q4", "material", "Fourth question")
                + "</elements>");
        write(directory, "correctAnswer.xml", "<elements>"
                + "<element id='q2'><answers>B</answers></element>"
                + "<element id='q1'><answers><![CDATA[A]]></answers></element>"
                + "<element id='q3'><answers>C</answers></element></elements>");

        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, IDENTITY);
        CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(IDENTITY, result.roots, true);
        assertEquals(Arrays.asList("1. First question：Alpha", "【Listen】", "2. Second question：Bravo",
                "3. Third question：（无答案）", "4. Fourth question：（无答案）"),
                CurrentQuestionSet.renderAnswerLines(snapshot));
        assertEquals(2, result.report.answersPresent);
        assertEquals(2, result.report.answersMissing);
        assertEquals("material", result.records.get(1).parentQuestionId);
        assertEquals("answer_option_unmatched", result.records.get(2).missingReason);
        assertEquals("answer_field_absent", result.records.get(3).missingReason);
        assertEquals(AnswerRecord.SOURCE_LOCAL_XML, result.records.get(0).sourceType);
        CurrentQuestionSet.publish(snapshot);
        try {
            assertEquals(2, CurrentQuestionSet.answers().size());
            assertNull(CurrentQuestionSet.snapshotForAutomation());
        } finally {
            CurrentQuestionSet.publish(null);
        }
    }

    @Test
    public void resolvesOnlyPaperPathsUnderTheAppResourcesDirectory() throws Exception {
        File filesDir = temp.newFolder("files").getCanonicalFile();
        File directory = new File(new File(filesDir, "resources"), FILE_ID);
        assertTrue(directory.mkdirs());
        File paper = new File(directory, "paper.xml");
        JSONObject argument = new JSONObject().put("path", paper.getPath());
        assertEquals(directory, XmlQuestionPackage.directoryForPaperRead(filesDir, argument.toString()));
        assertEquals(FILE_ID, XmlQuestionPackage.directoryForPaperRead(filesDir, argument).getName());
        assertNull(XmlQuestionPackage.directoryForPaperRead(filesDir,
                new JSONObject().put("path", new File(directory, "correctAnswer.xml").getPath())));
        File outside = temp.newFolder(FILE_ID);
        assertNull(XmlQuestionPackage.directoryForPaperRead(filesDir,
                new JSONObject().put("path", new File(outside, "paper.xml").getPath())));
        Files.createSymbolicLink(paper.toPath(), new File(outside, "paper.xml").toPath());
        assertNull(XmlQuestionPackage.directoryForPaperRead(filesDir, argument));
    }

    @Test
    public void rejectsDocumentTypeDeclarations() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        write(directory, "paper.xml", "<!DOCTYPE elements><elements/>");
        write(directory, "correctAnswer.xml", "<elements/>");
        assertThrows(IOException.class, () -> XmlQuestionPackage.parse(directory, IDENTITY));
    }

    @Test
    public void decryptsU3encPaperAndAnswerXmlTransparently() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        String paperXml = "<elements>" + question("q1", "q1", "Encrypted question") + "</elements>";
        String answerXml = "<elements><element id='q1'><answers>B</answers></element></elements>";
        byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        Files.write(new File(directory, "paper.xml.u3enc").toPath(),
                PackageCrypto.encryptU3enc(paperXml.getBytes(StandardCharsets.UTF_8), iv));
        Files.write(new File(directory, "correctAnswer.xml.u3enc").toPath(),
                PackageCrypto.encryptU3enc(answerXml.getBytes(StandardCharsets.UTF_8), iv));

        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, IDENTITY);
        assertEquals(1, result.report.answersPresent);
        assertEquals("B", result.records.get(0).answerValue);
    }

    @Test
    public void parsesFillBlankWithSectionGroupingAndAlternatives() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        write(directory, "paper.xml", "<elements>"
                + "<element type='0' id='1'><element_caption>新建试卷</element_caption></element>"
                + "<element type='2' id='sec1'><section_text>中英检测。</section_text></element>"
                + "<element type='3' id='f1'><question_text>{{1}}&amp;nbsp;n. 传统</question_text>"
                + "<options><option id='1' len='14' interfere='0' score='1' /></options>"
                + "<question_type>4</question_type><ref_section_id>sec1</ref_section_id>"
                + "<qlib_qst_type>666</qlib_qst_type><ref_question_id>f1</ref_question_id></element>"
                + "<element type='3' id='f2'><question_text>{{1}}n. 举止，行为</question_text>"
                + "<options><option id='1' len='18' interfere='0' score='1' /></options>"
                + "<question_type>4</question_type><ref_section_id>sec1</ref_section_id>"
                + "<qlib_qst_type>666</qlib_qst_type><ref_question_id>f2</ref_question_id></element>"
                + "<element type='2' id='sec2'><section_text>语境填词。</section_text></element>"
                + "<element type='3' id='f3'><question_text>Fill {{1}} and {{2}}.</question_text>"
                + "<options><option id='1' len='10' /><option id='2' len='10' /></options>"
                + "<question_type>4</question_type><ref_section_id>sec2</ref_section_id>"
                + "<qlib_qst_type>667</qlib_qst_type><ref_question_id>f3</ref_question_id></element>"
                + "<element type='3' id='f4'><question_text>{{1}} missing</question_text>"
                + "<options><option id='1' len='5' /></options>"
                + "<question_type>4</question_type><ref_section_id>sec2</ref_section_id>"
                + "<qlib_qst_type>667</qlib_qst_type><ref_question_id>f4</ref_question_id></element>"
                + "</elements>");
        write(directory, "correctAnswer.xml", "<elements>"
                + "<element id='f1'><answers><answer id='1' score='1'>tradition</answer></answers></element>"
                + "<element id='f2'><answers><answer id='1' score='1'>behavior/behaviour</answer></answers></element>"
                + "<element id='f3'><answers><answer id='1' score='1'>first</answer>"
                + "<answer id='2' score='1'>second/2nd</answer></answers></element>"
                + "<element id='f4'><answers /></element>"
                + "</elements>");

        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, IDENTITY);
        CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(IDENTITY, result.roots, true);
        assertEquals(Arrays.asList(
                "【中英检测。】",
                "1. ___ n. 传统：tradition",
                "2. ___ n. 举止，行为：behavior/behaviour",
                "【语境填词。】",
                "3. Fill ___ and ___.：(1) first；(2) second/2nd",
                "4. ___ missing：（无答案）"),
                CurrentQuestionSet.renderAnswerLines(snapshot));
        assertEquals(3, result.report.answersPresent);
        assertEquals(1, result.report.answersMissing);
        assertEquals(0, result.report.unsupportedFormats);
        assertEquals(AnswerRecord.FORMAT_FILL_BLANK, result.records.get(0).answerFormat);
        assertEquals("tradition", result.records.get(0).answerValue);
        assertEquals("behavior/behaviour", result.records.get(1).answerValue);
        JSONArray multi = new JSONArray(result.records.get(2).answerValue);
        assertEquals(2, multi.length());
        assertEquals("1", multi.getJSONObject(0).getString("id"));
        assertEquals("first", multi.getJSONObject(0).getString("answer"));
        assertEquals("2", multi.getJSONObject(1).getString("id"));
        assertEquals("second/2nd", multi.getJSONObject(1).getString("answer"));
        assertEquals("answer_field_empty", result.records.get(3).missingReason);
        assertEquals(3, CurrentQuestionSet.answers(snapshot).size());
    }

    @Test
    public void parsesMultiChoiceJudgeAndUnsupportedSpokenTypes() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        write(directory, "paper.xml", "<elements>"
                + "<element id='m1' type='3'><question_type>2</question_type><ref_question_id>m1</ref_question_id>"
                + "<question_text>Pick two</question_text>"
                + "<options><option id='A'>Alpha</option><option id='B'>Bravo</option><option id='C'>Charlie</option></options></element>"
                + "<element id='j1' type='3'><question_type>3</question_type><ref_question_id>j1</ref_question_id>"
                + "<question_text>True or false?</question_text></element>"
                + "<element id='s1' type='3'><question_type>9</question_type><ref_question_id>s1</ref_question_id>"
                + "<question_text>Read aloud</question_text></element>"
                + "</elements>");
        write(directory, "correctAnswer.xml", "<elements>"
                + "<element id='m1'><answers>AC</answers></element>"
                + "<element id='j1'><answers>t</answers></element>"
                + "<element id='s1' />"
                + "</elements>");

        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, IDENTITY);
        CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(IDENTITY, result.roots, true);
        assertEquals(Arrays.asList(
                "1. Pick two：Alpha、Charlie",
                "2. True or false?：T"),
                CurrentQuestionSet.renderAnswerLines(snapshot));
        assertEquals(2, result.report.answersPresent);
        assertEquals(1, result.report.answersMissing);
        assertEquals(1, result.report.unsupportedFormats);
        assertEquals("A,C", result.records.get(0).answerValue);
        assertEquals(AnswerRecord.FORMAT_MULTI_CHOICE, result.records.get(0).answerFormat);
        assertEquals("T", result.records.get(1).answerValue);
        assertEquals("unsupported_xml_question_type", result.records.get(2).missingReason);
    }

    @Test
    public void parsesTranslateAndSiblingTextQuestionTypes() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        write(directory, "paper.xml", "<elements>"
                + "<element type='2' id='sec1'><section_text>句型翻译</section_text></element>"
                + "<element id='t1' type='3'><question_type>15</question_type><ref_section_id>sec1</ref_section_id>"
                + "<ref_question_id>t1</ref_question_id>"
                + "<question_text>&lt;p&gt;猫总能引起人们极大兴趣。&lt;/p&gt;</question_text></element>"
                + "<element id='t2' type='3'><question_type>15</question_type><ref_section_id>sec1</ref_section_id>"
                + "<ref_question_id>t2</ref_question_id>"
                + "<question_text>那个可怜的记者被捕了。</question_text></element>"
                + "<element id='t3' type='3'><question_type>15</question_type><ref_section_id>sec1</ref_section_id>"
                + "<ref_question_id>t3</ref_question_id>"
                + "<question_text>空答案翻译题</question_text></element>"
                + "<element id='r1' type='3'><question_type>16</question_type><ref_section_id>sec1</ref_section_id>"
                + "<ref_question_id>r1</ref_question_id><question_text>改写句型</question_text></element>"
                + "<element id='d1' type='3'><question_type>20</question_type><ref_section_id>sec1</ref_section_id>"
                + "<ref_question_id>d1</ref_question_id><question_text>句子默写</question_text></element>"
                + "<element id='a1' type='3'><question_type>7</question_type><ref_section_id>sec1</ref_section_id>"
                + "<ref_question_id>a1</ref_question_id><question_text>Why?</question_text></element>"
                + "</elements>");
        write(directory, "correctAnswer.xml", "<elements>"
                + "<element id='t1'><answers>Cats never fail to fascinate human beings.||Cats always fascinate people.</answers></element>"
                + "<element id='t2'><answers>Not only had the poor [man/journalist] been arrested.</answers></element>"
                + "<element id='t3'><answers /></element>"
                + "<element id='r1'><answers>Rewritten sentence.</answers></element>"
                + "<element id='d1'><answers>Dictated sentence.</answers></element>"
                + "<element id='a1'><answers>Because it rained.</answers></element>"
                + "</elements>");

        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, IDENTITY);
        CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(IDENTITY, result.roots, true);
        assertEquals(Arrays.asList(
                "【句型翻译】",
                "1. 猫总能引起人们极大兴趣。：Cats never fail to fascinate human beings. | Cats always fascinate people.",
                "2. 那个可怜的记者被捕了。：Not only had the poor [man/journalist] been arrested.",
                "3. 空答案翻译题：（无答案）",
                "4. 改写句型：Rewritten sentence.",
                "5. 句子默写：Dictated sentence.",
                "6. Why?：Because it rained."),
                CurrentQuestionSet.renderAnswerLines(snapshot));
        assertEquals(5, result.report.answersPresent);
        assertEquals(1, result.report.answersMissing);
        assertEquals(0, result.report.unsupportedFormats);
        assertEquals("answer_field_empty", result.records.get(2).missingReason);
        assertEquals(AnswerRecord.FORMAT_FILL_BLANK, result.records.get(0).answerFormat);
        assertEquals(5, CurrentQuestionSet.answers(snapshot).size());
    }

    @Test
    public void parsesMChooseNWithBlankAndChoiceOptions() throws Exception {
        File directory = temp.newFolder().getCanonicalFile();
        write(directory, "paper.xml", "<elements>"
                + "<element id='sec1' type='2'><section_text>阅读七选五</section_text></element>"
                + "<element id='p1' type='3'><question_type>11</question_type><qlib_qst_type>453</qlib_qst_type>"
                + "<ref_section_id>sec1</ref_section_id><ref_question_id>p1</ref_question_id>"
                + "<question_text><![CDATA[<p>Intro {{1}} Body {{2}} Mid {{3}} Next {{4}} End {{5}}</p>]]></question_text>"
                + "<options>"
                + "<option id='1' flag='1' score='2.5' />"
                + "<option id='2' flag='1' score='2.5' />"
                + "<option id='3' flag='1' score='2.5' />"
                + "<option id='4' flag='1' score='2.5' />"
                + "<option id='5' flag='1' score='2.5' />"
                + "<option id='A' flag='2' score='2.5'>Sentence A</option>"
                + "<option id='B' flag='2' score='2.5'>Sentence B</option>"
                + "<option id='C' flag='2' score='2.5'>Sentence C</option>"
                + "<option id='D' flag='2' score='2.5'>Sentence D</option>"
                + "<option id='E' flag='2' score='0'>Sentence E</option>"
                + "<option id='F' flag='2' score='2.5'>Sentence F</option>"
                + "<option id='G' flag='2' score='0'>Sentence G</option>"
                + "</options></element>"
                + "<element id='p2' type='3'><question_type>11</question_type><qlib_qst_type>453</qlib_qst_type>"
                + "<ref_section_id>sec1</ref_section_id><ref_question_id>p2</ref_question_id>"
                + "<question_text>Missing {{1}}</question_text>"
                + "<options><option id='1' flag='1' /><option id='A' flag='2'>Opt A</option></options></element>"
                + "</elements>");
        write(directory, "correctAnswer.xml", "<elements>"
                + "<element id='p1'><answers>"
                + "<answer id='1' score='2.5'>D</answer>"
                + "<answer id='2' score='2.5'>C</answer>"
                + "<answer id='3' score='2.5'>B</answer>"
                + "<answer id='4' score='2.5'>F</answer>"
                + "<answer id='5' score='2.5'>A</answer>"
                + "</answers></element>"
                + "<element id='p2'><answers /></element>"
                + "</elements>");

        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(directory, IDENTITY);
        CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(IDENTITY, result.roots, true);
        assertEquals(Arrays.asList(
                "【阅读七选五】",
                "1. Intro ___ Body ___ Mid ___ Next ___ End ___：(1) D；(2) C；(3) B；(4) F；(5) A",
                "2. Missing ___：（无答案）"),
                CurrentQuestionSet.renderAnswerLines(snapshot));
        assertEquals(1, result.report.answersPresent);
        assertEquals(1, result.report.answersMissing);
        assertEquals(0, result.report.unsupportedFormats);
        assertEquals(XmlQuestionPackage.TYPE_M_CHOOSE_N, result.records.get(0).questionType);
        JSONArray picks = new JSONArray(result.records.get(0).answerValue);
        assertEquals(5, picks.length());
        assertEquals("D", picks.getJSONObject(0).getString("answer"));
        assertEquals("A", picks.getJSONObject(4).getString("answer"));
        assertEquals("answer_field_empty", result.records.get(1).missingReason);
        assertEquals(1, CurrentQuestionSet.answers(snapshot).size());
    }

    @Test
    public void matchesAllAnswersInLocalTwentyQuestionSample() throws Exception {
        String sample = System.getenv("UP366_XML_SAMPLE");
        assumeTrue(sample != null && !sample.isEmpty());
        XmlQuestionPackage.Result result = XmlQuestionPackage.parse(new File(sample).getCanonicalFile(), IDENTITY);
        CurrentQuestionSet.Snapshot snapshot = CurrentQuestionSet.build(IDENTITY, result.roots, true);
        assertEquals(20, snapshot.itemCount());
        assertEquals(20, result.report.answersPresent);
        assertEquals(0, result.report.answersMissing);
        assertEquals(5, result.roots.stream().filter(q -> q.questionType == 99).count());
    }

    private static String question(String id, String parent, String stem) {
        return "<element id='" + id + "' type='3'><question_type>1</question_type>"
                + "<ref_question_id>" + parent + "</ref_question_id>"
                + "<question_text><![CDATA[<p>" + stem + "</p>]]></question_text>"
                + "<options><option id='A'>Alpha</option><option id='B'>Bravo</option></options></element>";
    }

    private static void write(File directory, String name, String value) throws IOException {
        Files.write(new File(directory, name).toPath(), value.getBytes(StandardCharsets.UTF_8));
    }
}
