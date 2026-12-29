package app.jardive.assistant;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Modular Personal Context store ("Your instructions for Jardive").
 * Saves individual user rules/facts as JSON in SharedPreferences with a master ON/OFF switch
 * so instructions can be temporarily disabled without deleting them.
 * Active instructions are injected into the proot CLI agent's system prompt and GEMINI.md.
 */
final class UserInstructions {
    private static final String PREF = "jardive_instructions";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ITEMS = "items";

    static final class Item {
        final String id;
        final String text;
        final long updatedAt;

        Item(String id, String text, long updatedAt) {
            this.id = id;
            this.text = text;
            this.updatedAt = updatedAt;
        }
    }

    private UserInstructions() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context c) {
        return sp(c).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_ENABLED, on).apply();
        notifyPromptChanged(c);
    }

    static synchronized List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString(KEY_ITEMS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "").trim();
                String text = o.optString("text", "").trim();
                if (text.isEmpty()) continue;
                if (id.isEmpty()) id = UUID.randomUUID().toString();
                out.add(new Item(id, text, o.optLong("updatedAt", System.currentTimeMillis())));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static synchronized void saveAll(Context c, List<Item> items) {
        JSONArray arr = new JSONArray();
        for (Item item : items) {
            try {
                arr.put(new JSONObject()
                        .put("id", item.id)
                        .put("text", item.text)
                        .put("updatedAt", item.updatedAt));
            } catch (Exception ignored) {
            }
        }
        sp(c).edit().putString(KEY_ITEMS, arr.toString()).apply();
        notifyPromptChanged(c);
    }

    /** Adds a new instruction if non-empty and not an exact duplicate (case-insensitive). Returns the saved item or null. */
    static synchronized Item add(Context c, String raw) {
        String clean = raw == null ? "" : raw.trim();
        if (clean.isEmpty()) return null;
        if (clean.length() > 800) clean = clean.substring(0, 800).trim();
        List<Item> items = list(c);
        for (Item existing : items) {
            if (existing.text.equalsIgnoreCase(clean)) return existing;
        }
        Item created = new Item(UUID.randomUUID().toString(), clean, System.currentTimeMillis());
        items.add(0, created);
        saveAll(c, items);
        return created;
    }

    static synchronized boolean update(Context c, String id, String raw) {
        String clean = raw == null ? "" : raw.trim();
        if (id == null || clean.isEmpty()) return false;
        if (clean.length() > 800) clean = clean.substring(0, 800).trim();
        List<Item> items = list(c);
        for (int i = 0; i < items.size(); i++) {
            if (id.equals(items.get(i).id)) {
                items.set(i, new Item(id, clean, System.currentTimeMillis()));
                saveAll(c, items);
                return true;
            }
        }
        return false;
    }

    static synchronized boolean delete(Context c, String id) {
        if (id == null) return false;
        List<Item> items = list(c);
        boolean removed = items.removeIf(it -> id.equals(it.id));
        if (removed) saveAll(c, items);
        return removed;
    }

    /**
     * Serializes active instructions into markdown for injection into the proot CLI agent's
     * system prompt and GEMINI.md. Returns "" when disabled or empty.
     */
    static String promptBlock(Context c) {
        if (!isEnabled(c)) return "";
        List<Item> items = list(c);
        if (items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("# Your instructions for Jardive (Personal Context)\n");
        sb.append("Follow these persistent user instructions across every response and action:\n");
        for (Item it : items) {
            sb.append("- ").append(it.text.replace('\n', ' ')).append('\n');
        }
        return sb.toString();
    }

    /** Best-effort async sync into proot Linux ~/.buddy/GEMINI.md so active sessions pick it up promptly. */
    private static void notifyPromptChanged(Context c) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                if (Linux.installed(app)) {
                    Helper.syncUserInstructions(app);
                }
            } catch (Throwable ignored) {
            }
        }, "jardive-instructions-sync").start();
    }
}
