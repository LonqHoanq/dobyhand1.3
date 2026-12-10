package com.dobyhand.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import androidx.lifecycle.LifecycleService;

/**
 * Dich vu nen cua dobyhand.
 * Phan tach hoan toan 2 che do doc lap:
 *  - MODE_HAND  : chi chay camera nhan dien cu chi ban tay (bat dau thang o Den Xanh)
 *  - MODE_VOICE : chi chay micro nhan lenh giong noi (bat dau thang o Den Xanh)
 */
public class CameraService extends LifecycleService {

    public static final int STATE_OFF = 0;
    public static final int STATE_GREEN = 1;
    public static final int STATE_YELLOW = 2;

    public static volatile int state = STATE_OFF;
    public static volatile int runningMode = Prefs.MODE_HAND;
    public static volatile CameraService instance;

    public static final String ACTION_START_HAND = "com.dobyhand.app.START_HAND";
    public static final String ACTION_START_VOICE = "com.dobyhand.app.START_VOICE";
    public static final String ACTION_STOP = "com.dobyhand.app.STOP";

    private static final String CHANNEL_ID = "dobyhand_fg";
    private static final int NOTIF_ID = 1;

    private final GestureEngine engine = new GestureEngine();
    private HandTracker tracker;
    private Handler main;

    private boolean screenOn = true;
    private boolean thermalStop = false;
    private boolean holdForTest = false;
    private boolean voiceHeld = false;

    private SharedPreferences.OnSharedPreferenceChangeListener prefListener;
    private PowerManager.OnThermalStatusChangedListener thermalListener;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                screenOn = false;
                syncAll();
            } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                screenOn = true;
                syncAll();
            }
        }
    };

    private final VoiceEngine.Listener voiceListener = new VoiceEngine.Listener() {
        @Override
        public void onCommand(VoiceEngine.Cmd cmd, String heard) {
            onVoiceCommand(cmd);
        }

        @Override
        public void onFailed(String msg) {
            ControlService.toast("Mic: " + msg);
        }
    };

    private final HandTracker.Listener trackerListener = new HandTracker.Listener() {
        @Override
        public void onResult(float[] x, float[] y, int w, int h, long t) {
            if (x == null) {
                engine.onNoHand(t);
                return;
            }
            boolean yellow = (state == STATE_YELLOW);
            GestureEngine.Event ev = engine.onHand(x, y, w, h, t, yellow);
            if (ev != GestureEngine.Event.NONE) {
                postGesture(ev);
            }
        }

        @Override
        public void onError(String msg) {
            ControlService.toast(msg);
        }
    };

    private interface Job {
        void run(CameraService s);
    }

    private static void post(final Job job) {
        final CameraService s = instance;
        if (s == null) return;
        s.main.post(new Runnable() {
            @Override
            public void run() {
                if (instance == s) job.run(s);
            }
        });
    }

    public static void requestSetMode(final int lightState) {
        post(new Job() {
            @Override
            public void run(CameraService s) {
                s.setLightState(lightState);
            }
        });
    }

    public static void requestRedStop() {
        post(new Job() {
            @Override
            public void run(CameraService s) {
                s.triggerRedShutdown();
            }
        });
    }

    public static void requestStop() {
        post(new Job() {
            @Override
            public void run(CameraService s) {
                s.shutdown();
            }
        });
    }

    public static void setHold(final boolean hold) {
        post(new Job() {
            @Override
            public void run(CameraService s) {
                s.holdForTest = hold;
                s.syncAll();
            }
        });
    }

    public static boolean hasCameraPermission(Context c) {
        return c.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasMicPermission(Context c) {
        return c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        main = new Handler(Looper.getMainLooper());

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, f);
        }

        if (Build.VERSION.SDK_INT >= 29 && pm != null) {
            thermalListener = new PowerManager.OnThermalStatusChangedListener() {
                @Override
                public void onThermalStatusChanged(int status) {
                    onThermal(status);
                }
            };
            pm.addThermalStatusListener(thermalListener);
        }

        prefListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
            @Override
            public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
                loadConfig();
            }
        };
        Prefs.get(this).registerOnSharedPreferenceChangeListener(prefListener);

        tracker = new HandTracker(this, this, trackerListener, false, Prefs.useGpu(this));
        loadConfig();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        String action = intent == null ? null : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }

        int targetMode = ACTION_START_VOICE.equals(action) ? Prefs.MODE_VOICE : Prefs.MODE_HAND;

        // Kiem tra quyen TRUOC KHI goi startForeground (bat buoc tren Android 14!)
        if (targetMode == Prefs.MODE_HAND && !hasCameraPermission(this)) {
            ControlService.toast("Chưa có quyền camera");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (targetMode == Prefs.MODE_VOICE && !hasMicPermission(this)) {
            ControlService.toast("Chưa có quyền micro");
            stopSelf();
            return START_NOT_STICKY;
        }

        runningMode = targetMode;
        try {
            startForegroundCompat(targetMode);
        } catch (Throwable t) {
            ControlService.toast("Không thể chạy dịch vụ nền: " + t.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }

        holdForTest = false;
        engine.reset();
        loadConfig();
        state = STATE_GREEN;
        tracker.setAnalyzing(true);
        tracker.setStandbyLowFps(false);
        ControlService.onState(state, runningMode);
        syncAll();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (tracker != null) tracker.release();
        releaseVoice();
        try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 29 && thermalListener != null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) pm.removeThermalStatusListener(thermalListener);
        }
        if (prefListener != null) {
            Prefs.get(this).unregisterOnSharedPreferenceChangeListener(prefListener);
        }
        instance = null;
        state = STATE_OFF;
        ControlService.onState(STATE_OFF, runningMode);
        super.onDestroy();
    }

    private void setLightState(int mode) {
        if (state == STATE_OFF || state == mode) return;
        state = mode;
        engine.reset();
        tracker.setStandbyLowFps(mode == STATE_YELLOW);
        ControlService.onState(mode, runningMode);
    }

    private void triggerRedShutdown() {
        if (state == STATE_OFF) return;
        ControlService.flashRedAndRun(new Runnable() {
            @Override
            public void run() {
                shutdown();
            }
        });
    }

    private void shutdown() {
        if (tracker != null) tracker.stop();
        releaseVoice();
        state = STATE_OFF;
        ControlService.onState(STATE_OFF, runningMode);
        stopForeground(true);
        stopSelf();
    }

    private void loadConfig() {
        engine.cooldownMs = Prefs.cooldown(this);
        engine.holdMs = Prefs.hold(this);
        if (tracker != null) tracker.setFps(Prefs.fps(this), 10);
    }

    private void syncAll() {
        boolean on = state != STATE_OFF;
        boolean camWanted = on && (runningMode == Prefs.MODE_HAND) && screenOn && !thermalStop && !holdForTest;
        if (camWanted) tracker.start();
        else tracker.stop();

        boolean micWanted = on && (runningMode == Prefs.MODE_VOICE) && screenOn && !holdForTest;
        if (micWanted) acquireVoice();
        else releaseVoice();
    }

    private void acquireVoice() {
        if (voiceHeld) return;
        voiceHeld = true;
        VoiceEngine.get().acquire(this, voiceListener);
    }

    private void releaseVoice() {
        if (!voiceHeld) return;
        voiceHeld = false;
        VoiceEngine.get().release(voiceListener);
    }

    private void postGesture(final GestureEngine.Event ev) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (state == STATE_OFF || holdForTest) return;
                if (ev == GestureEngine.Event.YELLOW_TOGGLE) {
                    setLightState(state == STATE_GREEN ? STATE_YELLOW : STATE_GREEN);
                    return;
                }
                if (state != STATE_GREEN) return;
                ControlService.performGesture(CameraService.this, ev);
            }
        });
    }

    private void onVoiceCommand(VoiceEngine.Cmd cmd) {
        if (state == STATE_OFF || holdForTest) return;
        switch (cmd) {
            case GREEN:
                setLightState(STATE_GREEN);
                break;
            case YELLOW:
                setLightState(STATE_YELLOW);
                break;
            case RED:
                triggerRedShutdown();
                break;
            case STOP:
                if (state == STATE_GREEN) ControlService.perform(ControlService.Act.TAP);
                break;
            case UP:
                if (state == STATE_GREEN) ControlService.perform(ControlService.Act.SWIPE_DOWN);
                break;
            case DOWN:
                if (state == STATE_GREEN) ControlService.perform(ControlService.Act.SWIPE_UP);
                break;
            case LEFT:
                if (state == STATE_GREEN) ControlService.perform(ControlService.Act.SWIPE_RIGHT);
                break;
            case RIGHT:
                if (state == STATE_GREEN) ControlService.perform(ControlService.Act.SWIPE_LEFT);
                break;
            default:
                break;
        }
    }

    private void onThermal(final int status) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (status >= 4) {
                    tracker.setScale(0.35f);
                    if (!thermalStop) {
                        thermalStop = true;
                        ControlService.toast("Máy nóng, tạm dừng camera để bảo vệ máy.");
                    }
                } else {
                    thermalStop = false;
                    tracker.setScale(status == 3 ? 0.45f : (status == 2 ? 0.7f : 1f));
                }
                syncAll();
            }
        });
    }

    private void startForegroundCompat(int mode) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "dobyhand đang hoạt động",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stopIntent = new Intent(this, CameraService.class).setAction(ACTION_STOP);
        PendingIntent stop = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String modeLabel = (mode == Prefs.MODE_VOICE) ? "Chế độ Giọng nói (Mic)" : "Chế độ Vẫy tay (Camera)";
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        nb.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("dobyhand · " + modeLabel)
                .setContentText("Bấm để mở cài đặt hoặc tắt")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Đèn Đỏ (Tắt)", stop);
        Notification n = nb.build();

        if (Build.VERSION.SDK_INT >= 30) {
            int type = (mode == Prefs.MODE_VOICE)
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            startForeground(NOTIF_ID, n, type);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }
}
