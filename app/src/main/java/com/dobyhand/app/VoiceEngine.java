package com.dobyhand.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.RecognitionListener;
import org.vosk.android.SpeechService;
import org.vosk.android.StorageService;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Nhan lenh giong noi tieng Viet:
 *  - Uu tien Vosk offline (khong ep grammar cung de tranh loi tren model HCLG tinh)
 *  - Tu dong du phong sang Android SpeechRecognizer (vi-VN) neu thieu model-vn hoac Vosk loi
 *  - Phat muc am luong (volume) de hien thi thanh song am trong trang Test Mic
 */
public final class VoiceEngine {

    public enum Cmd { UP, DOWN, LEFT, RIGHT, STOP, GREEN, YELLOW, RED }

    public interface Listener {
        void onCommand(Cmd cmd, String heard);

        default void onHeard(String text) {}

        default void onStatus(String status) {}

        default void onVolume(float level01) {}

        default void onFailed(String msg) {}
    }

    private static final String TAG = "dobyhand";
    private static final long MIN_GAP_MS = 950;

    private static VoiceEngine instance;

    public static synchronized VoiceEngine get() {
        if (instance == null) instance = new VoiceEngine();
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private Context app;
    private Model model;
    private Recognizer recognizer;
    private SpeechService speech;
    private SpeechRecognizer androidSr;
    private boolean useAndroidFallback = false;
    private boolean loading = false;
    private int refs = 0;

    private int processed = 0;
    private long lastCmdAt = 0;
    private volatile boolean active = false;

    private VoiceEngine() {}

    public synchronized void acquire(Context ctx, Listener l) {
        app = ctx.getApplicationContext();
        if (!listeners.contains(l)) listeners.add(l);
        refs++;
        if (refs == 1) {
            active = true;
            startInternal();
        } else {
            String st = speech != null ? "Đang nghe (Vosk Offline)"
                    : (androidSr != null ? "Đang nghe (Android Speech)" : "Đang khởi động micro…");
            status(st);
        }
    }

    public synchronized void release(Listener l) {
        if (!listeners.remove(l)) return;
        refs = Math.max(0, refs - 1);
        if (refs == 0) {
            active = false;
            stopInternal();
        }
    }

    public synchronized boolean isListening() {
        return speech != null || androidSr != null;
    }

    private boolean hasVoskAsset() {
        try {
            String[] list = app.getAssets().list("model-vn");
            return list != null && list.length > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private void startInternal() {
        if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Chưa có quyền micro");
            return;
        }

        if (!hasVoskAsset()) {
            Log.w(TAG, "Khong co assets/model-vn, chuyen sang Android SpeechRecognizer");
            startAndroidFallback();
            return;
        }

        if (model != null) {
            startVoskRecognizer();
            return;
        }
        if (loading) return;
        loading = true;
        status("Đang nạp model giọng nói offline…");
        try {
            StorageService.unpack(app, "model-vn", "model",
                    new StorageService.Callback<Model>() {
                        @Override
                        public void onComplete(Model m) {
                            synchronized (VoiceEngine.this) {
                                loading = false;
                                model = m;
                                if (refs > 0 && active) startVoskRecognizer();
                            }
                        }
                    },
                    new StorageService.Callback<IOException>() {
                        @Override
                        public void onComplete(IOException e) {
                            synchronized (VoiceEngine.this) {
                                loading = false;
                            }
                            Log.w(TAG, "Vosk unpack loi, dung Android Speech", e);
                            startAndroidFallback();
                        }
                    });
        } catch (Throwable t) {
            loading = false;
            Log.w(TAG, "Vosk init loi, dung Android Speech", t);
            startAndroidFallback();
        }
    }

    private void startVoskRecognizer() {
        try {
            processed = 0;
            useAndroidFallback = false;
            // Dung Recognizer tu do (khong ep grammar cung) de model small-vn-0.4 nhan chinh xac
            recognizer = new Recognizer(model, 16000.0f);
            speech = new SpeechService(recognizer, 16000.0f);
            speech.startListening(new RecognitionListener() {
                @Override
                public void onPartialResult(String hypothesis) {
                    String txt = extract(hypothesis, "partial");
                    if (!txt.isEmpty()) emitVolume(0.55f);
                    handle(txt, false);
                }

                @Override
                public void onResult(String hypothesis) {
                    String txt = extract(hypothesis, "text");
                    emitVolume(0.15f);
                    handle(txt, true);
                }

                @Override
                public void onFinalResult(String hypothesis) {
                    handle(extract(hypothesis, "text"), true);
                }

                @Override
                public void onError(Exception e) {
                    Log.e(TAG, "Vosk runtime error", e);
                    stopVoskOnly();
                    startAndroidFallback();
                }

                @Override
                public void onTimeout() {
                    emitVolume(0.05f);
                }
            });
            status("Đang nghe (Vosk Offline)");
        } catch (Throwable t) {
            Log.e(TAG, "Vosk start failed, fallback Android Speech", t);
            stopVoskOnly();
            startAndroidFallback();
        }
    }

    private void startAndroidFallback() {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!active || refs <= 0) return;
                if (!SpeechRecognizer.isRecognitionAvailable(app)) {
                    fail("Thiết bị không hỗ trợ nhận diện giọng nói và chưa có model offline.");
                    return;
                }
                useAndroidFallback = true;
                stopAndroidOnly();
                try {
                    androidSr = SpeechRecognizer.createSpeechRecognizer(app);
                    androidSr.setRecognitionListener(new android.speech.RecognitionListener() {
                        @Override public void onReadyForSpeech(Bundle params) {
                            status("Đang nghe (Android Speech)");
                        }
                        @Override public void onBeginningOfSpeech() {}
                        @Override public void onRmsChanged(float rmsdB) {
                            float lvl = Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f));
                            emitVolume(lvl);
                        }
                        @Override public void onBufferReceived(byte[] buffer) {}
                        @Override public void onEndOfSpeech() { emitVolume(0.05f); }
                        @Override public void onError(int error) {
                            emitVolume(0f);
                            if (active && refs > 0) {
                                main.postDelayed(restartAndroid, 450);
                            }
                        }
                        @Override public void onResults(Bundle results) {
                            ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                            if (list != null && !list.isEmpty()) {
                                handle(list.get(0), true);
                            }
                            if (active && refs > 0) {
                                main.postDelayed(restartAndroid, 200);
                            }
                        }
                        @Override public void onPartialResults(Bundle partialResults) {
                            ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                            if (list != null && !list.isEmpty()) {
                                handle(list.get(0), false);
                            }
                        }
                        @Override public void onEvent(int eventType, Bundle params) {}
                    });
                    listenAndroidOnce();
                } catch (Throwable t) {
                    fail("Không bật được micro: " + t.getMessage());
                }
            }
        });
    }

    private final Runnable restartAndroid = new Runnable() {
        @Override
        public void run() {
            if (active && refs > 0 && useAndroidFallback) {
                listenAndroidOnce();
            }
        }
    };

    private void listenAndroidOnce() {
        if (androidSr == null || !active) return;
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            androidSr.startListening(intent);
        } catch (Throwable t) {
            Log.w(TAG, "listenAndroidOnce error", t);
        }
    }

    private void stopVoskOnly() {
        try {
            if (speech != null) {
                speech.stop();
                speech.shutdown();
            }
        } catch (Throwable ignored) {}
        try {
            if (recognizer != null) recognizer.close();
        } catch (Throwable ignored) {}
        speech = null;
        recognizer = null;
    }

    private void stopAndroidOnly() {
        main.removeCallbacks(restartAndroid);
        final SpeechRecognizer sr = androidSr;
        androidSr = null;
        if (sr != null) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        sr.stopListening();
                        sr.cancel();
                        sr.destroy();
                    } catch (Throwable ignored) {}
                }
            });
        }
    }

    private void stopInternal() {
        stopVoskOnly();
        stopAndroidOnly();
        emitVolume(0f);
    }

    private static String extract(String json, String key) {
        try {
            return new JSONObject(json).optString(key, "");
        } catch (Exception e) {
            return "";
        }
    }

    private static String plain(String s) {
        String n = Normalizer.normalize(s.toLowerCase(), Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}+", "").replace('đ', 'd');
    }

    private void handle(final String text, boolean fin) {
        if (text == null) return;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            if (fin) synchronized (this) { processed = 0; }
            return;
        }
        final String[] tk = trimmed.split("\\s+");
        Cmd found = null;
        synchronized (this) {
            if (tk.length < processed) processed = 0;
            for (int i = processed; i < tk.length && found == null; i++) {
                found = parse(tk, i);
            }
            processed = fin ? 0 : tk.length;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onHeard(text);
            }
        });
        if (found != null) {
            long now = System.currentTimeMillis();
            boolean ok;
            synchronized (this) {
                ok = now - lastCmdAt >= MIN_GAP_MS;
                if (ok) lastCmdAt = now;
            }
            if (ok) {
                final Cmd c = found;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        for (Listener l : listeners) l.onCommand(c, text);
                    }
                });
            }
        }
    }

    private static Cmd parse(String[] tk, int i) {
        String w = plain(tk[i]);
        switch (w) {
            case "len":
            case "tren":
                return Cmd.UP;
            case "xuong":
            case "duoi":
            case "tiep":
                return Cmd.DOWN;
            case "trai":
                return Cmd.LEFT;
            case "phai":
                return Cmd.RIGHT;
            case "dung":
            case "ngung":
            case "chay":
                return Cmd.STOP;
            case "xanh":
            case "vang":
            case "do":
                if (i > 0 && plain(tk[i - 1]).equals("den")) {
                    return w.equals("xanh") ? Cmd.GREEN : (w.equals("vang") ? Cmd.YELLOW : Cmd.RED);
                }
                return null;
            default:
                return null;
        }
    }

    private void emitVolume(final float lvl) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onVolume(lvl);
            }
        });
    }

    private void status(final String s) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onStatus(s);
            }
        });
    }

    private void fail(final String msg) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) l.onFailed(msg);
            }
        });
    }
}
