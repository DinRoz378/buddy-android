package app.jardive.assistant;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.Display;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Event-Driven Pixel-Diff Settle Gate.
 *
 * After any tap or swipe, tracks TYPE_WINDOW_CONTENT_CHANGED timestamps and compares downsampled
 * 32x32 luma grayscale frames every 200ms locally on CPU. Blocks briefly until consecutive frames
 * stabilize (mean luma diff below threshold) before capturing the next screen state — preventing
 * wasted vision/API calls during loading spinners or animations.
 */
final class PixelDiffGate {
    private static final int SAMPLE_SIZE = 32;
    private static final long POLL_MS = 200L;
    private static final long MAX_WAIT_MS = 1400L;
    private static final float STABLE_THRESHOLD = 3.5f; // out of 255 mean abs luma diff

    private static volatile long lastContentChangeAt;

    private PixelDiffGate() {
    }

    /** Called by ScreenService on TYPE_WINDOW_CONTENT_CHANGED events. */
    static void onContentChanged() {
        lastContentChangeAt = SystemClock.elapsedRealtime();
    }

    static long lastContentChange() {
        return lastContentChangeAt;
    }

    /** Downsamples a bitmap to a 32x32 luma grayscale array (1024 bytes). */
    static byte[] toLuma32(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        Bitmap small = Bitmap.createScaledBitmap(src, SAMPLE_SIZE, SAMPLE_SIZE, true);
        int count = SAMPLE_SIZE * SAMPLE_SIZE;
        int[] px = new int[count];
        small.getPixels(px, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE);
        if (small != src) small.recycle();
        byte[] out = new byte[count];
        for (int i = 0; i < count; i++) {
            int p = px[i];
            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            out[i] = (byte) ((77 * r + 150 * g + 29 * b) >> 8);
        }
        return out;
    }

    /** Mean absolute luma difference (0..255) between two 32x32 luma frames. */
    static float meanDiff(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) return 255f;
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs((a[i] & 0xFF) - (b[i] & 0xFF));
        }
        return (float) sum / a.length;
    }

    /**
     * Waits (off the main thread) until consecutive 32x32 luma frames settle or MAX_WAIT_MS elapses.
     * Respects Android's takeScreenshot rate limit gracefully by checking content-change events too.
     */
    static void waitUntilSettled(ScreenService svc, long maxWaitMs) {
        if (svc == null) return;
        long deadline = SystemClock.elapsedRealtime() + Math.max(POLL_MS, Math.min(MAX_WAIT_MS, maxWaitMs));
        byte[] prev = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            byte[] curr = grabLuma32(svc);
            if (curr != null && prev != null) {
                if (meanDiff(prev, curr) <= STABLE_THRESHOLD) {
                    return;
                }
            }
            if (curr != null) {
                prev = curr;
            } else if (SystemClock.elapsedRealtime() - lastContentChangeAt > 350L) {
                // Screenshot rate-limited; fall back to quiet content-change window
                return;
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static byte[] grabLuma32(ScreenService svc) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<byte[]> ref = new AtomicReference<>();
        try {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.getMainExecutor(), new AccessibilityService.TakeScreenshotCallback() {
                @Override
                public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(result.getHardwareBuffer(), result.getColorSpace());
                        if (hw != null) {
                            Bitmap sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                            hw.recycle();
                            if (sw != null) {
                                ref.set(toLuma32(sw));
                                sw.recycle();
                            }
                        }
                        result.getHardwareBuffer().close();
                    } catch (Throwable ignored) {
                    }
                    latch.countDown();
                }

                @Override
                public void onFailure(int errorCode) {
                    latch.countDown();
                }
            });
            latch.await(350, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
        return ref.get();
    }
}
