package app.jardive.assistant;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;

/**
 * Hand-drawn visual brush markup overlay for Guidance Mode (draw_visual_hint).
 *
 * Uses a full-screen click-through transparent View (FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE)
 * over SYSTEM_ALERT_WINDOW / TYPE_ACCESSIBILITY_OVERLAY to draw organic red (#FF3B30) marker
 * strokes with a dark drop shadow:
 * - "circle": slightly overlapping organic hand-drawn loop around the target bounds
 * - "underline": slightly curved horizontal brush stroke beneath the target element
 *
 * Lifecycle (zero extra API calls): 300ms PathMeasure stroke animation -> 3000ms hold -> 250ms fade out.
 */
final class BrushOverlay {
    private static final int MARKER_RED = 0xFFFF3B30;
    private static final int SHADOW_DARK = 0x88000000;
    private static final long DRAW_MS = 300L;
    private static final long HOLD_MS = 3000L;
    private static final long FADE_MS = 250L;

    private final Context ctx;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;

    private BrushView view;
    private ValueAnimator drawAnim;
    private ValueAnimator fadeAnim;
    private final Runnable startFade = this::beginFadeOut;

    BrushOverlay(Context ctx) {
        this.ctx = ctx;
        this.wm = ctx.getSystemService(WindowManager.class);
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    /** Shows an organic hand-drawn circle or underline around (x, y, width, height) on the main thread. */
    void show(final String type, final int x, final int y, final int width, final int height) {
        main.post(() -> showOnMain(type, x, y, width, height));
    }

    void clear() {
        main.post(this::dismissNow);
    }

    private void showOnMain(String type, int x, int y, int width, int height) {
        dismissNow();
        boolean underline = "underline".equalsIgnoreCase(type);
        RectF bounds = new RectF(x, y, x + Math.max(24, width), y + Math.max(24, height));
        Path stroke = underline ? buildUnderlinePath(bounds) : buildCirclePath(bounds);

        view = new BrushView(ctx, stroke, density);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);

        try {
            wm.addView(view, lp);
        } catch (Exception e) {
            view = null;
            return;
        }

        drawAnim = ValueAnimator.ofFloat(0f, 1f);
        drawAnim.setDuration(DRAW_MS);
        drawAnim.setInterpolator(new DecelerateInterpolator());
        drawAnim.addUpdateListener(a -> {
            if (view != null) view.setProgress((float) a.getAnimatedValue());
        });
        drawAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                main.postDelayed(startFade, HOLD_MS);
            }
        });
        drawAnim.start();
    }

    private void beginFadeOut() {
        final BrushView current = view;
        if (current == null) return;
        fadeAnim = ValueAnimator.ofFloat(1f, 0f);
        fadeAnim.setDuration(FADE_MS);
        fadeAnim.addUpdateListener(a -> {
            if (view == current) current.setAlpha((float) a.getAnimatedValue());
        });
        fadeAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (view == current) dismissNow();
            }
        });
        fadeAnim.start();
    }

    private void dismissNow() {
        main.removeCallbacks(startFade);
        if (drawAnim != null) {
            drawAnim.cancel();
            drawAnim = null;
        }
        if (fadeAnim != null) {
            fadeAnim.cancel();
            fadeAnim = null;
        }
        if (view != null) {
            try {
                wm.removeView(view);
            } catch (Exception ignored) {
            }
            view = null;
        }
    }

    /** Organic slightly overlapping hand-drawn elliptical loop around the target bounds. */
    private Path buildCirclePath(RectF bounds) {
        Path p = new Path();
        float pad = 10f * density;
        float cx = bounds.centerX();
        float cy = bounds.centerY();
        float rx = Math.max(18f * density, bounds.width() / 2f + pad);
        float ry = Math.max(18f * density, bounds.height() / 2f + pad);

        int steps = 44;
        double totalSweep = Math.PI * 2.14; // slight intentional overlap (~385 deg)
        double startAngle = -Math.PI * 0.62;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double a = startAngle + totalSweep * t;
            // Gentle deterministic organic wobble so it reads as hand-drawn marker ink
            float wobble = (float) (Math.sin(t * Math.PI * 5.0) * 2.8f + Math.cos(t * Math.PI * 3.0) * 1.9f) * density;
            float spiral = (float) (t * 2.5f * density);
            float px = cx + (float) Math.cos(a) * (rx + wobble + spiral * 0.5f);
            float py = cy + (float) Math.sin(a) * (ry + wobble * 0.8f - spiral * 0.35f);
            if (i == 0) p.moveTo(px, py);
            else p.lineTo(px, py);
        }
        return p;
    }

    /** Clean slightly curved horizontal hand-drawn brush stroke beneath the target bounds. */
    private Path buildUnderlinePath(RectF bounds) {
        Path p = new Path();
        float padX = 6f * density;
        float x1 = bounds.left - padX;
        float x2 = bounds.right + padX;
        float baseY = bounds.bottom + 5f * density;
        float midX = (x1 + x2) / 2f;
        float arch = -3.2f * density;

        p.moveTo(x1, baseY + 1.5f * density);
        p.quadTo(midX, baseY + arch, x2, baseY - 0.8f * density);
        return p;
    }

    private static final class BrushView extends View {
        private final PathMeasure measure;
        private final Path partial = new Path();
        private final Paint redPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float shadowDy;
        private float progress;

        BrushView(Context ctx, Path fullPath, float density) {
            super(ctx);
            this.measure = new PathMeasure(fullPath, false);
            this.shadowDy = 2.5f * density;

            float strokeW = Math.max(4f, 5.2f * density);
            redPaint.setStyle(Paint.Style.STROKE);
            redPaint.setColor(MARKER_RED);
            redPaint.setStrokeWidth(strokeW);
            redPaint.setStrokeCap(Paint.Cap.ROUND);
            redPaint.setStrokeJoin(Paint.Join.ROUND);

            shadowPaint.setStyle(Paint.Style.STROKE);
            shadowPaint.setColor(SHADOW_DARK);
            shadowPaint.setStrokeWidth(strokeW + 2.5f * density);
            shadowPaint.setStrokeCap(Paint.Cap.ROUND);
            shadowPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setProgress(float p) {
            this.progress = Math.max(0f, Math.min(1f, p));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float len = measure.getLength();
            if (len <= 0f || progress <= 0f) return;
            partial.reset();
            measure.getSegment(0f, len * progress, partial, true);
            // Dark drop shadow pass (hardware-accelerated safe)
            canvas.save();
            canvas.translate(0f, shadowDy);
            canvas.drawPath(partial, shadowPaint);
            canvas.restore();
            // High-contrast marker red pass
            canvas.drawPath(partial, redPaint);
        }
    }
}
