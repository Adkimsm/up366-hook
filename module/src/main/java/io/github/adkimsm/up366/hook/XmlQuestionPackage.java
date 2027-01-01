package io.github.adkimsm.up366.hook;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/** Reads the loose XML files used by the common-answer page. */
final class XmlQuestionPackage {
    static final int TYPE_SINGLE_CHOICE = 1;
    static final int TYPE_MULTI_CHOICE = 2;
    static final int TYPE_JUDGE = 3;
    static final int TYPE_FILL_BLANK = 4;
    static final int TYPE_LINE_MATCH = 6;
    static final int TYPE_ASK_ANS = 7;
    static final int TYPE_M_CHOOSE_N = 11;
    static final int TYPE_TRANSLATE = 15;
    static final int TYPE_SENTENCE_REWRITING = 16;
    static final int TYPE_CHAPTER_DICTATION = 19;
    static final int TYPE_SENTENCE_DICTATION = 20;

    static boolean isTextAnswerType(int type) {
        return type == TYPE_ASK_ANS
                || type == TYPE_TRANSLATE
                || type == TYPE_SENTENCE_REWRITING
                || type == TYPE_CHAPTER_DICTATION
                || type == TYPE_SENTENCE_DICTATION;
    }

    private static final String PAPER = "paper.xml";
    private static final String PAPER_ENC = "paper.xml.u3enc";
    private static final String ANSWERS = "correctAnswer.xml";
    private static final String ANSWERS_ENC = "correctAnswer.xml.u3enc";
    private static final Pattern FILE_ID = Pattern.compile("[0-9]{1,32}");
    private static final Pattern LINE_MATCH_PAIR = Pattern.compile("^\\d+-(\\d+)$");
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
        Map<String, List<QuestionModel>> materialChildren = new LinkedHashMap<>();
        Map<String, List<QuestionModel>> sectionChildren = new LinkedHashMap<>();
        for (Map.Entry<String, Element> entry : elements.entrySet()) {
            String elementType = entry.getValue().getAttribute("type");
            if ("1".equals(elementType)) {
                materialChildren.put(entry.getKey(), new ArrayList<>());
            } else if ("2".equals(elementType)) {
                sectionChildren.put(entry.getKey(), new ArrayList<>());
            }
        }

        Map<String, QuestionModel> leaves = new LinkedHashMap<>();
        Set<String> groupedLeafIds = new HashSet<>();
        List<AnswerRecord> records = new ArrayList<>();
        AnswerCoverageReport report = new AnswerCoverageReport();
        long observedAt = System.currentTimeMillis();
        for (Map.Entry<String, Element> entry : elements.entrySet()) {
            Element element = entry.getValue();
            if (!"3".equals(element.getAttribute("type"))) continue;
            String id = entry.getKey();
            String parent = text(element, "ref_question_id").trim();
            String sectionId = text(element, "ref_section_id").trim();
            List<QuestionModel> materialGroup = materialChildren.get(parent);
            List<QuestionModel> sectionGroup = materialGroup == null ? sectionChildren.get(sectionId) : null;
            int type = number(element, "question_type");
            List<QuestionModel.OptionModel> options = (type == TYPE_SINGLE_CHOICE || type == TYPE_MULTI_CHOICE)
                    ? options(element) : Collections.emptyList();
            Element answerElement = answerElements.get(id);
            ParsedAnswer parsed = parseAnswer(type, options, answerElement);
            QuestionModel question = new QuestionModel(id, type, number(element, "qlib_qst_type"), id,
                    text(element, "question_text"), parsed.answer, options.size(), options,
                    Collections.emptyList(), Collections.emptyList(), paper.getPath(),
                    materialGroup == null ? "" : parent);
            leaves.put(id, question);
            if (materialGroup != null) {
                materialGroup.add(question);
                groupedLeafIds.add(id);
            } else if (sectionGroup != null) {
                sectionGroup.add(question);
                groupedLeafIds.add(id);
            }
            AnswerRecord record = new AnswerRecord(identity.packageVersion, identity.bookId,
                    identity.chapterId, identity.pageId, id, question.parentQuestionId, type, parsed.answer,
                    parsed.format, AnswerRecord.SOURCE_LOCAL_XML, ANSWERS,
                    parsed.answer.isEmpty() ? AnswerRecord.CONFIDENCE_UNKNOWN : AnswerRecord.CONFIDENCE_CONFIRMED,
                    parsed.missing, observedAt);
            records.add(record);
            report.record(record);
            if (parsed.unsupported) report.unsupportedFormats++;
        }

        List<QuestionModel> roots = new ArrayList<>();
        for (Map.Entry<String, Element> entry : elements.entrySet()) {
            String id = entry.getKey();
            List<QuestionModel> materialGroup = materialChildren.get(id);
            if (materialGroup != null && !materialGroup.isEmpty()) {
                roots.add(new QuestionModel(id, 99, number(entry.getValue(), "qlib_qst_type"), id,
                        text(entry.getValue(), "element_text"), "", 0, Collections.emptyList(),
                        Collections.emptyList(), materialGroup, paper.getPath(), ""));
                continue;
            }
            List<QuestionModel> sectionGroup = sectionChildren.get(id);
            if (sectionGroup != null && !sectionGroup.isEmpty()) {
                roots.add(new QuestionModel(id, 99, -1, id,
                        text(entry.getValue(), "section_text"), "", 0, Collections.emptyList(),
                        Collections.emptyList(), sectionGroup, paper.getPath(), ""));
                continue;
            }
            QuestionModel leaf = leaves.get(id);
            if (leaf != null && !groupedLeafIds.contains(id)) roots.add(leaf);
        }
        return new Result(roots, records, report);
    }

    private static ParsedAnswer parseAnswer(int type, List<QuestionModel.OptionModel> options,
                                            Element answerElement) throws JSONException {
        Element answersNode = child(answerElement, "answers");
        if (type == TYPE_SINGLE_CHOICE) {
            if (answersNode == null) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_SINGLE_CHOICE, "answer_field_absent", false);
            }
            String raw = answersNode.getTextContent().trim();
            if (raw.isEmpty()) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_SINGLE_CHOICE, "answer_field_empty", false);
            }
            String matched = matchOption(options, raw);
            if (matched == null) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_SINGLE_CHOICE, "answer_option_unmatched", false);
            }
            return ParsedAnswer.ok(matched, AnswerRecord.FORMAT_SINGLE_CHOICE);
        }
        if (type == TYPE_MULTI_CHOICE) {
            if (answersNode == null) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_MULTI_CHOICE, "answer_field_absent", false);
            }
            List<String> tokens = extractMultiChoiceTokens(answersNode, options);
            if (tokens.isEmpty()) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_MULTI_CHOICE, "answer_field_empty", false);
            }
            List<String> matched = new ArrayList<>();
            for (String token : tokens) {
                String optionId = matchOption(options, token);
                if (optionId == null) {
                    return ParsedAnswer.missing(AnswerRecord.FORMAT_MULTI_CHOICE, "answer_option_unmatched", false);
                }
                if (!matched.contains(optionId)) matched.add(optionId);
            }
            return ParsedAnswer.ok(join(matched, ","), AnswerRecord.FORMAT_MULTI_CHOICE);
        }
        if (type == TYPE_JUDGE) {
            if (answersNode == null) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_SINGLE_CHOICE, "answer_field_absent", false);
            }
            String raw = answersNode.getTextContent().trim().toUpperCase(Locale.US);
            if (raw.isEmpty()) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_SINGLE_CHOICE, "answer_field_empty", false);
            }
            if (!"T".equals(raw) && !"F".equals(raw)) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_SINGLE_CHOICE, "answer_option_unmatched", false);
            }
            return ParsedAnswer.ok(raw, AnswerRecord.FORMAT_SINGLE_CHOICE);
        }
        if (type == TYPE_FILL_BLANK || type == TYPE_M_CHOOSE_N || isTextAnswerType(type)) {
            if (answersNode == null) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_FILL_BLANK, "answer_field_absent", false);
            }
            String encoded = extractStructuredOrPlainAnswer(answersNode, false);
            if (encoded.isEmpty()) {
                return ParsedAnswer.missing(AnswerRecord.FORMAT_FILL_BLANK, "answer_field_empty", false);
            }
            return ParsedAnswer.ok(encoded, AnswerRecord.FORMAT_FILL_BLANK);
        }
        if (answersNode != null) {
            String encoded = extractStructuredOrPlainAnswer(answersNode, type == TYPE_LINE_MATCH);
            if (!encoded.isEmpty()) {
                return ParsedAnswer.ok(encoded, AnswerRecord.FORMAT_FILL_BLANK);
            }
        }
        return ParsedAnswer.missing(AnswerRecord.FORMAT_UNKNOWN, "unsupported_xml_question_type", true);
    }

    private static List<String> extractMultiChoiceTokens(Element answersNode,
                                                         List<QuestionModel.OptionModel> options) {
        List<AnswerEntry> children = childAnswers(answersNode, false);
        List<String> tokens = new ArrayList<>();
        if (!children.isEmpty()) {
            for (AnswerEntry entry : children) {
                String value = entry.content.isEmpty() ? entry.optionId : entry.content;
                if (!value.isEmpty()) tokens.add(value);
            }
            return tokens;
        }
        String raw = answersNode.getTextContent().trim();
        if (raw.isEmpty()) return tokens;
        if (raw.indexOf(',') >= 0 || raw.indexOf(';') >= 0 || raw.indexOf(' ') >= 0) {
            for (String part : raw.split("[,;\\s]+")) {
                if (!part.isEmpty()) tokens.add(part);
            }
            return tokens;
        }
        if (matchOption(options, raw) != null) {
            tokens.add(raw);
            return tokens;
        }
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (!Character.isWhitespace(ch)) tokens.add(String.valueOf(ch));
        }
        return tokens;
    }

    private static String extractStructuredOrPlainAnswer(Element answersNode, boolean lineMatch)
            throws JSONException {
        List<AnswerEntry> children = childAnswers(answersNode, lineMatch);
        if (!children.isEmpty()) {
            List<AnswerEntry> usable = new ArrayList<>();
            for (AnswerEntry entry : children) {
                String value = entry.content.isEmpty() ? entry.optionId : entry.content;
                if (!value.isEmpty()) usable.add(new AnswerEntry(entry.id, entry.optionId, value));
            }
            if (usable.isEmpty()) return "";
            if (usable.size() == 1 && (usable.get(0).id.isEmpty() || "1".equals(usable.get(0).id))) {
                return usable.get(0).content;
            }
            JSONArray array = new JSONArray();
            for (int i = 0; i < usable.size(); i++) {
                AnswerEntry entry = usable.get(i);
                JSONObject item = new JSONObject();
                item.put("id", entry.id.isEmpty() ? Integer.toString(i + 1) : entry.id);
                item.put("answer", entry.content);
                array.put(item);
            }
            return array.toString();
        }
        return answersNode.getTextContent().trim();
    }

    private static List<AnswerEntry> childAnswers(Element answersNode, boolean lineMatch) {
        List<AnswerEntry> entries = new ArrayList<>();
        for (Node node = answersNode.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element) || !"answer".equals(node.getNodeName())) continue;
            Element element = (Element) node;
            if (lineMatch && "2".equals(element.getAttribute("flag"))) continue;
            String content = element.getTextContent().trim();
            if (lineMatch) {
                java.util.regex.Matcher matcher = LINE_MATCH_PAIR.matcher(content);
                if (matcher.matches()) content = matcher.group(1);
            }
            entries.add(new AnswerEntry(element.getAttribute("id").trim(),
                    element.getAttribute("optionid").trim(), content));
        }
        return entries;
    }

    private static String matchOption(List<QuestionModel.OptionModel> options, String answer) {
        for (QuestionModel.OptionModel option : options) {
            if (option.id.equalsIgnoreCase(answer)) return option.id;
        }
        return null;
    }

    private static String join(List<String> values, String separator) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (builder.length() > 0) builder.append(separator);
            builder.append(value);
        }
        return builder.toString();
    }

    private static final class AnswerEntry {
        final String id;
        final String optionId;
        final String content;

        AnswerEntry(String id, String optionId, String content) {
            this.id = id;
            this.optionId = optionId;
            this.content = content;
        }
    }

    private static final class ParsedAnswer {
        final String answer;
        final String format;
        final String missing;
        final boolean unsupported;

        private ParsedAnswer(String answer, String format, String missing, boolean unsupported) {
            this.answer = answer;
            this.format = format;
            this.missing = missing;
            this.unsupported = unsupported;
        }

        static ParsedAnswer ok(String answer, String format) {
            return new ParsedAnswer(answer, format, "", false);
        }

        static ParsedAnswer missing(String format, String missing, boolean unsupported) {
            return new ParsedAnswer("", format, missing, unsupported);
        }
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
