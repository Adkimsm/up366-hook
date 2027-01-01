package io.github.adkimsm.up366.hook;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Offline English-Chinese dictionary matcher for AutoBoat (百舸争流 v2 server-graded protocol).
 *
 * <p>Uses the host app's own bundled {@code UP366-DICTIONARY} SQLite database ({@code ed.db})
 * opened strictly read-only, plus a bounded in-memory session cache learned from confirmed answers
 * and wrong-word cards. Pure matching/scoring helpers are free of Android dependencies so they can
 * be unit-tested directly on the JVM.
 */
final class RegattaDictionary {

    static final class MatchResult {
        final int index;
        final int score;
        final String source;

        MatchResult(int index, int score, String source) {
            this.index = index;
            this.score = score;
            this.source = source;
        }
    }

    private static final int MAX_LEARNED = 2048;
    private static final long MIN_DB_BYTES = 65_536L;
    private static final long RESCAN_COOLDOWN_MS = 30_000L;

    private static final Pattern POS_RE = Pattern.compile(
            "(?i)\\b(?:vt|vi|v|n|adj|adv|prep|conj|pron|art|num|int|aux|abbr|pl|modal|det"
                    + "|indefinite\\s+article|definite\\s+article)\\b\\.?");
    private static final Pattern PAREN_CONTENT_RE = Pattern.compile(
            "[（(][^）)]*[）)]|\\[[^\\]]*\\]|【[^】]*】");
    private static final Pattern PAREN_CHARS_RE = Pattern.compile("[（()）\\[\\]【】]");
    private static final Pattern SPLIT_RE = Pattern.compile(
            "[，,；;、。！？/\\s|·~～：:《》“”\"'a-zA-Z0-9.\\-…]+");
    private static final Pattern WHITESPACE_RE = Pattern.compile("\\s+");

    private static final Map<String, String> LEARNED = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_LEARNED;
                }
            });

    private static final Object DB_LOCK = new Object();
    private static volatile File cachedDbFile;
    private static volatile SQLiteDatabase cachedDb;
    private static volatile long lastScanAtMs;
    private static volatile boolean loggedInit;

    private RegattaDictionary() {}

    /** Records a confirmed word-to-meaning pair in the bounded session cache. */
    static void learn(String questionText, String meaning) {
        String key = normalizeWord(questionText);
        if (key.isEmpty() || meaning == null) return;
        String trimmed = meaning.trim();
        if (trimmed.isEmpty()) return;
        String existing = LEARNED.get(key);
        if (existing == null || existing.isEmpty()) {
            LEARNED.put(key, trimmed);
        } else if (!existing.contains(trimmed)) {
            LEARNED.put(key, existing + "；" + trimmed);
        }
    }

    /** Resolves the best matching option index for {@code questionText} among {@code options}. */
    static MatchResult resolve(Context context, String questionText, List<String> options) {
        if (questionText == null || options == null || options.isEmpty()) {
            return new MatchResult(-1, 0, "empty");
        }
        String q = questionText.trim();
        if (q.isEmpty()) return new MatchResult(-1, 0, "empty");

        // 1. Check in-session learned cache first.
        String normQ = normalizeWord(q);
        String learnedMeaning = LEARNED.get(normQ);
        if (learnedMeaning != null && !learnedMeaning.isEmpty()) {
            MatchResult hit = chooseOption(options, Collections.singletonList(learnedMeaning), "learned");
            if (hit.index >= 0) return hit;
        }

        // 2. Open the host app's local ed.db read-only.
        SQLiteDatabase db = openDatabase(context);
        if (db == null) {
            return new MatchResult(-1, 0, "no_db");
        }

        try {
            boolean questionIsCjk = containsCjk(q);
            boolean optionsLookEnglish = !options.isEmpty() && !containsCjk(options.get(0));

            if (questionIsCjk && optionsLookEnglish) {
                return resolveReverse(db, q, options);
            }

            // Forward lookup: English question -> Chinese options.
            List<String> exactParas = queryParaphrases(db, q, false);
            if (!exactParas.isEmpty()) {
                MatchResult hit = chooseOption(options, exactParas, "ed_db");
                if (hit.index >= 0) return hit;
            }

            List<String> transParas = queryParaphrases(db, q, true);
            if (!transParas.isEmpty()) {
                MatchResult hit = chooseOption(options, transParas, "ed_db_trans");
                if (hit.index >= 0) return hit;
            }

            // Try normalized / stem variants (e.g. "to run" -> "run", plural/past/slash forms).
            for (String variant : candidateWordVariants(q)) {
                List<String> varParas = queryParaphrases(db, variant, false);
                if (varParas.isEmpty()) varParas = queryParaphrases(db, variant, true);
                if (!varParas.isEmpty()) {
                    MatchResult hit = chooseOption(options, varParas, "ed_db_variant");
                    if (hit.index >= 0) return hit;
                }
            }

            // Slash entry fallback (e.g. "a / an" when querying "a").
            List<String> slashParas = querySlashParaphrases(db, q);
            if (!slashParas.isEmpty()) {
                MatchResult hit = chooseOption(options, slashParas, "ed_db_slash");
                if (hit.index >= 0) return hit;
            }

            return new MatchResult(-1, 0, "miss");
        } catch (Throwable error) {
            LogSink.error("auto_boat_dict_query", error);
            return new MatchResult(-1, 0, "error");
        }
    }

    private static MatchResult resolveReverse(SQLiteDatabase db, String chineseQuestion,
                                              List<String> englishOptions) {
        int bestIdx = -1;
        int bestScore = 0;
        int secondBest = 0;
        for (int i = 0; i < englishOptions.size(); i++) {
            String opt = englishOptions.get(i);
            if (opt == null || opt.trim().isEmpty()) continue;
            List<String> paras = queryParaphrases(db, opt.trim(), false);
            if (paras.isEmpty()) paras = queryParaphrases(db, opt.trim(), true);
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
            return new MatchResult(bestIdx, bestScore, "ed_db_reverse");
        }
        return new MatchResult(-1, 0, "miss");
    }

    private static List<String> queryParaphrases(SQLiteDatabase db, String word, boolean viaTrans) {
        if (word == null || word.isEmpty()) return Collections.emptyList();
        List<Long> entryIds = new ArrayList<>();
        List<String> paraphrases = new ArrayList<>();
        String sql = viaTrans
                ? "SELECT a.entry_id, a.paraphrase FROM ed_entryinfo a "
                + "JOIN ed_entry_trans t ON a.entry_id = t.entry_id "
                + "WHERE t.entry_trans = ? COLLATE NOCASE LIMIT 12"
                : "SELECT entry_id, paraphrase FROM ed_entryinfo "
                + "WHERE entry = ? COLLATE NOCASE LIMIT 12";
        Cursor c = null;
        try {
            c = db.rawQuery(sql, new String[]{word});
            while (c.moveToNext()) {
                entryIds.add(c.getLong(0));
                String p = c.getString(1);
                if (p != null && !p.isEmpty()) paraphrases.add(p);
            }
        } finally {
            if (c != null) c.close();
        }
        if (!entryIds.isEmpty()) {
            appendPropParaphrases(db, entryIds, paraphrases);
        }
        return paraphrases;
    }

    private static List<String> querySlashParaphrases(SQLiteDatabase db, String word) {
        if (word == null || word.isEmpty()) return Collections.emptyList();
        List<Long> entryIds = new ArrayList<>();
        List<String> paraphrases = new ArrayList<>();
        Cursor c = null;
        try {
            c = db.rawQuery(
                    "SELECT entry_id, paraphrase FROM ed_entryinfo "
                            + "WHERE entry LIKE ? COLLATE NOCASE "
                            + "OR entry LIKE ? COLLATE NOCASE LIMIT 8",
                    new String[]{word + " /%", "%/ " + word});
            while (c.moveToNext()) {
                entryIds.add(c.getLong(0));
                String p = c.getString(1);
                if (p != null && !p.isEmpty()) paraphrases.add(p);
            }
        } finally {
            if (c != null) c.close();
        }
        if (!entryIds.isEmpty()) {
            appendPropParaphrases(db, entryIds, paraphrases);
        }
        return paraphrases;
    }

    private static void appendPropParaphrases(SQLiteDatabase db, List<Long> entryIds,
                                              List<String> out) {
        StringBuilder sb = new StringBuilder();
        String[] args = new String[entryIds.size()];
        for (int i = 0; i < entryIds.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('?');
            args[i] = Long.toString(entryIds.get(i));
        }
        Cursor c = null;
        try {
            c = db.rawQuery(
                    "SELECT paraphrase FROM ed_entry_prop WHERE entry_id IN (" + sb + ") LIMIT 40",
                    args);
            while (c.moveToNext()) {
                String p = c.getString(0);
                if (p != null && !p.isEmpty()) out.add(p);
            }
        } finally {
            if (c != null) c.close();
        }
    }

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

    static List<String> candidateWordVariants(String raw) {
        String norm = normalizeWord(raw);
        if (norm.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (norm.startsWith("to ") && norm.length() > 3) {
            out.add(norm.substring(3).trim());
        }
        if (norm.startsWith("a ") && norm.length() > 2) {
            out.add(norm.substring(2).trim());
        }
        if (norm.startsWith("an ") && norm.length() > 3) {
            out.add(norm.substring(3).trim());
        }
        if (!norm.contains(" ")) {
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
                out.add(norm.substring(0, norm.length() - 2));
                out.add(norm.substring(0, norm.length() - 1));
            }
            if (norm.endsWith("ing") && norm.length() > 5) {
                String stem = norm.substring(0, norm.length() - 3);
                out.add(stem);
                out.add(stem + "e");
            }
        }
        out.remove(norm);
        return new ArrayList<>(out);
    }

    /** Picks the strictly highest-scoring option against {@code paraphrases}, or index -1 on tie/miss. */
    static MatchResult chooseOption(List<String> options, List<String> paraphrases, String source) {
        if (options == null || options.isEmpty() || paraphrases == null || paraphrases.isEmpty()) {
            return new MatchResult(-1, 0, "miss");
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
            return new MatchResult(bestIdx, bestScore, source);
        }
        return new MatchResult(-1, bestScore, "tie");
    }

    /** Scores how strongly a Chinese option matches a word's dictionary paraphrases. */
    static int scoreOption(String optionText, List<String> paraphrases) {
        if (optionText == null || paraphrases == null || paraphrases.isEmpty()) return 0;
        Extracted opt = extractChinese(optionText);
        if (opt.tokens.isEmpty() && opt.cjkAll.isEmpty()) return 0;

        int best = 0;
        Set<String> allParaTokens = new HashSet<>();
        Set<Character> allParaChars = new HashSet<>();

        for (String para : paraphrases) {
            if (para == null || para.isEmpty()) continue;
            Extracted p = extractChinese(para);
            allParaTokens.addAll(p.tokens);
            for (int i = 0; i < p.cjkAll.length(); i++) {
                allParaChars.add(p.cjkAll.charAt(i));
            }
            if (opt.cjkAll.length() >= 2 && p.cjkAll.contains(opt.cjkAll)) {
                best = Math.max(best, 500 + opt.cjkAll.length() * 20);
            }
        }

        for (String ot : opt.tokens) {
            if (allParaTokens.contains(ot)) {
                best = Math.max(best, 1000 + ot.length() * 20);
                continue;
            }
            for (String pt : allParaTokens) {
                if (ot.length() >= 2 && pt.contains(ot)) {
                    best = Math.max(best, 450 + ot.length() * 20);
                } else if (pt.length() >= 2 && ot.contains(pt)) {
                    best = Math.max(best, 400 + pt.length() * 20);
                }
            }
        }

        if (!opt.cjkAll.isEmpty() && !allParaChars.isEmpty()) {
            Set<Character> optChars = new HashSet<>();
            for (int i = 0; i < opt.cjkAll.length(); i++) {
                optChars.add(opt.cjkAll.charAt(i));
            }
            int shared = 0;
            for (Character ch : optChars) {
                if (allParaChars.contains(ch)) shared++;
            }
            if (shared > 0) {
                int ratioScore = (100 * shared) / optChars.size() + shared * 10;
                best = Math.max(best, ratioScore);
            }
        }
        return best;
    }

    private static Extracted extractChinese(String text) {
        String strippedPos = POS_RE.matcher(text).replaceAll(" ");
        String v1 = PAREN_CONTENT_RE.matcher(strippedPos).replaceAll("");
        String v2 = PAREN_CHARS_RE.matcher(strippedPos).replaceAll("");
        Set<String> tokens = new HashSet<>();
        addTokens(v1, tokens);
        addTokens(v2, tokens);
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < v2.length(); i++) {
            char ch = v2.charAt(i);
            if (isCjk(ch)) cjk.append(ch);
        }
        return new Extracted(tokens, cjk.toString());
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

    private static boolean isCjk(char ch) {
        return ch >= '\u4e00' && ch <= '\u9fff';
    }

    private static final class Extracted {
        final Set<String> tokens;
        final String cjkAll;

        Extracted(Set<String> tokens, String cjkAll) {
            this.tokens = tokens;
            this.cjkAll = cjkAll;
        }
    }
}
