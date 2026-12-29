package app.jardive.assistant;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Local zero-API-token mid-speech interrupt monitor.
 *
 * Runs Android's on-device SpeechRecognizer with EXTRA_PARTIAL_RESULTS=true in a low-power
 * continuous loop while voice mode is active and a task is executing. When any interrupt keyword
 * ("wait", "stop", "no", "hold on", "cancel") matches on partial results:
 *   1. Immediately sends SIGINT to the active proot CLI agent process.
 *   2. Clears any queued Accessibility gestures.
 *   3. Updates the HUD telemetry readout to "INTERRUPTED — LISTENING".
 *   4. Captures the remainder of the spoken sentence via onResults() and re-prompts the agent:
 *      "User interrupted mid-task with new instruction: <transcribed_text>"
 */
final class VoiceInterruptMonitor {
    private static final Pattern INTERRUPT_KEYWORDS = Pattern.compile(
            "\\b(wait|stop|no|hold on|cancel)\\b", Pattern.CASE_INSENSITIVE);

    interface Callback {
        void onKeywordMatched(String partial);
        void onSteerInstruction(String fullText);
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private boolean active;
    private boolean awaitingRemainder;
    private String activeChatId;
    private Callback callback;

    VoiceInterruptMonitor(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    boolean isActive() {
        return active;
    }

    /** Starts continuous partial-result listening while a task is running. */
    void start(final String chatId, final Callback cb) {
        main.post(() -> {
            if (!SpeechRecognizer.isRecognitionAvailable(ctx) || !Voice.micAllowed(ctx)) return;
            this.activeChatId = chatId;
            this.callback = cb;
            this.active = true;
            this.awaitingRemainder = false;
            beginListen();
        });
    }

    void stop() {
        main.post(() -> {
            active = false;
            awaitingRemainder = false;
            activeChatId = null;
            callback = null;
            destroyRecognizer();
        });
    }

    /** Checks whether a partial transcript contains an interrupt keyword. */
    static boolean matchesInterrupt(String text) {
        return text != null && INTERRUPT_KEYWORDS.matcher(text).find();
    }

    /** Convenience helper that wires SIGINT, gesture clearing, HUD state, and agent re-prompting. */
    void interruptActiveTask(String chatId) {
        if (chatId != null && !chatId.isEmpty()) {
            try {
                String tag = McpServer.runTag(chatId);
                Helper.run(ctx, "interrupt", chatId, tag);
            } catch (Exception ignored) {
            }
        }
        ScreenLayer layer = BuddyCore.get() == null ? null : BuddyCore.get().screen();
        if (layer != null) {
            layer.control("interrupt", chatId);
        }
    }

    private void beginListen() {
        if (!active) return;
        destroyRecognizer();
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
            recognizer.setRecognitionListener(listener);
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
            recognizer.startListening(intent);
        } catch (Exception ignored) {
            scheduleRestart(750);
        }
    }

    private void scheduleRestart(long delayMs) {
        main.postDelayed(() -> {
            if (active && !awaitingRemainder) beginListen();
        }, delayMs);
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (Exception ignored) {
            }
            recognizer = null;
        }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle params) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float rmsdB) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}

        @Override
        public void onError(int error) {
            if (!active) return;
            awaitingRemainder = false;
            scheduleRestart(error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 1200 : 400);
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            if (!active || awaitingRemainder || partialResults == null) return;
            ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (list == null || list.isEmpty()) return;
            String text = list.get(0);
            if (matchesInterrupt(text)) {
                awaitingRemainder = true;
                interruptActiveTask(activeChatId);
                if (callback != null) callback.onKeywordMatched(text);
            }
        }

        @Override
        public void onResults(Bundle results) {
            if (!active) return;
            ArrayList<String> list = results == null ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            String full = (list == null || list.isEmpty()) ? "" : list.get(0).trim();
            if (awaitingRemainder) {
                awaitingRemainder = false;
                if (!full.isEmpty() && callback != null) {
                    String msg = "User interrupted mid-task with new instruction: " + full;
                    callback.onSteerInstruction(msg);
                }
            }
            scheduleRestart(250);
        }

        @Override public void onEvent(int eventType, Bundle params) {}
    };
}
