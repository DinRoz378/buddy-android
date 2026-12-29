package app.jardive.assistant;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Jardive's futuristic spatial/ambient HUD pill and razor-thin perimeter edge glow.
 *
 * - Idle: sleek translucent dark glassmorphic pill (#0D0F12 @ 85% alpha, 1dp hairline border
 *   in #38BDF8 / #E2E8F0, subtle breathing status dot) docked smoothly to the screen edge.
 * - Active (listening / executing / interrupted): expands into a compact tactical status bar
 *   showing animated audio/activity bars and a crisp single-line telemetry readout, accompanied
 *   by a 2dp translucent cyan perimeter screen-edge glow (FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE).
 */
final class JardiveHud {
    static final int BG_GLASS = 0xD90D0F12;       // #0D0F12 at 85% alpha
    static final int BORDER_CYAN = 0xAA38BDF8;    // #38BDF8 hairline
    static final int BORDER_SLATE = 0x55E2E8F0;   // #E2E8F0 hairline
    static final int CYAN = 0xFF38BDF8;
    static final int CYAN_GLOW = 0x9938BDF8;
    static final int CYAN_SOFT = 0x2638BDF8;
    static final int ALERT_RED = 0xFFFF3B30;
    static final int TEXT_PRIMARY = 0xFFE2E8F0;
    static final int TEXT_MUTED = 0xAA94A3B8;

    enum State {
        IDLE,
        LISTENING,
        EXECUTING,
        INTERRUPTED,
        PAUSED
    }

    private final Context ctx;
    private final WindowManager wm;
    private final float density;

    private LinearLayout pillView;
    private HandleView handleView;
    private DotView dotView;
    private BarsView barsView;
    private TextView telemetryView;
    private GradientDrawable pillBg;

    private EdgeGlowView edgeGlow;
    private WindowManager.LayoutParams edgeLp;
    private boolean edgeAttached;

    private State state = State.IDLE;
    private String readout = "";
    private boolean hudVisible = true;
    private ValueAnimator pulseAnim;
    private float pulsePhase;

    JardiveHud(Context ctx, WindowManager wm) {
        this.ctx = ctx;
        this.wm = wm;
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    /** Builds the compact glassmorphic pill view to replace the legacy bubble face. */
    LinearLayout buildPill() {
        pillView = new LinearLayout(ctx);
        pillView.setOrientation(LinearLayout.HORIZONTAL);
        pillView.setGravity(Gravity.CENTER_VERTICAL);
        pillView.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        pillView.setElevation(dp(6));
        pillView.setMinimumHeight(dp(36));

        pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(dp(20));
        pillBg.setColor(BG_GLASS);
        pillBg.setStroke(Math.max(1, dp(1)), BORDER_SLATE);
        pillView.setBackground(pillBg);

        handleView = new HandleView(ctx);
        pillView.addView(handleView, new LinearLayout.LayoutParams(dp(14), dp(54)));
        dotView = new DotView(ctx);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.setMarginEnd(dp(8));
        pillView.addView(dotView, dotLp);

        barsView = new BarsView(ctx);
        LinearLayout.LayoutParams barsLp = new LinearLayout.LayoutParams(dp(22), dp(16));
        barsLp.setMarginEnd(dp(8));
        barsView.setVisibility(View.GONE);
        pillView.addView(barsView, barsLp);

        telemetryView = new TextView(ctx);
        telemetryView.setText("JARDIVE");
        telemetryView.setTextColor(TEXT_PRIMARY);
        telemetryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        telemetryView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        telemetryView.setLetterSpacing(0.08f);
        telemetryView.setSingleLine(true);
        telemetryView.setEllipsize(TextUtils.TruncateAt.END);
        telemetryView.setMaxWidth(dp(210));
        pillView.addView(telemetryView);

        startPulse();
        applyState();
        return pillView;
    }

    /** Updates HUD state and single-line telemetry readout (main thread). */
    void setState(State next, String telemetry) {
        State s = next == null ? State.IDLE : next;
        String label = telemetry == null ? "" : telemetry.trim().toUpperCase(java.util.Locale.ROOT);
        if (s == state && label.equals(readout)) return;
        this.state = s;
        this.readout = label;
        applyState();
    }

    /** Maps a raw tool/activity label into concise tactical telemetry. */
    static String telemetryFor(String activity) {
        if (activity == null || activity.trim().isEmpty()) return "EXECUTING";
        String lower = activity.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("read") || lower.contains("screen") || lower.contains("scan") || lower.contains("find")) {
            return "SCANNING GRID";
        }
        if (lower.contains("tap") || lower.contains("click") || lower.contains("press")) {
            return "EXECUTING TAP";
        }
        if (lower.contains("type") || lower.contains("write")) {
            return "INJECTING TEXT";
        }
        if (lower.contains("scroll") || lower.contains("swipe")) {
            return "SCROLLING VIEW";
        }
        if (lower.contains("open")) {
            return "LAUNCHING APP";
        }
        if (lower.contains("shot") || lower.contains("capture") || lower.contains("som")) {
            return "CAPTURING SOM";
        }
        if (lower.contains("hint") || lower.contains("draw") || lower.contains("point")) {
            return "GUIDING USER";
        }
        if (lower.contains("listen")) {
            return "LISTENING";
        }
        if (lower.contains("interrupt")) {
            return "INTERRUPTED — LISTENING";
        }
        String up = activity.trim().toUpperCase(java.util.Locale.ROOT);
        return up.length() > 26 ? up.substring(0, 25) + "…" : up;
    }

    void setVisible(boolean visible) {
        this.hudVisible = visible;
        updateEdgeGlow();
    }

    private void applyState() {
        if (pillView == null) return;
        boolean active = state != State.IDLE;
        boolean showBars = state == State.LISTENING || state == State.EXECUTING || state == State.INTERRUPTED;

        int dotColor;
        int borderColor;
        String text;
        switch (state) {
            case LISTENING:
                dotColor = 0xFF22D3EE;
                borderColor = BORDER_CYAN;
                text = readout.isEmpty() ? "LISTENING" : readout;
                break;
            case EXECUTING:
                dotColor = CYAN;
                borderColor = BORDER_CYAN;
                text = readout.isEmpty() ? "EXECUTING" : readout;
                break;
            case INTERRUPTED:
                dotColor = ALERT_RED;
                borderColor = ALERT_RED;
                text = readout.isEmpty() ? "INTERRUPTED — LISTENING" : readout;
                break;
            case PAUSED:
                dotColor = 0xFFF59E0B;
                borderColor = 0xAAFFF59E & 0xAAF59E0B;
                text = readout.isEmpty() ? "PAUSED · TAP" : readout;
                break;
            default:
                dotColor = CYAN;
                borderColor = BORDER_SLATE;
                text = "JARDIVE";
                break;
        }

        int aiC = Prefs.aiColor(ctx);
        if (state == State.IDLE || state == State.EXECUTING) { dotColor = aiC; borderColor = (aiC & 0xFFFFFF) | 0xAA000000; }
        if (!active) {
            handleView.setColor(aiC); handleView.setVisibility(View.VISIBLE);
            dotView.setVisibility(View.GONE); barsView.setVisibility(View.GONE); telemetryView.setVisibility(View.GONE);
            pillView.setBackground(null); pillView.setElevation(0f); pillView.setMinimumHeight(0); pillView.setPadding(0,0,0,0);
        } else {
            handleView.setVisibility(View.GONE); dotView.setVisibility(View.VISIBLE); telemetryView.setVisibility(View.VISIBLE);
            pillView.setBackground(pillBg); pillView.setElevation(dp(6)); pillView.setMinimumHeight(dp(36));
            pillBg.setStroke(Math.max(1, dp(1)), borderColor); dotView.setColor(dotColor); barsView.setColor(dotColor);
            barsView.setVisibility(showBars ? View.VISIBLE : View.GONE); telemetryView.setText(text);
            telemetryView.setTextColor(TEXT_PRIMARY); pillView.setPaddingRelative(dp(13), dp(9), dp(14), dp(9));
        }

        if (pillView.isAttachedToWindow()) {
            pillView.animate()
                    .scaleX(active ? 1.02f : 1f)
                    .scaleY(active ? 1.02f : 1f)
                    .setDuration(180)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
        updateEdgeGlow();
    }

    private void startPulse() {
        if (pulseAnim != null) pulseAnim.cancel();
        pulseAnim = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        pulseAnim.setDuration(2200);
        pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnim.addUpdateListener(a -> {
            pulsePhase = (float) a.getAnimatedValue();
            if (handleView!=null&&handleView.getVisibility()==View.VISIBLE){handleView.setColor(Prefs.aiColor(ctx));handleView.setPhase(pulsePhase);}
            if (dotView!=null&&dotView.getVisibility()==View.VISIBLE) dotView.setPhase(pulsePhase, state!=State.IDLE);
            if (barsView != null && barsView.getVisibility() == View.VISIBLE) {
                barsView.setPhase(pulsePhase);
            }
            if (edgeGlow != null && edgeAttached) {
                edgeGlow.setPhase(pulsePhase, state == State.INTERRUPTED);
            }
        });
        pulseAnim.start();
    }

    private void updateEdgeGlow() {
        boolean shouldShow = hudVisible && (state == State.LISTENING || state == State.EXECUTING || state == State.INTERRUPTED);
        if (shouldShow && !edgeAttached) {
            attachEdgeGlow();
        } else if (!shouldShow && edgeAttached) {
            detachEdgeGlow();
        } else if (edgeAttached && edgeGlow != null) {
            edgeGlow.setPhase(pulsePhase, state == State.INTERRUPTED);
        }
    }

    private void attachEdgeGlow() {
        if (edgeAttached) return;
        try {
            edgeGlow = new EdgeGlowView(ctx);
            edgeLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            edgeLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            edgeLp.setFitInsetsTypes(0);
            wm.addView(edgeGlow, edgeLp);
            edgeAttached = true;
            edgeGlow.setAlpha(0f);
            edgeGlow.animate().alpha(1f).setDuration(200).start();
        } catch (Exception ignored) {
            edgeAttached = false;
            edgeGlow = null;
        }
    }

    private void detachEdgeGlow() {
        if (!edgeAttached || edgeGlow == null) return;
        final EdgeGlowView v = edgeGlow;
        edgeAttached = false;
        edgeGlow = null;
        try {
            wm.removeView(v);
        } catch (Exception ignored) {
        }
    }

    void destroy() {
        if (pulseAnim != null) {
            pulseAnim.cancel();
            pulseAnim = null;
        }
        detachEdgeGlow();
    }

    // -------------------------------------------------------------- custom views

    private static final class DotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color = CYAN;
        private float phase;
        private boolean active;

        DotView(Context ctx) {
            super(ctx);
        }

        void setColor(int c) {
            this.color = c;
            invalidate();
        }

        void setPhase(float p, boolean active) {
            this.phase = p;
            this.active = active;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float maxR = Math.min(cx, cy);
            float pulse = (float) (0.5 + 0.5 * Math.sin(phase));
            halo.setColor((color & 0x00FFFFFF) | (Math.round((active ? 110 : 65) * pulse + 30) << 24));
            c.drawCircle(cx, cy, maxR * (0.65f + 0.35f * pulse), halo);
            paint.setColor(color);
            c.drawCircle(cx, cy, maxR * (active ? 0.55f : 0.45f), paint);
        }
    }

    private static final class BarsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int color = CYAN;
        private float phase;

        BarsView(Context ctx) {
            super(ctx);
            paint.setStyle(Paint.Style.FILL);
        }

        void setColor(int c) {
            this.color = c;
            paint.setColor(c);
            invalidate();
        }

        void setPhase(float p) {
            this.phase = p;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int n = 5;
            float w = getWidth();
            float h = getHeight();
            float gap = w * 0.08f;
            float bw = (w - gap * (n - 1)) / n;
            paint.setColor(color);
            for (int i = 0; i < n; i++) {
                float wave = (float) Math.abs(Math.sin(phase * 1.8f + i * 0.85f));
                float bh = Math.max(h * 0.22f, h * (0.28f + 0.68f * wave));
                float left = i * (bw + gap);
                float top = (h - bh) / 2f;
                rect.set(left, top, left + bw, top + bh);
                c.drawRoundRect(rect, bw / 2f, bw / 2f, paint);
            }
        }
    }

    /** Razor-thin 2dp translucent perimeter screen-edge glow overlay (click-through). */
    private static final class EdgeGlowView extends View {
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint soft = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final float strokePx;
        private final float softPx;
        private float phase;
        private boolean alert;

        EdgeGlowView(Context ctx) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            strokePx = Math.max(2f, 2f * d);
            softPx = 8f * d;
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(strokePx);
            soft.setStyle(Paint.Style.STROKE);
            soft.setStrokeWidth(softPx);
        }

        void setPhase(float p, boolean alert) {
            this.phase = p;
            this.alert = alert;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float pulse = (float) (0.65 + 0.35 * Math.sin(phase));
            int base = alert ? 0x00FF3B30 : (Prefs.aiColor(getContext()) & 0x00FFFFFF);
            int softAlpha = Math.round(0x28 * pulse);
            int coreAlpha = Math.round(0xA8 * pulse);

            soft.setColor(base | (softAlpha << 24));
            float insetSoft = softPx / 2f;
            r.set(insetSoft, insetSoft, w - insetSoft, h - insetSoft);
            c.drawRoundRect(r, 12f, 12f, soft);

            border.setColor(base | (coreAlpha << 24));
            float inset = strokePx / 2f;
            r.set(inset, inset, w - inset, h - inset);
            c.drawRoundRect(r, 6f, 6f, border);
        }
    }

    private static final class HandleView extends View {
        private final Paint bg=new Paint(Paint.ANTI_ALIAS_FLAG),rim=new Paint(Paint.ANTI_ALIAS_FLAG),core=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r=new RectF(); private int color=CYAN; private float phase; private final float d;
        HandleView(Context c){super(c);d=c.getResources().getDisplayMetrics().density;bg.setColor(0xCC0B101B);rim.setStyle(Paint.Style.STROKE);rim.setStrokeWidth(Math.max(1f,d));rim.setColor(0x4DFFFFFF);}
        void setColor(int c){if(color!=c){color=c;invalidate();}}
        void setPhase(float p){phase=p;invalidate();}
        @Override protected void onDraw(Canvas c){
            float w=getWidth(),h=getHeight(),bw=6.5f*d,bh=h-6f*d,l=(w-bw)/2f,t=(h-bh)/2f;
            r.set(l,t,l+bw,t+bh);c.drawRoundRect(r,bw/2f,bw/2f,bg);c.drawRoundRect(r,bw/2f,bw/2f,rim);
            float u=(float)(0.55+0.45*Math.sin(phase)),cw=2.4f*d,ch=bh*0.56f;
            core.setColor((color&0xFFFFFF)|(Math.round(230*u)<<24));
            r.set((w-cw)/2f,(h-ch)/2f,(w+cw)/2f,(h+ch)/2f);c.drawRoundRect(r,cw/2f,cw/2f,core);
        }
    }
}
