package com.dobyhand.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.StorageService;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Nhan lenh giong noi tieng Viet (dobyhand):
 *  - Thu am truc tiep bang AudioRecord (AudioSource.MIC) nap vao Vosk offline -> on dinh tren HyperOS/Android 14
 *  - Phat muc am luong (volume) lien tuc cho thanh song am trong trang Test Mic
 *  - Tu dong du phong sang Android SpeechRecognizer (vi-VN) neu thieu model-vn hoac Vosk loi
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
    private static final int SAMPLE_RATE = 16000;
    private static final long MIN_GAP_MS = 900;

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
    private AudioRecord recorder;
    private Thread recordThread;
    private SpeechRecognizer androidSr;

    private volatile boolean active = false;
    private volatile boolean recording = false;
    private boolean useAndroidFallback = false;
    private boolean loading = false;
    private int refs = 0;

    private int processed = 0;
    private long lastCmdAt = 0;

    private VoiceEngine() {}

    public synchronized void acquire(Context ctx, Listener l) {
        app = ctx.getApplicationContext();
        if (!listeners.contains(l)) listeners.add(l);
        refs++;
        if (refs == 1) {
            active = true;
            startInternal();
        } else {
            String st = recording ? "Đang nghe (Vosk Offline)"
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
        return recording || androidSr != null;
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
            Log.w(TAG, "Khong co assets/model-vn, dung Android Speech");
            startAndroidFallback();
            return;
        }

        if (model != null) {
            startVoskAudioLoop();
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
                                if (refs > 0 && active) startVoskAudioLoop();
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

    private void startVoskAudioLoop() {
        stopVoskOnly();
        try {
            processed = 0;
            useAndroidFallback = false;
            recognizer = new Recognizer(model, (float) SAMPLE_RATE);

            int minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) minBuf = 4096;
            int bufSize = Math.max(minBuf * 2, 8192);

            recorder = createRecorder(MediaRecorder.AudioSource.MIC, bufSize);
            if (recorder == null) {
                recorder = createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufSize);
            }
            if (recorder == null) {
                throw new IOException("Không mở được AudioRecord (micro có thể đang bị app khác chiếm)");
            }

            recorder.startRecording();
            recording = true;
            status("Đang nghe (Vosk Offline)");

            final AudioRecord rec = recorder;
            final Recognizer rcg = recognizer;
            recordThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    short[] buf = new short[2048];
                    long lastVolAt = 0;
                    while (recording && active) {
                        int n = rec.read(buf, 0, buf.length);
                        if (n <= 0) continue;

                        long now = System.currentTimeMillis();
                        if (now - lastVolAt >= 80) {
                            lastVolAt = now;
                            double sum = 0;
                            for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                            float rms = (float) Math.sqrt(sum / n) / 32768f;
                            emitVolume(Math.min(1f, rms * 7f));
                        }

                        try {
                            if (rcg.acceptWaveForm(buf, n)) {
                                handle(extract(rcg.getResult(), "text"), true);
                            } else {
                                handle(extract(rcg.getPartialResult(), "partial"), false);
                            }
                        } catch (Throwable t) {
                            Log.e(TAG, "Vosk decode error", t);
                        }
                    }
                    emitVolume(0f);
                }
            }, "dobyhand-mic");
            recordThread.start();
        } catch (Throwable t) {
            Log.e(TAG, "startVoskAudioLoop failed, fallback Android Speech", t);
            stopVoskOnly();
            startAndroidFallback();
        }
    }

    private AudioRecord createRecorder(int source, int bufSize) {
        try {
            AudioRecord ar = new AudioRecord(
                    source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bufSize);
            if (ar.getState() == AudioRecord.STATE_INITIALIZED) {
                return ar;
            }
            ar.release();
        } catch (Throwable ignored) {}
        return null;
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
                                main.postDelayed(restartAndroid, 500);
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
        recording = false;
        Thread t = recordThread;
        recordThread = null;
        if (t != null) {
            try { t.join(350); } catch (Throwable ignored) {}
        }
        try {
            if (recorder != null) {
                recorder.stop();
                recorder.release();
            }
        } catch (Throwable ignored) {}
        try {
            if (recognizer != null) recognizer.close();
        } catch (Throwable ignored) {}
        recorder = null;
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
            case "suong":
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
