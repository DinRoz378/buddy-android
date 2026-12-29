package app.jardive.assistant;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quota Circuit Breaker & Telemetry.
 *
 * - Configurable "Max Steps per Task" limit (default 12 steps), pausing to ask confirmation
 *   before continuing if exceeded.
 * - Local rolling 5-hour Session Request Counter + Fast-Path (0-token) counter so the user
 *   can monitor API quota usage right in Settings.
 */
final class QuotaGuard {
    static final int DEFAULT_MAX_STEPS = 12;
    private static final long WINDOW_MS = 5L * 3600L * 1000L; // 5-hour rolling quota window

    private static final String PREF = "jardive_quota";
    private static final String KEY_MAX_STEPS = "max_steps";
    private static final String KEY_TIMESTAMPS = "request_timestamps";
    private static final String KEY_FAST_PATH = "fast_path_count";

    private static final Map<String, Integer> TASK_STEPS = new ConcurrentHashMap<>();

    private QuotaGuard() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static int maxSteps(Context c) {
        return Math.max(3, Math.min(100, sp(c).getInt(KEY_MAX_STEPS, DEFAULT_MAX_STEPS)));
    }

    static void setMaxSteps(Context c, int max) {
        int clamped = Math.max(3, Math.min(100, max));
        sp(c).edit().putInt(KEY_MAX_STEPS, clamped).apply();
    }

    /** Resets the step counter for a new task turn in the given chat. */
    static void resetTask(String chat) {
        if (chat != null) TASK_STEPS.remove(chat);
    }

    /** Increments step count for this chat task and returns a pause message if maxSteps is exceeded, else null. */
    static String checkStep(Context c, String chat) {
        if (chat == null) return null;
        int limit = maxSteps(c);
        int count = TASK_STEPS.compute(chat, (k, v) -> v == null ? 1 : v + 1);
        recordRequest(c);
        if (count > limit) {
            return "QUOTA PAUSE: Jardive reached the configured limit of " + limit
                    + " steps for this task. Pause and ask the user to confirm before continuing.";
        }
        return null;
    }

    /** Records an API/agent request in the rolling 5-hour window. */
    static synchronized void recordRequest(Context c) {
        long now = System.currentTimeMillis();
        JSONArray pruned = prune(sp(c).getString(KEY_TIMESTAMPS, "[]"), now);
        pruned.put(now);
        sp(c).edit().putString(KEY_TIMESTAMPS, pruned.toString()).apply();
    }

    /** Records a zero-token fast-path execution. */
    static void recordFastPath(Context c) {
        int cur = sp(c).getInt(KEY_FAST_PATH, 0);
        sp(c).edit().putInt(KEY_FAST_PATH, cur + 1).apply();
    }

    static synchronized int requestsLast5Hours(Context c) {
        long now = System.currentTimeMillis();
        JSONArray pruned = prune(sp(c).getString(KEY_TIMESTAMPS, "[]"), now);
        sp(c).edit().putString(KEY_TIMESTAMPS, pruned.toString()).apply();
        return pruned.length();
    }

    static int fastPathCount(Context c) {
        return sp(c).getInt(KEY_FAST_PATH, 0);
    }

    static synchronized void resetTelemetry(Context c) {
        sp(c).edit().putString(KEY_TIMESTAMPS, "[]").putInt(KEY_FAST_PATH, 0).apply();
    }

    private static JSONArray prune(String raw, long now) {
        JSONArray out = new JSONArray();
        try {
            JSONArray in = new JSONArray(raw);
            for (int i = 0; i < in.length(); i++) {
                long t = in.optLong(i, 0L);
                if (now - t <= WINDOW_MS) out.put(t);
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
