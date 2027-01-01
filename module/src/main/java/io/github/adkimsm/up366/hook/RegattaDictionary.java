package io.github.adkimsm.up366.hook;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline English-Chinese dictionary matcher for AutoBoat (百舸争流 v2 server-graded protocol).
 *
 * <p>Uses the host app's own bundled {@code UP366-DICTIONARY} SQLite database ({@code ed.db})
 * opened strictly read-only, plus a persisted LRU learned cache ({@code regatta_learned.json}).
 * Supports slash-separated headwords (e.g. {@code kilogram/kilo}, {@code metre/meter}), tiered
 * core-vs-parenthetical Chinese scoring, HTML entity/tag stripping, stop-character filtering,
 * 2-hop offline synonym bridging, and POS-alignment tie-breaking. Pure matching/serialization
 * helpers are free of Android dependencies so they can be unit-tested directly on the JVM.
 */
final class RegattaDictionary {

    static final class MatchResult {
        final int index;
        final int score;
        final int secondScore;
        final String source;

        MatchResult(int index, int score, String source) {
            this(index, score, 0, source);
        }

        MatchResult(int index, int score, int secondScore, String source) {
            this.index = index;
            this.score = score;
            this.secondScore = secondScore;
            this.source = source;
        }
    }

    private static final int MAX_LEARNED = 4096;
    private static final long MIN_DB_BYTES = 65_536L;
    private static final long RESCAN_COOLDOWN_MS = 30_000L;
    private static final long SAVE_DEBOUNCE_MS = 2_000L;
    private static final String LEARNED_DIR = "up366";
    private static final String LEARNED_FILE = "regatta_learned.json";

    private static final Pattern HTML_ENTITY_RE = Pattern.compile(
            "&(?:#\\d+|#x[0-9a-fA-F]+|amp|lt|gt|nbsp|quot|apos);");
    private static final Pattern ANGLE_TAG_RE = Pattern.compile(
            "<[^>\\n]{1,24}>|<[\\u4e00-\\u9fff]{1,6}(?=[\\u4e00-\\u9fff])");
    private static final Pattern POS_TOKEN_RE = Pattern.compile(
            "(?i)\\b(vt|vi|v|n|adj|adv|prep|conj|pron|art|num|int|aux|abbr|pl|modal|det"
                    + "|indefinite\\s+article|definite\\s+article|exclamation)\\b\\.?");
    private static final Pattern PAREN_CONTENT_RE = Pattern.compile(
            "[（(][^）)]*[）)]|\\[[^\\]]*\\]|【[^】]*】");
    private static final Pattern SAFE_FUSED_PAREN_RE = Pattern.compile(
            "([\\u4e00-\\u9fff])[（(]([^）)、，,；;/\\s]{1,4})[）)]"
                    + "|[（(]([^）)、，,；;/\\s]{1,4})[）)]([\\u4e00-\\u9fff])");
    private static final Pattern SPLIT_RE = Pattern.compile(
            "[，,；;、。！？/\\s|·~～：:《》“”\"'a-zA-Z0-9.\\-…&<>\\[\\]()（）【】]+");
    private static final Pattern WHITESPACE_RE = Pattern.compile("\\s+");
    private static final Pattern QUERY_PAREN_RE = Pattern.compile("\\s*\\(([^)]*)\\)\\s*");

    /** High-frequency Chinese function/stop characters that should not drive fuzzy char matches. */
    private static final Set<Character> STOP_CJK = buildStopCjk();

    private static final Map<String, String> LEARNED = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_LEARNED;
                }
            });

    private static final Object DB_LOCK = new Object();
    private static final Object LEARNED_IO_LOCK = new Object();
    private static volatile File cachedDbFile;
    private static volatile SQLiteDatabase cachedDb;
    private static volatile long lastScanAtMs;
    private static volatile boolean loggedInit;
    private static volatile boolean learnedLoaded;
    private static volatile long lastSaveAtMs;

    private RegattaDictionary() {}

    private static Set<Character> buildStopCjk() {
        String chars = "的地得了着过一不在有是为与和或及等之于以把被使让令向对从中上下人物事某作做成出来去到个种些性化者儿子很更最把给从往按就也都要可会能";
        Set<Character> set = new HashSet<>(chars.length() * 2);
        for (int i = 0; i < chars.length(); i++) set.add(chars.charAt(i));
        return Collections.unmodifiableSet(set);
    }

    /** Pre-warms {@code ed.db} discovery and persisted learned cache on a background thread. */
    static void warmUp(Context context) {
        if (context == null) return;
        ensureLearnedLoaded(context);
        openDatabase(context);
    }

    /** Records a confirmed word-to-meaning pair in memory (for tests / non-persisted callers). */
    static void learn(String questionText, String meaning) {
        learn(null, questionText, meaning);
    }

    /** Records a confirmed word-to-meaning pair and persists it lazily to app-private storage. */
    static void learn(Context context, String questionText, String meaning) {
        if (context != null) ensureLearnedLoaded(context);
        String key = normalizeWord(questionText);
        if (key.isEmpty() || meaning == null) return;
        String trimmed = meaning.trim();
        if (trimmed.isEmpty()) return;
        boolean changed = false;
        synchronized (LEARNED) {
            String existing = LEARNED.get(key);
            if (existing == null || existing.isEmpty()) {
                LEARNED.put(key, trimmed);
                changed = true;
            } else if (!existing.contains(trimmed)) {
                LEARNED.put(key, existing + "；" + trimmed);
                changed = true;
            }
        }
        if (changed && context != null) {
            saveLearnedDebounced(context);
        }
    }

    /** Resolves the best matching option index for {@code questionText} among {@code options}. */
    static MatchResult resolve(Context context, String questionText, List<String> options) {
        if (questionText == null || options == null || options.isEmpty()) {
            return new MatchResult(-1, 0, 0, "empty");
        }
        String q = questionText.trim();
        if (q.isEmpty()) return new MatchResult(-1, 0, 0, "empty");

        ensureLearnedLoaded(context);

        // 1. Check persisted + in-session learned cache first.
        String learnedMeaning = lookupLearned(q);
        if (learnedMeaning != null && !learnedMeaning.isEmpty()) {
            MatchResult hit = chooseOption(options, Collections.singletonList(learnedMeaning), "learned");
            if (hit.index >= 0) return hit;
        }

        // 2. Open the host app's local ed.db read-only.
        SQLiteDatabase db = openDatabase(context);
        if (db == null) {
            return new MatchResult(-1, 0, 0, "no_db");
        }

        try {
            boolean questionIsCjk = containsCjk(q);
            boolean optionsLookEnglish = !options.isEmpty() && !containsCjk(options.get(0));
            if (questionIsCjk && optionsLookEnglish) {
                return resolveReverse(db, q, options);
            }

            // 3. Collect paraphrases across slash/paren split parts (e.g. "kilogram/kilo", "metre/meter").
            List<String> parts = splitQueryParts(q);
            List<String> allInfoParas = new ArrayList<>();
            List<Long> allEntryIds = new ArrayList<>();

            // 3a. Fast indexed exact lookup for all query parts.
            for (String part : parts) {
                collectEntryInfo(db, part, false, allEntryIds, allInfoParas);
            }
            if (!allInfoParas.isEmpty()) {
                MatchResult fast = chooseOption(options, allInfoParas, "ed_db");
                if (fast.index >= 0 && fast.score >= 2000) return fast;
            }

            // 3b. Inflection/variant table (ed_entry_trans) lookup.
            if (allEntryIds.isEmpty()) {
                for (String part : parts) {
                    collectEntryInfo(db, part, true, allEntryIds, allInfoParas);
                }
            }

            // 3c. Morphological, hyphen, UK/US spelling variants.
            if (allEntryIds.isEmpty()) {
                for (String part : parts) {
                    for (String variant : candidateWordVariants(part)) {
                        collectEntryInfo(db, variant, false, allEntryIds, allInfoParas);
                        if (allEntryIds.isEmpty()) {
                            collectEntryInfo(db, variant, true, allEntryIds, allInfoParas);
                        }
                        if (!allEntryIds.isEmpty()) break;
                    }
                    if (!allEntryIds.isEmpty()) break;
                }
            }

            // 3d. Slash entries and phrase (paren / sb / sth) entries in ed.db.
            if (allEntryIds.isEmpty()) {
                for (String part : parts) {
                    collectSlashAndPhraseInfo(db, part, allEntryIds, allInfoParas);
                }
            }

            // Append per-sense ed_entry_prop rows for all matched entry_ids before scoring.
            List<String> fullParas = new ArrayList<>(allInfoParas);
            if (!allEntryIds.isEmpty()) {
                appendPropParaphrases(db, allEntryIds, fullParas);
            }

            if (!fullParas.isEmpty()) {
                String src = parts.size() > 1 ? "ed_db_split" : "ed_db";
                MatchResult direct = chooseOption(options, fullParas, src);
                if (direct.index >= 0 && direct.score >= 20) return direct;

                // 4. 2-hop synonym bridge inside ed.db (e.g. actually -> 实际上/事实上 -> in truth -> 的确).
                MatchResult twoHop = resolveTwoHopSynonyms(db, fullParas, options);
                if (twoHop.index >= 0) return twoHop;

                // 4b. Weak stop-char/affix tie-breaker (e.g. deserve->值得, photographer->拍照者, awesome->令人惊叹的).
                if (direct.index >= 0) return direct;

                // 5. POS-alignment final tie-breaker (e.g. adv. vs n.).
                MatchResult posMatch = resolveByPosAlignment(db, fullParas, options);
                if (posMatch.index >= 0) return posMatch;

                return new MatchResult(-1, direct.score, direct.secondScore, "miss_scored");
            }

            return new MatchResult(-1, 0, 0, "miss");
        } catch (Throwable error) {
            LogSink.error("auto_boat_dict_query", error);
            return new MatchResult(-1, 0, 0, "error");
        }
    }

    private static String lookupLearned(String q) {
        String direct = LEARNED.get(normalizeWord(q));
        if (direct != null && !direct.isEmpty()) return direct;
        List<String> parts = splitQueryParts(q);
        if (parts.size() > 1) {
            StringBuilder merged = new StringBuilder();
            for (String part : parts) {
                String hit = LEARNED.get(normalizeWord(part));
                if (hit != null && !hit.isEmpty()) {
                    if (merged.length() > 0) merged.append('；');
                    merged.append(hit);
                }
            }
            if (merged.length() > 0) return merged.toString();
        }
        return null;
    }

    private static MatchResult resolveTwoHopSynonyms(SQLiteDatabase db,
                                                     List<String> sourceParas,
                                                     List<String> options) {
        List<String> coreTokens = collectCoreTokensForBridge(sourceParas, 6);
        if (coreTokens.isEmpty()) return new MatchResult(-1, 0, 0, "miss");

        List<String> neighborParas = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String tok : coreTokens) {
            Cursor c = null;
            try {
                c = db.rawQuery(
                        "SELECT paraphrase FROM ed_entryinfo WHERE paraphrase LIKE ? LIMIT 30",
                        new String[]{"%" + tok + "%"});
                while (c.moveToNext()) {
                    String p = c.getString(0);
                    if (p != null && !p.isEmpty() && seen.add(p)) {
                        neighborParas.add(p);
                    }
                }
            } finally {
                if (c != null) c.close();
            }
        }
        if (neighborParas.isEmpty()) return new MatchResult(-1, 0, 0, "miss");
        return chooseOptionFromNeighbors(options, neighborParas, "ed_db_2hop");
    }

    /**
     * Scores options against 2-hop neighbor paraphrases by counting how many neighbors contain each
     * option's core Chinese token (preferring strong core token matches, ignoring weak char overlap).
     */
    static MatchResult chooseOptionFromNeighbors(List<String> options,
                                                 List<String> neighborParas,
                                                 String source) {
        if (options == null || options.isEmpty() || neighborParas == null || neighborParas.isEmpty()) {
            return new MatchResult(-1, 0, 0, "miss");
        }
        int bestIdx = -1;
        int bestScore = 0;
        int secondBest = 0;
        for (int i = 0; i < options.size(); i++) {
            int votes = 0;
            int maxSingle = 0;
            for (String np : neighborParas) {
                int s = scoreOption(options.get(i), Collections.singletonList(np));
                if (s >= 900) {
                    votes++;
                    if (s > maxSingle) maxSingle = s;
                }
            }
            int total = votes > 0 ? votes * 1000 + maxSingle : 0;
            if (total > bestScore) {
                secondBest = bestScore;
                bestScore = total;
                bestIdx = i;
            } else if (total > secondBest) {
                secondBest = total;
            }
        }
        if (bestIdx >= 0 && bestScore > secondBest) {
            return new MatchResult(bestIdx, bestScore, secondBest, source);
        }
        return new MatchResult(-1, bestScore, secondBest, "miss");
    }

    private static MatchResult resolveByPosAlignment(SQLiteDatabase db,
                                                     List<String> sourceParas,
                                                     List<String> options) {
        Set<String> targetPos = extractPosTags(sourceParas);
        if (targetPos.isEmpty()) return new MatchResult(-1, 0, 0, "miss");

        int bestIdx = -1;
        int bestScore = 0;
        int secondBest = 0;
        for (int i = 0; i < options.size(); i++) {
            Extracted opt = extractChinese(options.get(i));
            String primary = pickLongestToken(opt.coreTokens);
            if (primary.isEmpty()) continue;

            int matchedEntries = 0;
            int totalEntries = 0;
            Cursor c = null;
            try {
                c = db.rawQuery(
                        "SELECT paraphrase FROM ed_entryinfo WHERE paraphrase LIKE ? LIMIT 25",
                        new String[]{"%" + primary + "%"});
                while (c.moveToNext()) {
                    String p = c.getString(0);
                    if (p == null || p.isEmpty()) continue;
                    // Only count entries where primary actually appears in core tokens.
                    if (scoreOption(primary, Collections.singletonList(p)) < 900) continue;
                    Set<String> entryPos = extractPosTags(Collections.singletonList(p));
                    if (entryPos.isEmpty()) continue;
                    totalEntries++;
                    for (String pos : entryPos) {
                        if (targetPos.contains(pos)) {
                            matchedEntries++;
                            break;
                        }
                    }
                }
            } finally {
                if (c != null) c.close();
            }
            int score = totalEntries > 0 ? (matchedEntries * 100) / totalEntries : 0;
            if (score > bestScore) {
                secondBest = bestScore;
                bestScore = score;
                bestIdx = i;
            } else if (score > secondBest) {
                secondBest = score;
            }
        }
        // Only accept POS tie-breaker when one option clearly aligns (>=50% & ahead by >=30 pts).
        if (bestIdx >= 0 && bestScore >= 50 && bestScore - secondBest >= 30) {
            return new MatchResult(bestIdx, bestScore, secondBest, "ed_db_pos");
        }
        return new MatchResult(-1, bestScore, secondBest, "miss");
    }

    private static MatchResult resolveReverse(SQLiteDatabase db, String chineseQuestion,
                                              List<String> englishOptions) {
        int bestIdx = -1;
        int bestScore = 0;
        int secondBest = 0;
        for (int i = 0; i < englishOptions.size(); i++) {
            String opt = englishOptions.get(i);
            if (opt == null || opt.trim().isEmpty()) continue;
            List<Long> ids = new ArrayList<>();
            List<String> paras = new ArrayList<>();
            for (String part : splitQueryParts(opt.trim())) {
                collectEntryInfo(db, part, false, ids, paras);
                if (ids.isEmpty()) collectEntryInfo(db, part, true, ids, paras);
            }
            if (!ids.isEmpty()) appendPropParaphrases(db, ids, paras);
            int s = scoreOption(chineseQuestion, paras);
            if (s > bestScore) {
                secondBest = bestScore;
                bestScore = s;
                bestIdx = i;
            } else if (s > secondBest) {
                secondBest = s;
            }
        }
        if (bestIdx >= 0 && bestScore > secondBest) {
            return new MatchResult(bestIdx, bestScore, secondBest, "ed_db_reverse");
        }
        return new MatchResult(-1, bestScore, secondBest, "miss");
    }

    private static void collectEntryInfo(SQLiteDatabase db, String word, boolean viaTrans,
                                         List<Long> entryIds, List<String> paraphrases) {
        if (word == null || word.isEmpty()) return;
        if (!viaTrans) {
            // Fast indexed lookup using ix_entry (BINARY collation).
            int before = entryIds.size();
            runEntryQuery(db,
                    "SELECT entry_id, paraphrase FROM ed_entryinfo WHERE entry = ? LIMIT 12",
                    new String[]{word}, entryIds, paraphrases);
            String lower = word.toLowerCase(Locale.US);
            if (entryIds.size() == before && !lower.equals(word)) {
                runEntryQuery(db,
                        "SELECT entry_id, paraphrase FROM ed_entryinfo WHERE entry = ? LIMIT 12",
                        new String[]{lower}, entryIds, paraphrases);
            }
            if (entryIds.size() == before) {
                runEntryQuery(db,
                        "SELECT entry_id, paraphrase FROM ed_entryinfo WHERE entry = ? COLLATE NOCASE LIMIT 12",
                        new String[]{word}, entryIds, paraphrases);
            }
        } else {
            runEntryQuery(db,
                    "SELECT a.entry_id, a.paraphrase FROM ed_entryinfo a "
                            + "JOIN ed_entry_trans t ON a.entry_id = t.entry_id "
                            + "WHERE t.entry_trans = ? COLLATE NOCASE LIMIT 12",
                    new String[]{word}, entryIds, paraphrases);
        }
    }

    private static void collectSlashAndPhraseInfo(SQLiteDatabase db, String word,
                                                  List<Long> entryIds, List<String> paraphrases) {
        if (word == null || word.isEmpty()) return;
        // 1. Slash entries: "a / an", "be / am / are / is", "be/fall prey to sth"
        runEntryQuery(db,
                "SELECT entry_id, paraphrase FROM ed_entryinfo "
                        + "WHERE entry LIKE ? COLLATE NOCASE "
                        + "OR entry LIKE ? COLLATE NOCASE "
                        + "OR entry LIKE ? COLLATE NOCASE "
                        + "OR entry LIKE ? COLLATE NOCASE "
                        + "OR entry LIKE ? COLLATE NOCASE LIMIT 10",
                new String[]{
                        word + " /%",
                        word + "/%",
                        "%/ " + word,
                        "%/" + word,
                        "%/ " + word + " /%"
                },
                entryIds, paraphrases);
        if (!entryIds.isEmpty()) return;

        // 2. Phrases with sb/sth suffix (e.g. "lean on" -> "lean on sb/sth")
        if (word.contains(" ")) {
            runEntryQuery(db,
                    "SELECT entry_id, paraphrase FROM ed_entryinfo "
                            + "WHERE entry LIKE ? COLLATE NOCASE "
                            + "OR entry LIKE ? COLLATE NOCASE "
                            + "OR entry LIKE ? COLLATE NOCASE LIMIT 8",
                    new String[]{
                            word + " sb%",
                            word + " sth%",
                            word + " someone%"
                    },
                    entryIds, paraphrases);
            if (!entryIds.isEmpty()) return;

            // 3. Parenthetical optional words inside phrase (e.g. "on the air" -> "on (the) air")
            String[] words = WHITESPACE_RE.split(word);
            if (words.length >= 3) {
                String pattern = words[0] + " (%)" + " " + words[words.length - 1];
                runEntryQuery(db,
                        "SELECT entry_id, paraphrase FROM ed_entryinfo "
                                + "WHERE entry LIKE ? COLLATE NOCASE LIMIT 8",
                        new String[]{pattern}, entryIds, paraphrases);
            }
        }
    }

    private static void runEntryQuery(SQLiteDatabase db, String sql, String[] args,
                                      List<Long> entryIds, List<String> paraphrases) {
        Cursor c = null;
        try {
            c = db.rawQuery(sql, args);
            while (c.moveToNext()) {
                long id = c.getLong(0);
                if (!entryIds.contains(id)) entryIds.add(id);
                String p = c.getString(1);
                if (p != null && !p.isEmpty() && !paraphrases.contains(p)) {
                    paraphrases.add(p);
                }
            }
        } finally {
            if (c != null) c.close();
        }
    }

    private static void appendPropParaphrases(SQLiteDatabase db, List<Long> entryIds,
                                              List<String> out) {
        int limit = Math.min(entryIds.size(), 16);
        StringBuilder sb = new StringBuilder();
        String[] args = new String[limit];
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(',');
            sb.append('?');
            args[i] = Long.toString(entryIds.get(i));
        }
        Cursor c = null;
        try {
            c = db.rawQuery(
                    "SELECT paraphrase FROM ed_entry_prop WHERE entry_id IN (" + sb + ") LIMIT 50",
                    args);
            while (c.moveToNext()) {
                String p = c.getString(0);
                if (p != null && !p.isEmpty() && !out.contains(p)) out.add(p);
            }
        } finally {
            if (c != null) c.close();
        }
    }

    // ------------------------------------------------------------------ persistence

    private static void ensureLearnedLoaded(Context context) {
        if (learnedLoaded || context == null) return;
        synchronized (LEARNED_IO_LOCK) {
            if (learnedLoaded) return;
            learnedLoaded = true;
            try {
                File file = learnedFile(context);
                if (file == null || !file.isFile() || !file.canRead()) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) sb.append(line).append('\n');
                }
                Map<String, String> parsed = parseLearnedJson(sb.toString());
                synchronized (LEARNED) {
                    for (Map.Entry<String, String> entry : parsed.entrySet()) {
                        if (!LEARNED.containsKey(entry.getKey())) {
                            LEARNED.put(entry.getKey(), entry.getValue());
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Corrupt or unreadable cache must never affect answering.
            }
        }
    }

    private static void saveLearnedDebounced(Context context) {
        long now = System.currentTimeMillis();
        if (now - lastSaveAtMs < SAVE_DEBOUNCE_MS) return;
        synchronized (LEARNED_IO_LOCK) {
            if (now - lastSaveAtMs < SAVE_DEBOUNCE_MS) return;
            lastSaveAtMs = now;
            try {
                File file = learnedFile(context);
                if (file == null) return;
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                Map<String, String> snapshot;
                synchronized (LEARNED) {
                    snapshot = new LinkedHashMap<>(LEARNED);
                }
                String payload = serializeLearnedJson(snapshot);
                File tmp = new File(file.getParentFile(), LEARNED_FILE + ".tmp");
                try (OutputStreamWriter writer = new OutputStreamWriter(
                        new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                    writer.write(payload);
                }
                if (!tmp.renameTo(file)) {
                    try (OutputStreamWriter writer = new OutputStreamWriter(
                            new FileOutputStream(file), StandardCharsets.UTF_8)) {
                        writer.write(payload);
                    }
                    tmp.delete();
                }
            } catch (Throwable ignored) {
                // Persistence is best-effort.
            }
        }
    }

    private static File learnedFile(Context context) {
        try {
            File filesDir = context.getFilesDir();
            if (filesDir == null) return null;
            return new File(new File(filesDir, LEARNED_DIR), LEARNED_FILE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Pure-Java JSON serializer for the persisted learned map (unit-tested on JVM). */
    static String serializeLearnedJson(Map<String, String> entries) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        if (entries != null) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, e.getKey());
                sb.append(':');
                appendJsonString(sb, e.getValue());
            }
        }
        sb.append('}');
        return sb.toString();
    }

    /** Pure-Java parser for flat string-to-string JSON objects written by {@link #serializeLearnedJson}. */
    static Map<String, String> parseLearnedJson(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null) return out;
        int n = json.length();
        int i = 0;
        while (i < n && json.charAt(i) != '{') i++;
        if (i >= n) return out;
        i++;
        while (i < n) {
            while (i < n && (Character.isWhitespace(json.charAt(i)) || json.charAt(i) == ',')) i++;
            if (i >= n || json.charAt(i) == '}') break;
            if (json.charAt(i) != '"') break;
            int[] next = {i};
            String key = readJsonString(json, next);
            i = next[0];
            while (i < n && Character.isWhitespace(json.charAt(i))) i++;
            if (i >= n || json.charAt(i) != ':') break;
            i++;
            while (i < n && Character.isWhitespace(json.charAt(i))) i++;
            if (i >= n || json.charAt(i) != '"') break;
            next[0] = i;
            String val = readJsonString(json, next);
            i = next[0];
            if (!key.isEmpty() && !val.isEmpty()) out.put(key, val);
        }
        return out;
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (ch < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    else sb.append(ch);
                    break;
            }
        }
        sb.append('"');
    }

    private static String readJsonString(String json, int[] pos) {
        int i = pos[0] + 1;
        int n = json.length();
        StringBuilder sb = new StringBuilder();
        while (i < n) {
            char ch = json.charAt(i++);
            if (ch == '"') {
                pos[0] = i;
                return sb.toString();
            }
            if (ch == '\\' && i < n) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 <= n) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {}
                        }
                        break;
                    default: sb.append(esc); break;
                }
            } else {
                sb.append(ch);
            }
        }
        pos[0] = n;
        return sb.toString();
    }

    // ------------------------------------------------------------------ database discovery

    private static SQLiteDatabase openDatabase(Context context) {
        if (context == null) return null;
        synchronized (DB_LOCK) {
            if (cachedDb != null && cachedDb.isOpen()) {
                return cachedDb;
            }
            File file = cachedDbFile;
            if (file == null || !file.isFile() || !file.canRead()) {
                long now = System.currentTimeMillis();
                if (now - lastScanAtMs < RESCAN_COOLDOWN_MS && lastScanAtMs > 0) {
                    return null;
                }
                lastScanAtMs = now;
                file = findDatabaseFile(context);
                cachedDbFile = file;
                if (!loggedInit || file != null) {
                    loggedInit = true;
                    LogSink.event("auto_boat_dict_init",
                            "found", Boolean.toString(file != null),
                            "size_bytes", file != null ? Long.toString(file.length()) : "0",
                            "parent", file != null && file.getParentFile() != null
                                    ? file.getParentFile().getName() : "");
                }
            }
            if (file == null) return null;
            try {
                cachedDb = SQLiteDatabase.openDatabase(
                        file.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                return cachedDb;
            } catch (Throwable error) {
                LogSink.error("auto_boat_dict_open", error);
                cachedDb = null;
                return null;
            }
        }
    }

    private static File findDatabaseFile(Context context) {
        List<File> roots = new ArrayList<>();
        try {
            File filesDir = context.getFilesDir();
            if (filesDir != null) roots.add(filesDir);
        } catch (Throwable ignored) {}
        try {
            File dbPath = context.getDatabasePath("ed.db");
            if (dbPath != null) {
                if (isUsableDb(dbPath)) return dbPath;
                if (dbPath.getParentFile() != null) roots.add(dbPath.getParentFile());
            }
        } catch (Throwable ignored) {}
        try {
            File dataDir = context.getDataDir();
            if (dataDir != null) roots.add(dataDir);
        } catch (Throwable ignored) {}
        try {
            File extFiles = context.getExternalFilesDir(null);
            if (extFiles != null) roots.add(extFiles);
        } catch (Throwable ignored) {}
        try {
            File cacheDir = context.getCacheDir();
            if (cacheDir != null) roots.add(cacheDir);
        } catch (Throwable ignored) {}

        for (File root : roots) {
            File found = scanForEdDb(root, 0, 6);
            if (found != null) return found;
        }
        return null;
    }

    private static File scanForEdDb(File dir, int depth, int maxDepth) {
        if (dir == null || depth > maxDepth || !dir.isDirectory()) return null;
        File direct = new File(dir, "ed.db");
        if (isUsableDb(direct)) return direct;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File child : children) {
            if (child == null) continue;
            if (child.isFile()) {
                if ("ed.db".equalsIgnoreCase(child.getName()) && isUsableDb(child)) {
                    return child;
                }
            } else if (child.isDirectory() && depth < maxDepth) {
                String name = child.getName();
                if (name.startsWith(".") || "WebView".equalsIgnoreCase(name)
                        || "app_webview".equalsIgnoreCase(name)
                        || "code_cache".equalsIgnoreCase(name)
                        || "no_backup".equalsIgnoreCase(name)
                        || "shared_prefs".equalsIgnoreCase(name)
                        || "lib".equalsIgnoreCase(name)) {
                    continue;
                }
                File nested = scanForEdDb(child, depth + 1, maxDepth);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static boolean isUsableDb(File file) {
        return file != null && file.isFile() && file.canRead() && file.length() >= MIN_DB_BYTES;
    }

    // ------------------------------------------------------------------ pure matching helpers

    static String normalizeWord(String text) {
        if (text == null) return "";
        String trimmed = WHITESPACE_RE.matcher(text.trim()).replaceAll(" ");
        return trimmed.toLowerCase(Locale.US);
    }

    static boolean containsCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            if (isCjk(text.charAt(i))) return true;
        }
        return false;
    }

    /**
     * Splits slash-separated headwords (e.g. {@code kilogram/kilo}, {@code metre/meter}) and
     * parenthetical optional forms (e.g. {@code on (the) air}) into distinct lookup queries.
     */
    static List<String> splitQueryParts(String raw) {
        if (raw == null) return Collections.emptyList();
        String trimmed = WHITESPACE_RE.matcher(raw.trim()).replaceAll(" ");
        if (trimmed.isEmpty()) return Collections.emptyList();

        LinkedHashSet<String> parts = new LinkedHashSet<>();
        if (trimmed.indexOf('/') >= 0) {
            String[] segs = trimmed.split("/");
            for (String seg : segs) {
                String cleaned = WHITESPACE_RE.matcher(seg.trim()).replaceAll(" ");
                if (!cleaned.isEmpty()) parts.add(cleaned);
            }
            parts.add(trimmed);
        } else {
            parts.add(trimmed);
        }

        if (trimmed.indexOf('(') >= 0 && trimmed.indexOf(')') >= 0) {
            String withoutParen = WHITESPACE_RE.matcher(
                    QUERY_PAREN_RE.matcher(trimmed).replaceAll(" ").trim()).replaceAll(" ");
            String withInner = WHITESPACE_RE.matcher(
                    QUERY_PAREN_RE.matcher(trimmed).replaceAll(" $1 ").trim()).replaceAll(" ");
            if (!withoutParen.isEmpty()) parts.add(withoutParen);
            if (!withInner.isEmpty()) parts.add(withInner);
        }

        return new ArrayList<>(parts);
    }

    static List<String> candidateWordVariants(String raw) {
        String norm = normalizeWord(raw);
        if (norm.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> out = new LinkedHashSet<>();

        // Leading infinitive / article stripping
        if (norm.startsWith("to ") && norm.length() > 3) out.add(norm.substring(3).trim());
        if (norm.startsWith("a ") && norm.length() > 2) out.add(norm.substring(2).trim());
        if (norm.startsWith("an ") && norm.length() > 3) out.add(norm.substring(3).trim());

        // Hyphen <-> space normalization
        if (norm.contains("-")) {
            out.add(norm.replace('-', ' '));
            out.add(norm.replace("-", ""));
        } else if (norm.contains(" ")) {
            out.add(norm.replace(' ', '-'));
        }

        if (!norm.contains(" ")) {
            // UK <-> US spelling equivalents
            addSpellingVariants(norm, out);

            // Inflections: plural, past, progressive, comparative, superlative, adverb
            if (norm.endsWith("ies") && norm.length() > 4) {
                out.add(norm.substring(0, norm.length() - 3) + "y");
            }
            if (norm.endsWith("es") && norm.length() > 3) {
                out.add(norm.substring(0, norm.length() - 2));
            }
            if (norm.endsWith("s") && norm.length() > 3 && !norm.endsWith("ss")) {
                out.add(norm.substring(0, norm.length() - 1));
            }
            if (norm.endsWith("ied") && norm.length() > 4) {
                out.add(norm.substring(0, norm.length() - 3) + "y");
            }
            if (norm.endsWith("ed") && norm.length() > 4) {
                String stem = norm.substring(0, norm.length() - 2);
                out.add(stem);
                out.add(norm.substring(0, norm.length() - 1));
                addUndoubledStem(stem, out);
            }
            if (norm.endsWith("ing") && norm.length() > 5) {
                String stem = norm.substring(0, norm.length() - 3);
                out.add(stem);
                out.add(stem + "e");
                addUndoubledStem(stem, out);
            }
            if (norm.endsWith("ier") && norm.length() > 4) {
                out.add(norm.substring(0, norm.length() - 3) + "y");
            }
            if (norm.endsWith("iest") && norm.length() > 5) {
                out.add(norm.substring(0, norm.length() - 4) + "y");
            }
            if (norm.endsWith("er") && norm.length() > 4) {
                String stem = norm.substring(0, norm.length() - 2);
                out.add(stem);
                out.add(stem + "e");
                addUndoubledStem(stem, out);
            }
            if (norm.endsWith("est") && norm.length() > 5) {
                String stem = norm.substring(0, norm.length() - 3);
                out.add(stem);
                out.add(stem + "e");
                addUndoubledStem(stem, out);
            }
            if (norm.endsWith("ily") && norm.length() > 5) {
                out.add(norm.substring(0, norm.length() - 3) + "y");
            } else if (norm.endsWith("ly") && norm.length() > 4) {
                out.add(norm.substring(0, norm.length() - 2));
            }
        }
        out.remove(norm);
        return new ArrayList<>(out);
    }

    private static void addUndoubledStem(String stem, Set<String> out) {
        if (stem.length() >= 3 && stem.charAt(stem.length() - 1) == stem.charAt(stem.length() - 2)) {
            out.add(stem.substring(0, stem.length() - 1));
        }
    }

    private static void addSpellingVariants(String word, Set<String> out) {
        if (word.endsWith("our") && word.length() > 4) {
            out.add(word.substring(0, word.length() - 3) + "or");
        } else if (word.endsWith("or") && word.length() > 4) {
            out.add(word.substring(0, word.length() - 2) + "our");
        }
        if (word.endsWith("ise") && word.length() > 4) {
            out.add(word.substring(0, word.length() - 3) + "ize");
        } else if (word.endsWith("ize") && word.length() > 4) {
            out.add(word.substring(0, word.length() - 3) + "ise");
        }
        if (word.endsWith("re") && word.length() > 4) {
            out.add(word.substring(0, word.length() - 2) + "er");
        } else if (word.endsWith("er") && word.length() > 4) {
            out.add(word.substring(0, word.length() - 2) + "re");
        }
        if (word.endsWith("ogue") && word.length() > 5) {
            out.add(word.substring(0, word.length() - 4) + "og");
        } else if (word.endsWith("og") && word.length() > 3) {
            out.add(word.substring(0, word.length() - 2) + "ogue");
        }
        if (word.endsWith("ence") && word.length() > 5) {
            out.add(word.substring(0, word.length() - 4) + "ense");
        } else if (word.endsWith("ense") && word.length() > 5) {
            out.add(word.substring(0, word.length() - 4) + "ence");
        }
    }

    /** Picks the strictly highest-scoring option against {@code paraphrases}, or index -1 on tie/miss. */
    static MatchResult chooseOption(List<String> options, List<String> paraphrases, String source) {
        if (options == null || options.isEmpty() || paraphrases == null || paraphrases.isEmpty()) {
            return new MatchResult(-1, 0, 0, "miss");
        }
        int bestIdx = -1;
        int bestScore = 0;
        int secondBest = 0;
        for (int i = 0; i < options.size(); i++) {
            int s = scoreOption(options.get(i), paraphrases);
            if (s > bestScore) {
                secondBest = bestScore;
                bestScore = s;
                bestIdx = i;
            } else if (s > secondBest) {
                secondBest = s;
            }
        }
        if (bestIdx >= 0 && bestScore > secondBest) {
            return new MatchResult(bestIdx, bestScore, secondBest, source);
        }
        return new MatchResult(-1, bestScore, secondBest, bestScore > 0 ? "tie" : "miss");
    }

    /**
     * Tiered Chinese meaning scorer:
     * <ul>
     *   <li>Tier 1: Exact token match on core definition text (parentheticals removed): 2000+</li>
     *   <li>Tier 2: Core CJK containment / core substring (len &ge; 2): 900–1300</li>
     *   <li>Tier 3: Exact match on safe fused-paren tokens (e.g. 预算（案）&rarr;预算案): 600+</li>
     *   <li>Tier 4: Core bigram &amp; content-character overlap (excluding stop chars): 1–450</li>
     * </ul>
     */
    static int scoreOption(String optionText, List<String> paraphrases) {
        if (optionText == null || paraphrases == null || paraphrases.isEmpty()) return 0;
        Extracted opt = extractChinese(optionText);
        if (opt.coreTokens.isEmpty() && opt.fusedTokens.isEmpty() && opt.coreCjk.isEmpty()) return 0;

        Set<String> optTokens = new LinkedHashSet<>(opt.coreTokens);
        optTokens.addAll(opt.fusedTokens);

        int best = 0;
        Set<String> allCoreTokens = new HashSet<>();
        Set<String> allFusedTokens = new HashSet<>();
        Set<String> allCoreBigrams = new HashSet<>();
        Set<Character> allCoreContentChars = new HashSet<>();
        Set<Character> allCoreStopChars = new HashSet<>();

        for (String para : paraphrases) {
            if (para == null || para.isEmpty()) continue;
            Extracted p = extractChinese(para);
            allCoreTokens.addAll(p.coreTokens);
            allFusedTokens.addAll(p.fusedTokens);
            addBigrams(p.coreTokens, allCoreBigrams);
            for (int i = 0; i < p.coreCjk.length(); i++) {
                char ch = p.coreCjk.charAt(i);
                if (STOP_CJK.contains(ch)) allCoreStopChars.add(ch);
                else allCoreContentChars.add(ch);
            }
            if (opt.coreCjk.length() >= 2 && p.coreCjk.contains(opt.coreCjk)) {
                best = Math.max(best, 1100 + opt.coreCjk.length() * 20);
            }
        }

        // Tier 1 & Tier 2: Core token matching
        for (String ot : optTokens) {
            if (allCoreTokens.contains(ot)) {
                best = Math.max(best, 2000 + ot.length() * 20);
                continue;
            }
            for (String pt : allCoreTokens) {
                if (ot.length() >= 2 && pt.contains(ot)) {
                    best = Math.max(best, 950 + ot.length() * 20);
                } else if (pt.length() >= 2 && ot.contains(pt)) {
                    best = Math.max(best, 900 + pt.length() * 20);
                }
            }
        }

        // Tier 3: Safe fused-paren EXACT token match only (never substring into usage notes)
        for (String ot : optTokens) {
            if (allFusedTokens.contains(ot)) {
                best = Math.max(best, 600 + ot.length() * 20);
            }
        }

        // Tier 4: Core 2-char bigram + content-character overlap (ignoring Chinese stop chars)
        Set<String> optBigrams = new HashSet<>();
        addBigrams(opt.coreTokens, optBigrams);
        if (!optBigrams.isEmpty() && !allCoreBigrams.isEmpty()) {
            int sharedBigrams = 0;
            for (String bg : optBigrams) {
                if (allCoreBigrams.contains(bg)) sharedBigrams++;
            }
            if (sharedBigrams > 0) {
                best = Math.max(best, Math.min(450, sharedBigrams * 220));
            }
        }

        if (!opt.coreCjk.isEmpty()) {
            Set<Character> optContent = new HashSet<>();
            Set<Character> optStop = new HashSet<>();
            for (int i = 0; i < opt.coreCjk.length(); i++) {
                char ch = opt.coreCjk.charAt(i);
                if (STOP_CJK.contains(ch)) optStop.add(ch);
                else optContent.add(ch);
            }
            int sharedContent = 0;
            for (Character ch : optContent) {
                if (allCoreContentChars.contains(ch)) sharedContent++;
            }
            if (sharedContent > 0 && !optContent.isEmpty()) {
                int contentScore = (100 * sharedContent) / optContent.size() + sharedContent * 12;
                best = Math.max(best, contentScore);
            } else if (!optStop.isEmpty()) {
                int sharedStop = 0;
                for (Character ch : optStop) {
                    if (allCoreStopChars.contains(ch)) sharedStop++;
                }
                if (sharedStop > 0) best = Math.max(best, sharedStop * 2);
            }
        }
        return best;
    }

    static Set<String> extractPosTags(List<String> paraphrases) {
        Set<String> tags = new HashSet<>();
        if (paraphrases == null) return tags;
        for (String p : paraphrases) {
            if (p == null || p.isEmpty()) continue;
            String cleaned = cleanHtml(p);
            Matcher m = POS_TOKEN_RE.matcher(cleaned);
            while (m.find()) {
                String raw = m.group(1).toLowerCase(Locale.US);
                if ("vt".equals(raw) || "vi".equals(raw) || "v".equals(raw) || "aux".equals(raw)
                        || "modal".equals(raw)) {
                    tags.add("v");
                } else if ("n".equals(raw) || "pl".equals(raw)) {
                    tags.add("n");
                } else if ("adj".equals(raw)) {
                    tags.add("adj");
                } else if ("adv".equals(raw)) {
                    tags.add("adv");
                } else if ("prep".equals(raw)) {
                    tags.add("prep");
                } else if ("conj".equals(raw)) {
                    tags.add("conj");
                } else if ("pron".equals(raw)) {
                    tags.add("pron");
                }
            }
        }
        return tags;
    }

    private static List<String> collectCoreTokensForBridge(List<String> paraphrases, int max) {
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        for (String p : paraphrases) {
            if (p == null || p.isEmpty()) continue;
            Extracted ex = extractChinese(p);
            for (String tok : ex.coreTokens) {
                if (tok.length() >= 2 && tok.length() <= 6) {
                    tokens.add(tok);
                    if (tokens.size() >= max) return new ArrayList<>(tokens);
                }
            }
        }
        return new ArrayList<>(tokens);
    }

    private static String pickLongestToken(Set<String> tokens) {
        String best = "";
        for (String t : tokens) {
            if (t.length() > best.length()) best = t;
        }
        return best;
    }

    static String cleanHtml(String text) {
        if (text == null || text.isEmpty()) return "";
        String s = text.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&amp;", "&").replace("&nbsp;", " ");
        s = HTML_ENTITY_RE.matcher(s).replaceAll(" ");
        s = ANGLE_TAG_RE.matcher(s).replaceAll(" ");
        return s;
    }

    private static Extracted extractChinese(String text) {
        String cleaned = cleanHtml(text);
        String strippedPos = POS_TOKEN_RE.matcher(cleaned).replaceAll(" ");

        // Core: remove all parenthetical notes completely.
        String coreStr = PAREN_CONTENT_RE.matcher(strippedPos).replaceAll(" ");
        Set<String> coreTokens = new LinkedHashSet<>();
        addTokens(coreStr, coreTokens);

        // Safe fused parens: only fuse short punctuation-free parens directly adjacent to CJK.
        String fusedStr = fuseSafeParens(strippedPos);
        fusedStr = PAREN_CONTENT_RE.matcher(fusedStr).replaceAll(" ");
        Set<String> fusedTokens = new LinkedHashSet<>();
        addTokens(fusedStr, fusedTokens);
        fusedTokens.removeAll(coreTokens);

        StringBuilder coreCjk = new StringBuilder();
        for (int i = 0; i < coreStr.length(); i++) {
            char ch = coreStr.charAt(i);
            if (isCjk(ch)) coreCjk.append(ch);
        }
        return new Extracted(coreTokens, fusedTokens, coreCjk.toString());
    }

    private static String fuseSafeParens(String text) {
        String current = text;
        for (int pass = 0; pass < 2; pass++) {
            Matcher m = SAFE_FUSED_PAREN_RE.matcher(current);
            StringBuffer sb = new StringBuffer();
            boolean changed = false;
            while (m.find()) {
                changed = true;
                String replacement = m.group(1) != null
                        ? m.group(1) + m.group(2)
                        : m.group(3) + m.group(4);
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            if (!changed) break;
            m.appendTail(sb);
            current = sb.toString();
        }
        return current;
    }

    private static void addTokens(String variant, Set<String> out) {
        String[] parts = SPLIT_RE.split(variant);
        for (String part : parts) {
            String t = part.trim();
            if (!t.isEmpty() && containsCjk(t)) {
                out.add(t);
            }
        }
    }

    private static void addBigrams(Set<String> tokens, Set<String> out) {
        for (String tok : tokens) {
            for (int i = 0; i + 1 < tok.length(); i++) {
                char a = tok.charAt(i);
                char b = tok.charAt(i + 1);
                if (isCjk(a) && isCjk(b) && !(STOP_CJK.contains(a) && STOP_CJK.contains(b))) {
                    out.add("" + a + b);
                }
            }
        }
    }

    private static boolean isCjk(char ch) {
        return ch >= '\u4e00' && ch <= '\u9fff';
    }

    private static final class Extracted {
        final Set<String> coreTokens;
        final Set<String> fusedTokens;
        final String coreCjk;

        Extracted(Set<String> coreTokens, Set<String> fusedTokens, String coreCjk) {
            this.coreTokens = coreTokens;
            this.fusedTokens = fusedTokens;
            this.coreCjk = coreCjk;
        }
    }
}
