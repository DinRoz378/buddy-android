package app.jardive.assistant;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Persistent proot Daemon Watchdog.
 *
 * Keeps the local MCP / proot CLI bridge warm with automatic sub-second reconnection backoff
 * if Android's memory manager kills the child shell, and trims idle log buffers when no task
 * is active to keep memory footprint lean.
 */
final class ProotWatchdog {
    private static final long CHECK_INTERVAL_MS = 10_000L;
    private static final long MAX_LOG_BYTES = 128 * 1024L;

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int reconnectAttempt;

    private ProotWatchdog() {
    }

    static void start(final Context c) {
        if (!RUNNING.compareAndSet(false, true)) return;
        final Context app = c.getApplicationContext();
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!RUNNING.get()) return;
                tick(app);
                MAIN.postDelayed(this, CHECK_INTERVAL_MS);
            }
        }, CHECK_INTERVAL_MS);
    }

    static void stop() {
        RUNNING.set(false);
        MAIN.removeCallbacksAndMessages(null);
    }

    private static void tick(Context app) {
        try {
            boolean mcpWarm = McpServer.ready(0);
            if (!mcpWarm) {
                // Sub-second reconnect backoff (250ms, 500ms, 1000ms capped)
                long delay = Math.min(1000L, 250L << Math.min(2, reconnectAttempt++));
                MAIN.postDelayed(() -> {
                    try {
                        BuddyCore core = BuddyCore.get();
                        if (core != null) core.keepRunning();
                    } catch (Throwable ignored) {
                    }
                }, delay);
                return;
            }
            reconnectAttempt = 0;

            // Trim idle buffers when no task is actively running
            ChatHub hub = ChatHub.get(app);
            if (hub.runningCount() == 0) {
                trimIdleBuffers(app);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void trimIdleBuffers(Context app) {
        File log = new File(app.getCacheDir(), "helper.log");
        if (log.isFile() && log.length() > MAX_LOG_BYTES) {
            try {
                // Truncate overgrown helper log while idle
                new java.io.FileOutputStream(log, false).close();
            } catch (Throwable ignored) {
            }
        }
    }
}
