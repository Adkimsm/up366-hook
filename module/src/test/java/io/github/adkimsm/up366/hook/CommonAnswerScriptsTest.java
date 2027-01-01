package io.github.adkimsm.up366.hook;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Exports the exact Java-generated script for the Vue/DOM integration test. */
public final class CommonAnswerScriptsTest {
    @Test
    public void exportsFillScript() throws Exception {
        Map<String, String> answers = new LinkedHashMap<>();
        answers.put("q1", "B");
        answers.put("q2", "A");
        answers.put("q3", "B");
        Path target = java.nio.file.Paths.get("build/generated-test-scripts/common-fill.js");
        Files.createDirectories(target.getParent());
        Files.write(target, CommonAnswerScripts.fill(answers).getBytes(StandardCharsets.UTF_8));

        Map<String, String> mixed = new LinkedHashMap<>();
        mixed.put("f1", "tradition");
        mixed.put("f2", "behavior/behaviour");
        mixed.put("f3", "[{\"id\":\"1\",\"answer\":\"first\"},{\"id\":\"2\",\"answer\":\"second/2nd\"}]");
        mixed.put("m1", "A,C");
        mixed.put("j1", "T");
        mixed.put("p1", "[{\"id\":\"1\",\"answer\":\"D\"},{\"id\":\"2\",\"answer\":\"C\"},"
                + "{\"id\":\"3\",\"answer\":\"B\"},{\"id\":\"4\",\"answer\":\"F\"},{\"id\":\"5\",\"answer\":\"A\"}]");
        Files.write(target.resolveSibling("common-fill-mixed.js"),
                CommonAnswerScripts.fill(mixed).getBytes(StandardCharsets.UTF_8));

        Map<String, String> translate = new LinkedHashMap<>();
        translate.put("t1", "When reports came into London Zoo.||When London Zoo received reports.");
        translate.put("t2", "Not only had the poor [man/journalist] been arrested, but he had been sent to prison as well.");
        translate.put("t3", "It {seems/appears} that [cats/they] fall safely.||Another version.");
        translate.put("r1", "He decided to leave early.||He made up his mind to leave early.");
        translate.put("c1", "Chapter text [one/two].");
        translate.put("d1", "Listen carefully.||Pay close attention.");
        translate.put("a1", "Because it rained.||Due to the rain.");
        Files.write(target.resolveSibling("common-fill-translate.js"),
                CommonAnswerScripts.fill(translate).getBytes(StandardCharsets.UTF_8));

        Map<String, String> pickInvalid = new LinkedHashMap<>();
        pickInvalid.put("pBad", "[{\"id\":\"1\",\"answer\":\"1\"}]");
        Files.write(target.resolveSibling("common-fill-pick-invalid.js"),
                CommonAnswerScripts.fill(pickInvalid).getBytes(StandardCharsets.UTF_8));

        String sample = System.getenv("UP366_XML_SAMPLE");
        if (sample != null && !sample.isEmpty()) {
            XmlQuestionPackage.Result parsed = XmlQuestionPackage.parse(new java.io.File(sample).getCanonicalFile(),
                    new PackageIdentity("sample", "", "", "sample"));
            Map<String, String> sampleAnswers = new LinkedHashMap<>();
            for (AnswerRecord record : parsed.records) {
                if (record.hasAnswer()) sampleAnswers.put(record.questionId, record.answerValue);
            }
            Files.write(target.resolveSibling("sample-fill.js"),
                    CommonAnswerScripts.fill(sampleAnswers).getBytes(StandardCharsets.UTF_8));
            org.json.JSONArray questions = new org.json.JSONArray();
            for (QuestionModel question : CompositeQuestionExpander.flatten(parsed.roots)) {
                if (question.questionType != 1 && question.questionType != 2
                        && question.questionType != 3 && question.questionType != 4
                        && question.questionType != 11
                        && !XmlQuestionPackage.isTextAnswerType(question.questionType)) continue;
                org.json.JSONObject object = new org.json.JSONObject();
                object.put("question_id", question.questionId);
                object.put("question_type", question.questionType);
                object.put("question_text", question.questionText);
                org.json.JSONArray options = new org.json.JSONArray();
                for (QuestionModel.OptionModel option : question.options) {
                    options.put(new org.json.JSONObject().put("id", option.id).put("content", option.content));
                }
                object.put("options", options);
                object.put("expected", question.answerText);
                questions.put(object);
            }
            Files.write(target.resolveSibling("sample-questions.json"), questions.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
