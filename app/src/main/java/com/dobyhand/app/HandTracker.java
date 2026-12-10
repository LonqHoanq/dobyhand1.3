package com.dobyhand.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.Display;
import android.view.Surface;

import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Camera truoc + MediaPipe Hands.
 * Tach rieng luong Camera (camExec) va luong AI (inferExec) de camera KHONG BAO GIO bi do hinh.
 */
public final class HandTracker {

    public interface Listener {
        void onResult(float[] x, float[] y, int w, int h, long t);

        default void onFrame(Bitmap copy) {}

        default void onError(String msg) {}
    }

    private static final String TAG = "dobyhand";
    private static final long STALE_MS = 5000;

    private final Context app;
    private final LifecycleOwner owner;
    private final Listener listener;
    private final boolean wantFrames;
    private final boolean useGpu;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor mainExec = new Executor() {
        @Override
        public void execute(Runnable r) {
            main.post(r);
        }
    };

    private final ExecutorService camExec;
    private final ExecutorService inferExec;
    private final AtomicBoolean inferBusy = new AtomicBoolean(false);

    private volatile boolean analyzing = true;
    private volatile boolean standbyLowFps = false;
    private volatile int fpsActive = 15;
    private volatile int fpsIdle = 10;
    private volatile float scale = 1f;

    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private LiveData<CameraState> camLive;
    private Observer<CameraState> camObserver;
    private boolean wantRun = false;
    private boolean bound = false;
    private boolean binding = false;
    private boolean released = false;
    private int bindFails = 0;
    private int staleRebinds = 0;
    private int lastRotation = -1;
    private DisplayManager.DisplayListener displayListener;

    private volatile HandLandmarker landmarker;
    private volatile boolean loadingModel = false;

    // Luong camera
    private Bitmap rgba;
    private Bitmap rotBmp;
    private Canvas rotCanvas;
    private final Matrix rotMatrix = new Matrix();
    private long lastInferSubmit = 0;

    // Luong AI
    private final float[] lx = new float[21];
    private final float[] ly = new float[21];
    private long lastTs = 0;
    private int inferCount = 0;
    private volatile boolean handSeen = false;

    // Thong ke
    private volatile long lastFrameAt = 0;
    private volatile float statInferMs = 0f;
    private volatile float statRcvFps = 0f;
    private volatile float statProcFps = 0f;
    private volatile String statCam = "Đang mở…";
    private volatile String statDelegate = "Đang nạp…";
    private int winRcv = 0, winProc = 0;
    private long winStart = 0;

    public HandTracker(Context ctx, LifecycleOwner owner, Listener l, boolean wantFrames, boolean useGpu) {
        this.app = ctx.getApplicationContext();
        this.owner = owner;
        this.listener = l;
        this.wantFrames = wantFrames;
        this.useGpu = useGpu;
        this.camExec = Executors.newSingleThreadExecutor(makeThreadFactory("dobyhand-cam"));
        this.inferExec = Executors.newSingleThreadExecutor(makeThreadFactory("dobyhand-ai"));
    }

    private static ThreadFactory makeThreadFactory(final String name) {
        return new ThreadFactory() {
            @Override
            public Thread newThread(final Runnable r) {
                return new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
                        } catch (Throwable ignored) {}
                        r.run();
                    }
                }, name);
            }
        };
    }

    public void setAnalyzing(boolean on) {
        analyzing = on;
        if (!on) handSeen = false;
    }

    public void setStandbyLowFps(boolean low) {
        standbyLowFps = low;
    }

    public void setFps(int active, int idle) {
        fpsActive = Math.max(4, active);
        fpsIdle = Math.max(4, idle);
    }

    public void setScale(float s) {
        scale = s;
    }

    public boolean isBound() {
        return bound;
    }

    public String statsText() {
        return "Cam: " + statCam + "  |  Model: " + statDelegate
                + "\nFPS: " + String.format(Locale.US, "%.1f", statProcFps)
                + " / " + String.format(Locale.US, "%.1f", statRcvFps)
                + "  |  AI: " + String.format(Locale.US, "%.0f", statInferMs) + " ms";
    }

    public void start() {
        if (released) return;
        wantRun = true;
        ensureLandmarker();
        bind();
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 3000);
    }

    public void stop() {
        wantRun = false;
        main.removeCallbacks(watchdog);
        main.removeCallbacks(retryBind);
        unbind();
    }

    public void release() {
        stop();
        released = true;
        final HandLandmarker lm = landmarker;
        landmarker = null;
        try {
            inferExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (lm != null) lm.close();
                    } catch (Throwable ignored) {}
                }
            });
            inferExec.shutdown();
            camExec.shutdown();
        } catch (Throwable ignored) {}
    }

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!wantRun || released) return;
            long now = SystemClock.uptimeMillis();
            if (bound && lastFrameAt > 0 && now - lastFrameAt > STALE_MS) {
                staleRebinds++;
                unbind();
                bind();
                if (staleRebinds == 4 && listener != null) {
                    listener.onError("Camera không phản hồi, đã tự mở lại 4 lần.");
                }
            } else if (bound && now - lastFrameAt < 2000) {
                staleRebinds = 0;
            }
            main.postDelayed(this, 3000);
        }
    };

    private final Runnable retryBind = new Runnable() {
        @Override
        public void run() {
            if (wantRun && !released) bind();
        }
    };

    private boolean assetExists(String path) {
        try (InputStream is = app.getAssets().open(path)) {
            return is.available() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private void ensureLandmarker() {
        if (landmarker != null || loadingModel || released) return;
        loadingModel = true;
        inferExec.execute(new Runnable() {
            @Override
            public void run() {
                if (!assetExists("hand_landmarker.task")) {
                    loadingModel = false;
                    statDelegate = "Thiếu model";
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (listener != null) {
                                listener.onError("Thiếu file hand_landmarker.task trong assets.");
                            }
                        }
                    });
                    return;
                }
                HandLandmarker lm = null;
                String d = "CPU";
                if (useGpu) {
                    try {
                        lm = build(Delegate.GPU);
                        d = "GPU";
                    } catch (Throwable t) {
                        Log.w(TAG, "GPU fail, fallback CPU", t);
                        lm = null;
                    }
                }
                try {
                    if (lm == null) {
                        lm = build(Delegate.CPU);
                        d = "CPU";
                    }
                    landmarker = lm;
                    statDelegate = d;
                } catch (final Throwable t) {
                    Log.e(TAG, "Load model failed", t);
                    statDelegate = "Lỗi model";
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (listener != null) {
                                listener.onError("Không nạp được model tay: " + t.getMessage());
                            }
                        }
                    });
                } finally {
                    loadingModel = false;
                }
            }
        });
    }

    private HandLandmarker build(Delegate delegate) {
        BaseOptions base = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .setDelegate(delegate)
                .build();
        HandLandmarker.HandLandmarkerOptions opts = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .build();
        return HandLandmarker.createFromOptions(app, opts);
    }

    private void bind() {
        if (bound || binding || released || !wantRun) return;
        binding = true;
        final ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(app);
        future.addListener(new Runnable() {
            @Override
            public void run() {
                binding = false;
                try {
                    provider = future.get();
                    if (!wantRun || released) return;
                    doBind();
                    bindFails = 0;
                } catch (Throwable ex) {
                    Log.e(TAG, "bind camera error", ex);
                    bound = false;
                    bindFails++;
                    if (bindFails <= 3) {
                        main.postDelayed(retryBind, 2000);
                    } else if (listener != null) {
                        listener.onError("Không mở được camera trước: " + ex.getMessage());
                    }
                }
            }
        }, mainExec);
    }

    private void doBind() {
        provider.unbindAll();
        lastRotation = displayRotation();

        ImageAnalysis.Builder b = new ImageAnalysis.Builder()
                .setResolutionSelector(new ResolutionSelector.Builder()
                        .setResolutionStrategy(new ResolutionStrategy(new Size(320, 240),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build())
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setTargetRotation(lastRotation);

        analysis = b.build();
        analysis.setAnalyzer(camExec, new ImageAnalysis.Analyzer() {
            @Override
            public void analyze(ImageProxy image) {
                HandTracker.this.onCameraFrame(image);
            }
        });

        CameraSelector selector = CameraSelector.DEFAULT_FRONT_CAMERA;
        try {
            if (!provider.hasCamera(selector)) {
                selector = CameraSelector.DEFAULT_BACK_CAMERA;
            }
        } catch (Throwable ignored) {}

        lastFrameAt = SystemClock.uptimeMillis();
        Camera cam = provider.bindToLifecycle(owner, selector, analysis);
        bound = true;
        handSeen = false;

        camLive = cam.getCameraInfo().getCameraState();
        camObserver = new Observer<CameraState>() {
            @Override
            public void onChanged(CameraState st) {
                if (st == null) return;
                String s = st.getType().name();
                if (st.getError() != null) s += " (err " + st.getError().getCode() + ")";
                statCam = s;
            }
        };
        camLive.observe(owner, camObserver);

        if (displayListener == null) {
            displayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int id) {}
                @Override public void onDisplayRemoved(int id) {}
                @Override
                public void onDisplayChanged(int id) {
                    int r = displayRotation();
                    if (analysis != null && r != lastRotation) {
                        lastRotation = r;
                        analysis.setTargetRotation(r);
                    }
                }
            };
            try {
                ((DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE))
                        .registerDisplayListener(displayListener, main);
            } catch (Throwable ignored) {}
        }
    }

    private void unbind() {
        if (camLive != null && camObserver != null) {
            try { camLive.removeObserver(camObserver); } catch (Throwable ignored) {}
        }
        camLive = null;
        camObserver = null;
        if (provider != null && bound) {
            try { provider.unbindAll(); } catch (Throwable ignored) {}
        }
        if (displayListener != null) {
            try {
                ((DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE))
                        .unregisterDisplayListener(displayListener);
            } catch (Throwable ignored) {}
            displayListener = null;
        }
        bound = false;
        analysis = null;
        statCam = "Đã tắt";
    }

    private int displayRotation() {
        try {
            DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            return d != null ? d.getRotation() : Surface.ROTATION_0;
        } catch (Throwable e) {
            return Surface.ROTATION_0;
        }
    }

    /** Chay tren camExec: luon dong image nhanh, gui anh preview ngay, day AI sang inferExec. */
    private void onCameraFrame(ImageProxy image) {
        try {
            final long now = SystemClock.uptimeMillis();
            lastFrameAt = now;
            winRcv++;
            if (winStart == 0) winStart = now;
            if (now - winStart >= 1000) {
                float sec = (now - winStart) / 1000f;
                statRcvFps = winRcv / sec;
                statProcFps = winProc / sec;
                winRcv = 0;
                winProc = 0;
                winStart = now;
            }

            if (!analyzing) return;

            Bitmap src = toBitmapSafe(image);
            if (src == null) return;

            int rot = image.getImageInfo().getRotationDegrees();
            Bitmap use = src;
            if (rot != 0) {
                int w = src.getWidth(), h = src.getHeight();
                boolean swap = rot == 90 || rot == 270;
                int rw = swap ? h : w, rh = swap ? w : h;
                if (rotBmp == null || rotBmp.getWidth() != rw || rotBmp.getHeight() != rh) {
                    rotBmp = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
                    rotCanvas = new Canvas(rotBmp);
                }
                rotMatrix.reset();
                rotMatrix.postTranslate(-w / 2f, -h / 2f);
                rotMatrix.postRotate(rot);
                rotMatrix.postTranslate(rw / 2f, rh / 2f);
                rotCanvas.drawBitmap(src, rotMatrix, null);
                use = rotBmp;
            }

            // 1. Cap nhat khung hinh len man hinh Test NGAY LAP TUC (khong cho AI)
            if (wantFrames && listener != null) {
                listener.onFrame(use.copy(Bitmap.Config.ARGB_8888, false));
            }

            // 2. Gui sang luong AI neu AI dang ranh va du khoang cach FPS
            final HandLandmarker lm = landmarker;
            if (lm == null || released) return;

            float fps = standbyLowFps ? 6f : (handSeen ? fpsActive : fpsIdle);
            fps = Math.max(3f, fps * scale);
            long gap = (long) (1000f / fps);
            if (now - lastInferSubmit < gap) return;

            if (!inferBusy.compareAndSet(false, true)) return;
            lastInferSubmit = now;

            final Bitmap inferBmp = use.copy(Bitmap.Config.ARGB_8888, false);
            inferExec.execute(new Runnable() {
                @Override
                public void run() {
                    runInference(lm, inferBmp, now);
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "onCameraFrame error", t);
        } finally {
            try { image.close(); } catch (Throwable ignored) {}
        }
    }

    private void runInference(HandLandmarker lm, Bitmap bmp, long now) {
        try {
            if (released || bmp == null || bmp.isRecycled()) return;
            MPImage mp = new BitmapImageBuilder(bmp).build();
            long ts = Math.max(lastTs + 1, now);
            lastTs = ts;
            long t0 = System.nanoTime();
            HandLandmarkerResult result = lm.detectForVideo(mp, ts);
            float ms = (System.nanoTime() - t0) / 1e6f;
            mp.close();

            inferCount++;
            // Bo qua 2 khung khoi dong dau tien khi tinh trung binh ms
            if (inferCount > 2) {
                statInferMs = statInferMs == 0f ? ms : statInferMs * 0.8f + ms * 0.2f;
            }
            winProc++;

            int w = bmp.getWidth(), h = bmp.getHeight();
            List<List<NormalizedLandmark>> all = result.landmarks();
            if (all == null || all.isEmpty() || all.get(0).size() < 21) {
                handSeen = false;
                if (listener != null) listener.onResult(null, null, w, h, now);
            } else {
                List<NormalizedLandmark> pts = all.get(0);
                for (int i = 0; i < 21; i++) {
                    lx[i] = pts.get(i).x();
                    ly[i] = pts.get(i).y();
                }
                handSeen = true;
                if (listener != null) listener.onResult(lx, ly, w, h, now);
            }
        } catch (Throwable t) {
            Log.e(TAG, "runInference error", t);
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
            inferBusy.set(false);
        }
    }

    private Bitmap toBitmapSafe(ImageProxy image) {
        try {
            ImageProxy.PlaneProxy p = image.getPlanes()[0];
            int w = image.getWidth(), h = image.getHeight();
            ByteBuffer buf = p.getBuffer();
            if (p.getPixelStride() == 4 && p.getRowStride() == w * 4 && buf.remaining() >= w * h * 4) {
                if (rgba == null || rgba.getWidth() != w || rgba.getHeight() != h) {
                    rgba = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                }
                buf.rewind();
                rgba.copyPixelsFromBuffer(buf);
                return rgba;
            }
            return image.toBitmap();
        } catch (Throwable t) {
            Log.w(TAG, "toBitmapSafe fallback", t);
            return null;
        }
    }
}
