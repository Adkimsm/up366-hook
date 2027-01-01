package io.github.adkimsm.up366.hook;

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
