package io.github.adkimsm.up366.hook;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Target-process configuration store. Values live in the target app's own private
 * {@code SharedPreferences} and are read and written only from inside the hooked target process
 * (the Hook code and the injected panel). No cross-process or exported surface is involved.
 *
 * <p>Reads are cheap but frequent (per WebView callback), so they are cached for a short window and
 * the cache is dropped whenever the panel writes a value through {@link #set}.
 */
final class Config {
    static final String ACTIVITY = "activity";
    static final String NETWORK = "network";
    static final String WEBVIEW = "webview";
    static final String PROBE = "probe";
    static final String BRIDGE = "bridge";
    static final String QUESTION_METADATA = "question_metadata";
    static final String ANSWER_INDEX = "answer_index";
    static final String INJECT_UI = "inject_ui";
    static final String LOG_FILE = "log_file";
    static final String LOG_RAW_BRIDGE = "log_raw_bridge";
    static final String AUTO_FILL = "auto_fill";
    static final String AUTO_ADVANCE = "auto_advance";
    static final String SUBMIT_DISGUISE = "submit_disguise";
    static final String WORD_PK = "word_pk";
    static final String AUTO_BOAT = "auto_boat";

    /** Int-valued preference (not a boolean toggle): index into {@link SpeedProfile#LEVELS}. */
    static final String SPEED_PROFILE = "speed_profile";

    /** Int-valued preference: disguise target total in minutes, 0 = auto from the spoken audio. */
    static final String DISGUISE_TARGET = "disguise_target";

    /** Preset disguise totals in minutes; the panel cycles through them. */
    static final int[] DISGUISE_TARGET_PRESETS = {0, 15, 20, 30};

    /** Int-valued preference: score-control target wrong question count for standard fill (0 = all right). */
    static final String FILL_WRONG_COUNT = "fill_wrong_count";
    static final int[] FILL_WRONG_PRESETS = {0, 1, 2, 3, 5};

    /** Independent AutoBoat (regatta) preferences. */
    static final String AUTO_BOAT_SKIP_ANIM = "auto_boat_skip_anim";
    static final String AUTO_BOAT_ACCURACY = "auto_boat_accuracy";
    static final String AUTO_BOAT_DELAY_MS = "auto_boat_delay_ms";
    static final int[] AUTO_BOAT_ACCURACY_PRESETS = {100, 95, 90, 80};
    static final int[] AUTO_BOAT_DELAY_PRESETS = {0, 50, 100, 200, 500};

    /** Independent Word PK preferences (not tied to question packages or listening speed). */
    static final String WORD_PK_SKIP_ANIM = "word_pk_skip_anim";
    static final String WORD_PK_ACCURACY = "word_pk_accuracy";
    static final String WORD_PK_INTERVAL_MS = "word_pk_interval_ms";
    static final String WORD_PK_TIME_SEC = "word_pk_time_sec";

    static final int[] WORD_PK_ACCURACY_PRESETS = {100, 95, 90, 80};
    static final int[] WORD_PK_INTERVAL_PRESETS = {0, 50, 150, 300, 500};
    static final int[] WORD_PK_TIME_PRESETS = {0, 60, 120, 180};

    /** Persistent UI preference (not a functional hook toggle) for the floating button. */
    static final String HIDE_FLOATING = "hide_floating";
    static final String FLOAT_X = "float_x";
    static final String FLOAT_Y = "float_y";

    /** Persistent UI preference: last selected injected-panel tab (clamped by the panel). */
    static final String PANEL_TAB = "panel_tab";

    static final String PREFS = "p0_flags";
    static final String TARGET_PACKAGE = "com.up366.mobile";

    static final String[] KEYS = {
            ACTIVITY, NETWORK, WEBVIEW, PROBE, BRIDGE, QUESTION_METADATA, ANSWER_INDEX, INJECT_UI,
            LOG_FILE, LOG_RAW_BRIDGE, AUTO_FILL, AUTO_ADVANCE, SUBMIT_DISGUISE, WORD_PK, AUTO_BOAT
    };

    private static final Object LOCK = new Object();
    private static final long CACHE_TTL_MS = 1000L;
    private static final Map<String, Boolean> VALUES = new LinkedHashMap<>();
    private static boolean loaded;
    private static long loadedAt;

    private Config() {}

    /** Drops the cached flag values so the next read reloads the SharedPreferences. */
    static void invalidate() {
        synchronized (LOCK) {
            loaded = false;
            loadedAt = 0L;
        }
    }

    static boolean enabled(Context context, String key) {
        if (context == null) return defaultValue(key);
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (loaded && now - loadedAt < CACHE_TTL_MS) {
                Boolean cached = VALUES.get(key);
                if (cached != null) return cached;
            }
        }
        Map<String, Boolean> values = read(context);
        synchronized (LOCK) {
            VALUES.putAll(values);
            loaded = true;
            loadedAt = now;
        }
        return values.containsKey(key) ? values.get(key) : defaultValue(key);
    }

    static void set(Context context, String key, boolean value) {
        if (context == null || !isKnownKey(key)) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(key, value).apply();
        invalidate();
        LogSink.event("config_updated", "key", key, "value", Boolean.toString(value),
                "status", "ok");
    }

    static boolean get(Context context, String key) {
        return enabled(context, key);
    }

    static boolean hideFloating(Context context) {
        if (context == null) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(HIDE_FLOATING, false);
    }

    static void setHideFloating(Context context, boolean hidden) {
        if (context == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(HIDE_FLOATING, hidden).apply();
        LogSink.event("config_updated", "key", HIDE_FLOATING, "value", Boolean.toString(hidden),
                "status", "ok");
    }

    /** Saved floating-button x offset in px, or {@code fallback} when never dragged. */
    static int floatX(Context context, int fallback) {
        if (context == null) return fallback;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(FLOAT_X, fallback);
    }

    /** Saved floating-button y offset in px, or {@code fallback} when never dragged. */
    static int floatY(Context context, int fallback) {
        if (context == null) return fallback;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(FLOAT_Y, fallback);
    }

    static void setFloatPosition(Context context, int x, int y) {
        if (context == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(FLOAT_X, x).putInt(FLOAT_Y, y).apply();
        LogSink.event("config_updated", "key", "float_position", "status", "ok");
    }

    /** Last selected panel tab; 0 (答案) when never chosen. The panel clamps the range. */
    static int panelTab(Context context) {
        if (context == null) return 0;
        try {
            return Math.max(0, context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(PANEL_TAB, 0));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static void setPanelTab(Context context, int index) {
        if (context == null || index < 0) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(PANEL_TAB, index).apply();
    }

    static boolean defaultValue(String key) {
        return ACTIVITY.equals(key) || INJECT_UI.equals(key) || SUBMIT_DISGUISE.equals(key);
    }

    /** Selected disguise target in minutes; 0 means auto-computed from the parsed package. */
    static int disguiseTarget(Context context) {
        if (context == null) return 0;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(DISGUISE_TARGET, 0);
            return Math.max(0, Math.min(120, value));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static long disguiseTargetMs(Context context) {
        return disguiseTarget(context) * 60_000L;
    }

    static void setDisguiseTarget(Context context, int minutes) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(120, minutes));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(DISGUISE_TARGET, safe).apply();
        LogSink.event("config_updated", "key", DISGUISE_TARGET, "value", Integer.toString(safe),
                "status", "ok");
    }

    /** Next preset after {@code current}, wrapping around. */
    static int nextDisguiseTarget(int current) {
        for (int preset : DISGUISE_TARGET_PRESETS) {
            if (preset > current) return preset;
        }
        return DISGUISE_TARGET_PRESETS[0];
    }

    /** Selected speed profile index; falls back to the packaged default. */
    static int speedProfile(Context context) {
        if (context == null) return SpeedProfile.DEFAULT_INDEX;
        try {
            return SpeedProfile.clampIndex(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(SPEED_PROFILE, SpeedProfile.DEFAULT_INDEX));
        } catch (Throwable ignored) {
            return SpeedProfile.DEFAULT_INDEX;
        }
    }

    static void setSpeedProfile(Context context, int index) {
        if (context == null) return;
        int safe = SpeedProfile.clampIndex(index);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(SPEED_PROFILE, safe).apply();
        LogSink.event("config_updated", "key", SPEED_PROFILE, "value", Integer.toString(safe),
                "status", "ok");
    }

    static boolean wordPkSkipAnim(Context context) {
        if (context == null) return true;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(WORD_PK_SKIP_ANIM, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    static void setWordPkSkipAnim(Context context, boolean enabled) {
        if (context == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(WORD_PK_SKIP_ANIM, enabled).apply();
        LogSink.event("config_updated", "key", WORD_PK_SKIP_ANIM,
                "value", Boolean.toString(enabled), "status", "ok");
    }

    static int wordPkAccuracy(Context context) {
        if (context == null) return 100;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(WORD_PK_ACCURACY, 100);
            return Math.max(0, Math.min(100, value));
        } catch (Throwable ignored) {
            return 100;
        }
    }

    static void setWordPkAccuracy(Context context, int accuracy) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(100, accuracy));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(WORD_PK_ACCURACY, safe).apply();
        LogSink.event("config_updated", "key", WORD_PK_ACCURACY,
                "value", Integer.toString(safe), "status", "ok");
    }

    static int nextWordPkAccuracy(int current) {
        for (int i = 0; i < WORD_PK_ACCURACY_PRESETS.length; i++) {
            if (WORD_PK_ACCURACY_PRESETS[i] == current) {
                return WORD_PK_ACCURACY_PRESETS[(i + 1) % WORD_PK_ACCURACY_PRESETS.length];
            }
        }
        return WORD_PK_ACCURACY_PRESETS[0];
    }

    static int wordPkIntervalMs(Context context) {
        if (context == null) return 50;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(WORD_PK_INTERVAL_MS, 50);
            return Math.max(0, Math.min(5000, value));
        } catch (Throwable ignored) {
            return 50;
        }
    }

    static void setWordPkIntervalMs(Context context, int intervalMs) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(5000, intervalMs));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(WORD_PK_INTERVAL_MS, safe).apply();
        LogSink.event("config_updated", "key", WORD_PK_INTERVAL_MS,
                "value", Integer.toString(safe), "status", "ok");
    }

    static int nextWordPkIntervalMs(int current) {
        for (int preset : WORD_PK_INTERVAL_PRESETS) {
            if (preset > current) return preset;
        }
        return WORD_PK_INTERVAL_PRESETS[0];
    }

    static int wordPkTimeSec(Context context) {
        if (context == null) return 0;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(WORD_PK_TIME_SEC, 0);
            return Math.max(0, Math.min(3600, value));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static void setWordPkTimeSec(Context context, int seconds) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(3600, seconds));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(WORD_PK_TIME_SEC, safe).apply();
        LogSink.event("config_updated", "key", WORD_PK_TIME_SEC,
                "value", Integer.toString(safe), "status", "ok");
    }

    static int nextWordPkTimeSec(int current) {
        for (int preset : WORD_PK_TIME_PRESETS) {
            if (preset > current) return preset;
        }
        return WORD_PK_TIME_PRESETS[0];
    }

    static int fillWrongCount(Context context) {
        if (context == null) return 0;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(FILL_WRONG_COUNT, 0);
            return Math.max(0, Math.min(20, value));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static void setFillWrongCount(Context context, int count) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(20, count));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(FILL_WRONG_COUNT, safe).apply();
        LogSink.event("config_updated", "key", FILL_WRONG_COUNT,
                "value", Integer.toString(safe), "status", "ok");
    }

    static int nextFillWrongCount(int current) {
        for (int preset : FILL_WRONG_PRESETS) {
            if (preset > current) return preset;
        }
        return FILL_WRONG_PRESETS[0];
    }

    static boolean autoBoatSkipAnim(Context context) {
        if (context == null) return true;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(AUTO_BOAT_SKIP_ANIM, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    static void setAutoBoatSkipAnim(Context context, boolean enabled) {
        if (context == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(AUTO_BOAT_SKIP_ANIM, enabled).apply();
        LogSink.event("config_updated", "key", AUTO_BOAT_SKIP_ANIM,
                "value", Boolean.toString(enabled), "status", "ok");
    }

    static int autoBoatAccuracy(Context context) {
        if (context == null) return 100;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(AUTO_BOAT_ACCURACY, 100);
            return Math.max(0, Math.min(100, value));
        } catch (Throwable ignored) {
            return 100;
        }
    }

    static void setAutoBoatAccuracy(Context context, int accuracy) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(100, accuracy));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(AUTO_BOAT_ACCURACY, safe).apply();
        LogSink.event("config_updated", "key", AUTO_BOAT_ACCURACY,
                "value", Integer.toString(safe), "status", "ok");
    }

    static int nextAutoBoatAccuracy(int current) {
        for (int i = 0; i < AUTO_BOAT_ACCURACY_PRESETS.length; i++) {
            if (AUTO_BOAT_ACCURACY_PRESETS[i] == current) {
                return AUTO_BOAT_ACCURACY_PRESETS[(i + 1) % AUTO_BOAT_ACCURACY_PRESETS.length];
            }
        }
        return AUTO_BOAT_ACCURACY_PRESETS[0];
    }

    static int autoBoatDelayMs(Context context) {
        if (context == null) return 100;
        try {
            int value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(AUTO_BOAT_DELAY_MS, 100);
            return Math.max(0, Math.min(5000, value));
        } catch (Throwable ignored) {
            return 100;
        }
    }

    static void setAutoBoatDelayMs(Context context, int delayMs) {
        if (context == null) return;
        int safe = Math.max(0, Math.min(5000, delayMs));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(AUTO_BOAT_DELAY_MS, safe).apply();
        LogSink.event("config_updated", "key", AUTO_BOAT_DELAY_MS,
                "value", Integer.toString(safe), "status", "ok");
    }

    static int nextAutoBoatDelayMs(int current) {
        for (int preset : AUTO_BOAT_DELAY_PRESETS) {
            if (preset > current) return preset;
        }
        return AUTO_BOAT_DELAY_PRESETS[0];
    }

    static boolean isKnownKey(String key) {
        for (String candidate : KEYS) {
            if (candidate.equals(key)) return true;
        }
        return false;
    }

    static Map<String, Boolean> all(Context context) {
        Map<String, Boolean> values = new LinkedHashMap<>();
        for (String key : KEYS) values.put(key, get(context, key));
        return values;
    }

    private static Map<String, Boolean> read(Context context) {
        Map<String, Boolean> values = new LinkedHashMap<>();
        try {
            SharedPreferences preferences =
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            for (String key : KEYS) {
                values.put(key, preferences.getBoolean(key, defaultValue(key)));
            }
        } catch (Throwable error) {
            for (String key : KEYS) values.put(key, defaultValue(key));
        }
        return values;
    }
}
