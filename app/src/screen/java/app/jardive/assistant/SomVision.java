package app.jardive.assistant;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tier 2 Quota-Saving Set-of-Mark (SoM) & A1–F10 Grid Vision Annotator.
 *
 * - Draws high-contrast numbered badges ([1], [2], [3]...) over unlabeled clickable/interactive
 *   Accessibility nodes onto a downscaled 540p WebP (50% quality) bitmap.
 * - If zero clickable nodes exist (flat canvas, game, map, timeline), draws a faint A1–F10
 *   alphanumeric coordinate grid instead.
 * - Caches exact screen center coordinates for every badge [n] and maps any grid cell (e.g. C4)
 *   back to exact full-screen (x, y) pixel coordinates.
 * - Checks Tier 3 IconHashCache (16x16 perceptual hash, Hamming distance) to surface repeat hits.
 */
final class SomVision {
    static final int SHORT_SIDE_540P = 540;
    static final int WEBP_QUALITY = 50;
    static final int GRID_COLS = 6;   // A..F
    static final int GRID_ROWS = 10;  // 1..10

    private static final Pattern CELL_PATTERN = Pattern.compile("^\\s*([A-Fa-f])\\s*(10|[1-9])\\s*$");
    private static final Pattern BADGE_PATTERN = Pattern.compile("^\\s*\\[?(\\d{1,3})\\]?\\s*$");

    private static final Object LOCK = new Object();
    private static final Map<Integer, int[]> LAST_BADGES = new HashMap<>();
    private static int lastFullW = 1080;
    private static int lastFullH = 2400;

    private SomVision() {
    }

    /** Resolves a SoM badge ("[1]" / "1") or grid cell ("C4") to exact screen (x, y) pixels, or null. */
    static int[] resolve(String ref) {
        if (ref == null || ref.trim().isEmpty()) return null;
        String s = ref.trim();
        Matcher cm = CELL_PATTERN.matcher(s);
        if (cm.matches()) {
            int col = Character.toUpperCase(cm.group(1).charAt(0)) - 'A';
            int row = Integer.parseInt(cm.group(2)) - 1;
            synchronized (LOCK) {
                int x = Math.round(((col + 0.5f) / GRID_COLS) * lastFullW);
                int y = Math.round(((row + 0.5f) / GRID_ROWS) * lastFullH);
                return new int[]{x, y};
            }
        }
        Matcher bm = BADGE_PATTERN.matcher(s);
        if (bm.matches()) {
            int id = Integer.parseInt(bm.group(1));
            synchronized (LOCK) {
                int[] pt = LAST_BADGES.get(id);
                return pt == null ? null : new int[]{pt[0], pt[1]};
            }
        }
        return null;
    }

    /** Annotates a full-resolution screenshot with SoM badges (or A1–F10 grid) and encodes as 540p WebP @ 50%. */
    static JSONObject annotate(Context ctx, Bitmap full, List<AccessibilityNodeInfo> nodes,
                               String pkg, String activity) throws JSONException {
        int fw = full.getWidth();
        int fh = full.getHeight();
        float scale = Math.min(1f, (float) SHORT_SIDE_540P / Math.min(fw, fh));
        int sw = Math.max(1, Math.round(fw * scale));
        int sh = Math.max(1, Math.round(fh * scale));

        Bitmap scaled = Bitmap.createScaledBitmap(full, sw, sh, true);
        Bitmap canvasBmp = scaled.copy(Bitmap.Config.ARGB_8888, true);
        if (scaled != full) scaled.recycle();

        Canvas canvas = new Canvas(canvasBmp);
        Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeBg.setColor(0xE60D0F12);
        Paint badgeBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeBorder.setStyle(Paint.Style.STROKE);
        badgeBorder.setStrokeWidth(2f);
        badgeBorder.setColor(0xFF38BDF8);
        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.WHITE);
        textPaint.setTypeface(Typeface.MONOSPACE);
        textPaint.setFakeBoldText(true);
        textPaint.setTextSize(15f);
        textPaint.setTextAlign(Paint.Align.CENTER);

        Map<Integer, int[]> badgeMap = new HashMap<>();
        StringBuilder cachedHits = new StringBuilder();
        IconHashCache cache = IconHashCache.get(ctx);
        int nextId = 1;
        int totalClickable = 0;

        if (nodes != null) {
            Rect r = new Rect();
            for (AccessibilityNodeInfo n : nodes) {
                if (n == null || !n.isVisibleToUser()) continue;
                boolean interactive = n.isClickable() || n.isLongClickable() || n.isCheckable();
                if (!interactive) continue;
                totalClickable++;

                // Tier 1 skips already-labeled elements for SoM badges to save clutter & tokens
                CharSequence t = n.getText();
                CharSequence d = n.getContentDescription();
                boolean labeled = (t != null && t.toString().trim().length() > 0)
                        || (d != null && d.toString().trim().length() > 0);
                if (labeled) continue;

                n.getBoundsInScreen(r);
                if (r.isEmpty() || r.width() < 16 || r.height() < 16) continue;
                if (r.right < 0 || r.bottom < 0 || r.left > fw || r.top > fh) continue;

                int id = nextId++;
                int cx = Math.max(0, Math.min(fw - 1, r.centerX()));
                int cy = Math.max(0, Math.min(fh - 1, r.centerY()));
                badgeMap.put(id, new int[]{cx, cy});

                // Tier 3: check 16x16 perceptual hash cache for repeat unlabeled icons
                if (pkg != null && !pkg.isEmpty()) {
                    try {
                        int cl = Math.max(0, r.left);
                        int ct = Math.max(0, r.top);
                        int cw = Math.min(fw - cl, r.width());
                        int ch = Math.min(fh - ct, r.height());
                        if (cw >= 16 && ch >= 16) {
                            Bitmap crop = Bitmap.createBitmap(full, cl, ct, cw, ch);
                            byte[] h = IconHashCache.computeHash(crop);
                            crop.recycle();
                            IconHashCache.Match m = cache.findMatch(pkg, activity, h);
                            if (m != null) {
                                cachedHits.append(String.format(Locale.ROOT,
                                        " [%d]≈%s(dist=%d)", id, m.label, m.distance));
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }

                // Draw high-contrast badge on 540p bitmap
                float bx = r.left * scale;
                float by = r.top * scale;
                float bw = Math.max(22f, r.width() * scale);
                float bh = Math.max(22f, r.height() * scale);
                RectF box = new RectF(bx, by, bx + Math.min(34f, bw), by + Math.min(22f, bh));
                if (box.width() < 26f) box.right = box.left + 26f;
                if (box.height() < 18f) box.bottom = box.top + 18f;
                canvas.drawRoundRect(box, 5f, 5f, badgeBg);
                canvas.drawRoundRect(box, 5f, 5f, badgeBorder);
                canvas.drawText(String.valueOf(id), box.centerX(), box.centerY() + 5f, textPaint);
            }
        }

        boolean usedGrid = false;
        if (totalClickable == 0 || badgeMap.isEmpty()) {
            // Flat canvas/game/timeline fallback: draw faint A1–F10 coordinate grid
            usedGrid = totalClickable == 0;
            if (usedGrid) {
                Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
                line.setColor(0x5538BDF8);
                line.setStrokeWidth(1f);
                Paint gText = new Paint(Paint.ANTI_ALIAS_FLAG);
                gText.setColor(0xCCE2E8F0);
                gText.setTypeface(Typeface.MONOSPACE);
                gText.setTextSize(11f);
                gText.setTextAlign(Paint.Align.CENTER);

                float cellW = (float) sw / GRID_COLS;
                float cellH = (float) sh / GRID_ROWS;
                for (int c = 1; c < GRID_COLS; c++) {
                    float x = c * cellW;
                    canvas.drawLine(x, 0, x, sh, line);
                }
                for (int r = 1; r < GRID_ROWS; r++) {
                    float y = r * cellH;
                    canvas.drawLine(0, y, sw, y, line);
                }
                for (int r = 0; r < GRID_ROWS; r++) {
                    for (int c = 0; c < GRID_COLS; c++) {
                        String code = "" + (char) ('A' + c) + (r + 1);
                        canvas.drawText(code, c * cellW + cellW / 2f, r * cellH + cellH / 2f + 4f, gText);
                    }
                }
            }
        }

        synchronized (LOCK) {
            lastFullW = fw;
            lastFullH = fh;
            LAST_BADGES.clear();
            LAST_BADGES.putAll(badgeMap);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Bitmap.CompressFormat fmt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? Bitmap.CompressFormat.WEBP_LOSSY
                : Bitmap.CompressFormat.WEBP;
        canvasBmp.compress(fmt, WEBP_QUALITY, out);
        canvasBmp.recycle();
        full.recycle();

        StringBuilder note = new StringBuilder();
        note.append(String.format(Locale.ROOT,
                "SoM Screenshot %dx%d WebP@%d%% (screen %dx%d). ", sw, sh, WEBP_QUALITY, fw, fh));
        if (!badgeMap.isEmpty()) {
            note.append(String.format(Locale.ROOT,
                    "Unlabeled interactive nodes marked [1]-[%d]. Pass som=\"1\" (or tap ref) to click exact center coordinates.",
                    badgeMap.size()));
        } else if (usedGrid) {
            note.append("No clickable Accessibility nodes found; A1-F10 grid drawn. Reply with cell like \"C4\" to target its center.");
        } else {
            note.append("All clickable elements have labels in read_screen (0 vision tokens needed).");
        }
        if (cachedHits.length() > 0) {
            note.append(" Cached icon matches:").append(cachedHits);
        }

        return new JSONObject().put("content", new JSONArray()
                .put(new JSONObject().put("type", "image").put("mimeType", "image/webp")
                        .put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)))
                .put(new JSONObject().put("type", "text").put("text", note.toString())));
    }
}
