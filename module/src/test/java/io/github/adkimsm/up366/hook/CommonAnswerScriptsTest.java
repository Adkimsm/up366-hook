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
        Files.write(target.resolveSibling("common-fill-mixed.js"),
                CommonAnswerScripts.fill(mixed).getBytes(StandardCharsets.UTF_8));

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
                        && question.questionType != 3 && question.questionType != 4) continue;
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
