package io.github.adkimsm.up366.hook;

import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/** Reads the loose XML files used by the common-answer page. */
final class XmlQuestionPackage {
    private static final String PAPER = "paper.xml";
    private static final String PAPER_ENC = "paper.xml.u3enc";
    private static final String ANSWERS = "correctAnswer.xml";
    private static final String ANSWERS_ENC = "correctAnswer.xml.u3enc";
    private static final Pattern FILE_ID = Pattern.compile("[0-9]{1,32}");
    private static final int MAX_XML_SIZE = 4 * 1024 * 1024;
    private static final int MAX_ELEMENTS = 5000;

    private XmlQuestionPackage() {}

    /** Resolves the paper read to the app's own files/resources/<fileId> directory. */
    static File directoryForPaperRead(File filesDir, Object argument) {
        if (filesDir == null) return null;
        try {
            JSONObject args;
            if (argument instanceof JSONObject) {
                args = (JSONObject) argument;
            } else if (argument instanceof String && ((String) argument).length() <= 8192) {
                args = new JSONObject((String) argument);
            } else {
                return null;
            }
            String path = args.optString("path", "");
            File requested = new File(path);
            String name = requested.getName();
            if (!requested.isAbsolute() || (!PAPER.equals(name) && !PAPER_ENC.equals(name))) return null;
            File parent = requested.getParentFile();
            if (parent == null || !FILE_ID.matcher(parent.getName()).matches()) return null;
            File resources = new File(filesDir.getCanonicalFile(), "resources");
            File directory = new File(resources, parent.getName());
            if (!directory.equals(parent.getCanonicalFile())
                    || Files.isSymbolicLink(requested.toPath())
                    || !new File(directory, name).equals(requested.getCanonicalFile())) return null;
            return directory;
        } catch (IOException | JSONException ignored) {
            return null;
        }
    }

    static Result parse(File directory, PackageIdentity identity) throws Exception {
        if (!directory.equals(directory.getCanonicalFile())) throw new IOException("invalid_xml_directory");
        File paper = resolveXmlFile(directory, PAPER, PAPER_ENC);
        File answers = resolveXmlFile(directory, ANSWERS, ANSWERS_ENC);
        Map<String, Element> elements = elements(readXml(paper));
        Map<String, Element> answerElements = elements(readXml(answers));
        Map<String, List<QuestionModel>> children = new LinkedHashMap<>();
        for (Map.Entry<String, Element> entry : elements.entrySet()) {
            if ("1".equals(entry.getValue().getAttribute("type"))) {
                children.put(entry.getKey(), new ArrayList<>());
            }
        }

        Map<String, QuestionModel> leaves = new LinkedHashMap<>();
        List<AnswerRecord> records = new ArrayList<>();
        AnswerCoverageReport report = new AnswerCoverageReport();
        long observedAt = System.currentTimeMillis();
        for (Map.Entry<String, Element> entry : elements.entrySet()) {
            Element element = entry.getValue();
            if (!"3".equals(element.getAttribute("type"))) continue;
            String id = entry.getKey();
            String parent = text(element, "ref_question_id").trim();
            List<QuestionModel> group = children.get(parent);
            int type = number(element, "question_type");
            List<QuestionModel.OptionModel> options = options(element);
            Element answerElement = answerElements.get(id);
            String answer = text(answerElement, "answers").trim();
            String missing = "";
            if (type != 1) missing = "unsupported_xml_question_type";
            else if (child(answerElement, "answers") == null) missing = "answer_field_absent";
            else if (answer.isEmpty()) missing = "answer_field_empty";
            else if (!isOption(options, answer)) missing = "answer_option_unmatched";
            if (!missing.isEmpty()) answer = "";
            QuestionModel question = new QuestionModel(id, type, number(element, "qlib_qst_type"), id,
                    text(element, "question_text"), answer, options.size(), options,
                    Collections.emptyList(), Collections.emptyList(), paper.getPath(),
                    group == null ? "" : parent);
            leaves.put(id, question);
            if (group != null) group.add(question);
            AnswerRecord record = new AnswerRecord(identity.packageVersion, identity.bookId,
                    identity.chapterId, identity.pageId, id, question.parentQuestionId, type, answer,
                    type == 1 ? AnswerRecord.FORMAT_SINGLE_CHOICE : AnswerRecord.FORMAT_UNKNOWN,
                    AnswerRecord.SOURCE_LOCAL_XML, ANSWERS,
                    answer.isEmpty() ? AnswerRecord.CONFIDENCE_UNKNOWN : AnswerRecord.CONFIDENCE_CONFIRMED,
                    missing, observedAt);
            records.add(record);
            report.record(record);
            if (type != 1) report.unsupportedFormats++;
        }

        List<QuestionModel> roots = new ArrayList<>();
        for (Map.Entry<String, Element> entry : elements.entrySet()) {
            String id = entry.getKey();
            List<QuestionModel> group = children.get(id);
            if (group != null && !group.isEmpty()) {
                roots.add(new QuestionModel(id, 99, number(entry.getValue(), "qlib_qst_type"), id,
                        text(entry.getValue(), "element_text"), "", 0, Collections.emptyList(),
                        Collections.emptyList(), group, paper.getPath(), ""));
            }
            QuestionModel leaf = leaves.get(id);
            if (leaf != null && leaf.parentQuestionId.isEmpty()) roots.add(leaf);
        }
        return new Result(roots, records, report);
    }

    private static File resolveXmlFile(File directory, String plainName, String encName) {
        File plain = new File(directory, plainName);
        if (plain.isFile()) return plain;
        File enc = new File(directory, encName);
        if (enc.isFile()) return enc;
        return plain;
    }

    private static Element readXml(File file) throws Exception {
        if (Files.isSymbolicLink(file.toPath()) || !file.equals(file.getCanonicalFile())
                || !file.isFile() || file.length() > MAX_XML_SIZE) {
            throw new IOException("invalid_xml_file");
        }
        String xml = PackageCrypto.readUtf8WithDecrypt(file, MAX_XML_SIZE);
        // Android and the JVM support different XML features. Reject DTDs before invoking either parser.
        if (xml.indexOf("<!DOCTYPE") >= 0) throw new IOException("xml_doctype_disallowed");
        if (xml.length() > 0 && xml.charAt(0) == '\uFEFF') xml = xml.substring(1);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        Document document = builder.parse(new InputSource(new StringReader(xml)));
        Element root = document.getDocumentElement();
        if (root == null || !"elements".equals(root.getTagName())) throw new IOException("invalid_xml_root");
        return root;
    }

    private static Map<String, Element> elements(Element root) throws IOException {
        Map<String, Element> elements = new LinkedHashMap<>();
        for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element) || !"element".equals(node.getNodeName())) continue;
            Element element = (Element) node;
            String id = element.getAttribute("id");
            if (id.isEmpty() || elements.size() >= MAX_ELEMENTS || elements.put(id, element) != null) {
                throw new IOException("invalid_xml_elements");
            }
        }
        return elements;
    }

    private static Element child(Element element, String name) {
        if (element == null) return null;
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element && name.equals(node.getNodeName())) return (Element) node;
        }
        return null;
    }

    private static String text(Element element, String name) {
        Element child = child(element, name);
        return child == null ? "" : child.getTextContent();
    }

    private static int number(Element element, String name) {
        try {
            return Integer.parseInt(text(element, name).trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static List<QuestionModel.OptionModel> options(Element element) {
        List<QuestionModel.OptionModel> options = new ArrayList<>();
        Element container = child(element, "options");
        if (container == null) return options;
        for (Node node = container.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element) || !"option".equals(node.getNodeName())) continue;
            Element option = (Element) node;
            String id = option.getAttribute("id");
            if (!id.isEmpty()) options.add(new QuestionModel.OptionModel(id, option.getTextContent()));
        }
        return options;
    }

    private static boolean isOption(List<QuestionModel.OptionModel> options, String answer) {
        for (QuestionModel.OptionModel option : options) {
            if (option.id.equalsIgnoreCase(answer)) return true;
        }
        return false;
    }

    static final class Result {
        final List<QuestionModel> roots;
        final List<AnswerRecord> records;
        final AnswerCoverageReport report;

        Result(List<QuestionModel> roots, List<AnswerRecord> records, AnswerCoverageReport report) {
            this.roots = roots;
            this.records = records;
            this.report = report;
        }
    }
}
