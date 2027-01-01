package io.github.adkimsm.up366.hook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * In-memory snapshot of the question set that is currently open in the target app. It carries the
 * parsed question stems and option contents needed by the injected panel to render
 * {@code <n>. <stem>：<correct option content>} for the current page only.
 *
 * <p>This is deliberately transient: question stems and option contents never reach
 * {@link AnswerStore} or Logcat. The snapshot is rebuilt on every parse, so revisiting a page
 * regenerates it.
 */
final class CurrentQuestionSet {
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern BLANK_PLACEHOLDER = Pattern.compile("\\{\\{\\d+\\}\\}");
    private static final Pattern BLANK_BEFORE_WORD = Pattern.compile("___([A-Za-z0-9\\u4e00-\\u9fa5])");

    private static volatile Snapshot current;

    private CurrentQuestionSet() {}

    static Snapshot snapshot() {
        return current;
    }

    static void update(PackageIdentity identity, List<QuestionModel> roots) {
        publish(build(identity, roots));
    }

    static void publish(Snapshot snapshot) {
        current = snapshot;
    }

    static Snapshot build(PackageIdentity identity, List<QuestionModel> roots) {
        return build(identity, roots, false);
    }

    static Snapshot build(PackageIdentity identity, List<QuestionModel> roots, boolean commonAnswer) {
        PackageIdentity safe = identity == null
                ? new PackageIdentity("", "", "", "") : identity;
        List<Group> groups = new ArrayList<>();
        if (roots != null) {
            for (QuestionModel root : roots) addRoot(root, groups);
        }
        return new Snapshot(safe.packageVersion, safe.bookId, safe.chapterId, safe.pageId,
                System.currentTimeMillis(), groups, commonAnswer);
    }

    private static void addRoot(QuestionModel root, List<Group> groups) {
        if (root == null) return;
        if (root.questionType == 99 || !root.children.isEmpty()) {
            List<Item> items = new ArrayList<>();
            for (QuestionModel child : root.children) collectLeaves(child, items);
            groups.add(new Group(root.questionText, items));
            return;
        }
        List<Item> items = new ArrayList<>();
        collectLeaves(root, items);
        groups.add(new Group("", items));
    }

    private static void collectLeaves(QuestionModel question, List<Item> out) {
        if (question == null) return;
        if (question.questionType == 99 && !question.children.isEmpty()) {
            for (QuestionModel child : question.children) collectLeaves(child, out);
            return;
        }
        if (!question.options.isEmpty() || question.answerText.length() > 0
                || question.questionType == XmlQuestionPackage.TYPE_FILL_BLANK
                || question.questionType == XmlQuestionPackage.TYPE_JUDGE
                || question.questionType == XmlQuestionPackage.TYPE_M_CHOOSE_N
                || XmlQuestionPackage.isTextAnswerType(question.questionType)) {
            out.add(toItem(question));
        }
        for (QuestionModel child : question.children) collectLeaves(child, out);
    }

    private static Item toItem(QuestionModel question) {
        return new Item(question.questionId, question.elementId, question.questionType,
                question.questionText, question.answerText, question.options);
    }

    /**
     * {@code question_id -> answer_text} for the current snapshot, used by the optional auto-fill.
     * Entries without a usable answer are skipped; the values never leave the target process.
     */
    static java.util.Map<String, String> answers() {
        return answers(current);
    }

    static java.util.Map<String, String> answers(Snapshot snapshot) {
        java.util.Map<String, String> result = new java.util.LinkedHashMap<>();
        if (snapshot == null) return result;
        for (Group group : snapshot.groups) {
            for (Item item : group.items) {
                if (item.questionId.length() == 0 || item.answerValue.length() == 0) continue;
                result.put(item.questionId, item.answerValue);
            }
        }
        return result;
    }

    static Snapshot snapshotForAutomation() {
        Snapshot snapshot = current;
        return snapshot == null || snapshot.commonAnswer ? null : snapshot;
    }

    /** Renders the material group headers plus the numbered {@code 题干：选项内容} lines. */
    static List<String> renderAnswerLines(Snapshot snapshot) {
        List<String> lines = new ArrayList<>();
        if (snapshot == null) return lines;
        int number = 1;
        for (Group group : snapshot.groups) {
            String material = clean(group.materialText);
            if (material.length() > 0) lines.add("【" + material + "】");
            for (Item item : group.items) {
                String stem = clean(item.questionText);
                if (stem.length() == 0) stem = "第 " + number + " 题";
                lines.add(number + ". " + stem + "：" + clean(answerDisplay(item)));
                number++;
            }
        }
        if (lines.isEmpty()) lines.add("（当前套题未解析到可显示的答案）");
        return lines;
    }

    /** Resolves an answer to the correct option content when possible, otherwise falls back. */
    static String answerDisplay(Item item) {
        if (item == null) return "（无答案）";
        String value = item.answerValue == null ? "" : item.answerValue.trim();
        if (value.length() == 0) return "（无答案）";
        if (!item.options.isEmpty()) {
            String[] parts = value.split(",");
            List<String> contents = new ArrayList<>();
            boolean resolved = true;
            for (String part : parts) {
                String content = lookup(item.options, part.trim());
                if (content == null) {
                    resolved = false;
                    break;
                }
                if (content.length() > 0) contents.add(content);
            }
            if (resolved && !contents.isEmpty()) return join(contents, "、");
            return value;
        }
        String structured = formatStructuredBlank(value);
        if (structured != null) return structured;
        if (XmlQuestionPackage.isTextAnswerType(item.questionType)) {
            return formatTextAlternatives(value);
        }
        if (item.questionType == XmlQuestionPackage.TYPE_FILL_BLANK
                || item.questionType == XmlQuestionPackage.TYPE_JUDGE
                || (item.questionType > 0 && item.questionType != XmlQuestionPackage.TYPE_SINGLE_CHOICE
                && item.questionType != XmlQuestionPackage.TYPE_MULTI_CHOICE)) {
            return value;
        }
        if (value.indexOf(',') >= 0) return value.replace(",", " -> ");
        return AnswerFormatter.mask(value);
    }

    private static String formatTextAlternatives(String value) {
        if (value == null || value.indexOf('|') < 0) return value == null ? "" : value;
        String[] parts = value.split("\\|+");
        List<String> nonEmpty = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) nonEmpty.add(trimmed);
        }
        return nonEmpty.isEmpty() ? value : join(nonEmpty, " | ");
    }

    private static String formatStructuredBlank(String value) {
        if (value == null || value.length() < 2 || value.charAt(0) != '[') return null;
        try {
            JSONArray array = new JSONArray(value);
            if (array.length() == 0) return null;
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null || !obj.has("answer")) return null;
                String answer = obj.optString("answer", "").trim();
                if (answer.isEmpty()) continue;
                String id = obj.optString("id", "").trim();
                if (array.length() == 1 && (id.isEmpty() || "1".equals(id))) {
                    parts.add(answer);
                } else {
                    parts.add("(" + (id.isEmpty() ? Integer.toString(i + 1) : id) + ") " + answer);
                }
            }
            return parts.isEmpty() ? null : join(parts, "；");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String lookup(List<QuestionModel.OptionModel> options, String id) {
        for (QuestionModel.OptionModel option : options) {
            if (option.id.equalsIgnoreCase(id)) return option.content;
        }
        return null;
    }

    static String clean(String text) {
        if (text == null) return "";
        String value = TAG.matcher(text).replaceAll(" ");
        value = value.replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&ldquo;", "“").replace("&rdquo;", "”")
                .replace("&mdash;", "—").replace("&middot;", "·");
        value = BLANK_PLACEHOLDER.matcher(value).replaceAll("___");
        value = BLANK_BEFORE_WORD.matcher(value).replaceAll("___ $1");
        return value.replaceAll("\\s+", " ").trim();
    }

    private static String join(List<String> values, String separator) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (builder.length() > 0) builder.append(separator);
            builder.append(value);
        }
        return builder.toString();
    }

    /** Immutable snapshot of the current page's displayable questions. */
    static final class Snapshot {
        final String packageVersion;
        final String bookId;
        final String chapterId;
        final String pageId;
        final long builtAt;
        final List<Group> groups;
        // XML papers use the common-answer adapter; legacy fast-forward remains separate.
        final boolean commonAnswer;

        Snapshot(String packageVersion, String bookId, String chapterId, String pageId,
                 long builtAt, List<Group> groups, boolean commonAnswer) {
            this.packageVersion = packageVersion == null ? "" : packageVersion;
            this.bookId = bookId == null ? "" : bookId;
            this.chapterId = chapterId == null ? "" : chapterId;
            this.pageId = pageId == null ? "" : pageId;
            this.builtAt = builtAt;
            this.groups = Collections.unmodifiableList(new ArrayList<>(groups));
            this.commonAnswer = commonAnswer;
        }

        int itemCount() {
            int count = 0;
            for (Group group : groups) count += group.items.size();
            return count;
        }

        boolean isEmpty() {
            return itemCount() == 0;
        }
    }

    static final class Group {
        final String materialText;
        final List<Item> items;

        Group(String materialText, List<Item> items) {
            this.materialText = materialText == null ? "" : materialText;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    static final class Item {
        final String questionId;
        final String elementId;
        final int questionType;
        final String questionText;
        final String answerValue;
        final List<QuestionModel.OptionModel> options;

        Item(String questionId, String elementId, String questionText, String answerValue,
             List<QuestionModel.OptionModel> options) {
            this(questionId, elementId, -1, questionText, answerValue, options);
        }

        Item(String questionId, String elementId, int questionType, String questionText,
             String answerValue, List<QuestionModel.OptionModel> options) {
            this.questionId = questionId == null ? "" : questionId;
            this.elementId = elementId == null ? "" : elementId;
            this.questionType = questionType;
            this.questionText = questionText == null ? "" : questionText;
            this.answerValue = answerValue == null ? "" : answerValue;
            this.options = Collections.unmodifiableList(new ArrayList<>(options));
        }
    }
}
