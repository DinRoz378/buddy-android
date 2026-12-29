package app.jardive.assistant;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Bitmap;

/**
 * Tier 3 Vision Cache: local SQLite store of 16x16 grayscale perceptual hashes (256-bit)
 * paired with normalized screen coordinates and semantic labels, keyed by package/activity.
 *
 * On repeat visits, unlabeled icons are matched locally via Hamming distance (0 vision tokens).
 */
final class IconHashCache extends SQLiteOpenHelper {
    private static final String DB_NAME = "jardive_icon_cache.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE = "icons";
    private static final int MAX_HAMMING_BITS = 28; // ~11% tolerance on 256-bit hash
    private static final int HASH_BYTES = 32;       // 16x16 = 256 bits

    private static IconHashCache instance;

    static final class Match {
        final String label;
        final float normX;
        final float normY;
        final int distance;

        Match(String label, float normX, float normY, int distance) {
            this.label = label;
            this.normX = normX;
            this.normY = normY;
            this.distance = distance;
        }
    }

    static synchronized IconHashCache get(Context c) {
        if (instance == null) {
            instance = new IconHashCache(c.getApplicationContext());
        }
        return instance;
    }

    private IconHashCache(Context c) {
        super(c, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "pkg TEXT NOT NULL, "
                + "activity TEXT NOT NULL, "
                + "label TEXT NOT NULL, "
                + "hash BLOB NOT NULL, "
                + "norm_x REAL NOT NULL, "
                + "norm_y REAL NOT NULL, "
                + "updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_icons_pkg_act ON " + TABLE + " (pkg, activity)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE);
        onCreate(db);
    }

    /** Computes a 256-bit (32-byte) 16x16 grayscale mean-threshold perceptual hash. */
    static byte[] computeHash(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        Bitmap small = Bitmap.createScaledBitmap(src, 16, 16, true);
        int[] pixels = new int[256];
        small.getPixels(pixels, 0, 16, 0, 0, 16, 16);
        if (small != src) small.recycle();

        int[] luma = new int[256];
        long sum = 0;
        for (int i = 0; i < 256; i++) {
            int p = pixels[i];
            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            int y = (77 * r + 150 * g + 29 * b) >> 8;
            luma[i] = y;
            sum += y;
        }
        int mean = (int) (sum / 256);
        byte[] hash = new byte[HASH_BYTES];
        for (int i = 0; i < 256; i++) {
            if (luma[i] >= mean) {
                hash[i >> 3] |= (byte) (1 << (i & 7));
            }
        }
        return hash;
    }

    static int hammingDistance(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != HASH_BYTES || b.length != HASH_BYTES) {
            return Integer.MAX_VALUE;
        }
        int dist = 0;
        for (int i = 0; i < HASH_BYTES; i++) {
            dist += Integer.bitCount((a[i] ^ b[i]) & 0xFF);
        }
        return dist;
    }

    /** Saves or refreshes a labeled icon hash for (pkg, activity). */
    void put(String pkg, String activity, String label, byte[] hash, float normX, float normY) {
        if (pkg == null || label == null || label.trim().isEmpty() || hash == null || hash.length != HASH_BYTES) {
            return;
        }
        String act = activity == null ? "" : activity;
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.delete(TABLE, "pkg=? AND activity=? AND label=?", new String[]{pkg, act, label.trim()});
            ContentValues cv = new ContentValues();
            cv.put("pkg", pkg);
            cv.put("activity", act);
            cv.put("label", label.trim());
            cv.put("hash", hash);
            cv.put("norm_x", normX);
            cv.put("norm_y", normY);
            cv.put("updated_at", System.currentTimeMillis());
            db.insert(TABLE, null, cv);
        } catch (Exception ignored) {
        }
    }

    /** Finds the closest cached icon within Hamming distance threshold for (pkg, activity). */
    Match findMatch(String pkg, String activity, byte[] hash) {
        if (pkg == null || hash == null || hash.length != HASH_BYTES) return null;
        String act = activity == null ? "" : activity;
        Match best = null;
        try (Cursor c = getReadableDatabase().query(
                TABLE,
                new String[]{"label", "hash", "norm_x", "norm_y"},
                "pkg=? AND (activity=? OR activity='')",
                new String[]{pkg, act},
                null, null, "updated_at DESC", "200")) {
            while (c.moveToNext()) {
                byte[] stored = c.getBlob(1);
                int dist = hammingDistance(hash, stored);
                if (dist <= MAX_HAMMING_BITS && (best == null || dist < best.distance)) {
                    best = new Match(c.getString(0), c.getFloat(2), c.getFloat(3), dist);
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }
}
