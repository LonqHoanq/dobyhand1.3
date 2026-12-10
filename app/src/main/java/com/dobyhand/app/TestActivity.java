package com.dobyhand.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;

import java.util.ArrayDeque;

/**
 * Trang Test Camera (dobyhand):
 *  - Ve anh camera lien tuc khong bi do, khung xuong cap nhat song song
 *  - Vien sang nhe bao quanh man hinh (Den Xanh / Den Vang / Nhay Den Do roi thoat)
 */
public class TestActivity extends ComponentActivity {

    private static final int REQ_CAM = 201;
    private static final String[] FINGER_NAMES = {"1 Cái", "2 Trỏ", "3 Giữa", "4 Áp út", "5 Út"};
    private static final String[] TABS = {"Khám phá", "Đang theo dõi", "Dành cho bạn"};
    private static final String[] VIDEOS = {
            "Video #1 · Mèo nhảy điệu Salsa 🐱",
            "Video #2 · Công thức mì cay 5 phút 🍜",
            "Video #3 · Review Đà Lạt mùa sương 🌲",
            "Video #4 · Mẹo dùng điện thoại rảnh tay ✋",
            "Video #5 · Nhạc chill học bài cuối tuần 🎧"
    };

    private Handler handler;
    private GlowView glowView;
    private HandView handView;
    private TextView tvLightBadge, tvSimTabs, tvSimVideo, tvSimPlay;
    private TextView tvFingers, tvPose, tvEvent, tvStats, tvLog;
    private Switch swReal;

    private HandTracker tracker;
    private final GestureEngine engine = new GestureEngine();

    private volatile Bitmap latestFrame;
    private volatile float[] latestX;
    private volatile float[] latestY;
    private volatile boolean[] latestFingers;

    private boolean running = false;
    private int lightState = CameraService.STATE_GREEN;

    private int curTab = 2;
    private int curVideo = 0;
    private boolean simPaused = false;
    private final ArrayDeque<String> logLines = new ArrayDeque<>();

    private final Runnable startCamRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            try {
                engine.cooldownMs = Prefs.cooldown(TestActivity.this);
                engine.holdMs = Prefs.hold(TestActivity.this);
                tracker = new HandTracker(TestActivity.this, TestActivity.this, trackerListener,
                        true, Prefs.useGpu(TestActivity.this));
                tracker.setFps(Prefs.fps(TestActivity.this), 10);
                tracker.setStandbyLowFps(lightState == CameraService.STATE_YELLOW);
                tracker.start();
            } catch (Throwable t) {
                addLog("Lỗi mở cam: " + t.getMessage());
                handView.setOverlayHint("Lỗi mở camera: " + t.getMessage());
            }
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (tracker != null) tvStats.setText(tracker.statsText());
            int k = engine.curKind;
            String pose = GestureEngine.KIND_NAMES[k];
            if (k != GestureEngine.K_NONE) {
                pose += " (" + engine.holdPercent(SystemClock.uptimeMillis()) + "%)";
            }
            tvPose.setText("Tư thế: " + pose);
            handler.postDelayed(this, 180);
        }
    };

    private final HandTracker.Listener trackerListener = new HandTracker.Listener() {
        @Override
        public void onFrame(final Bitmap copy) {
            latestFrame = copy;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || isDestroyed()) return;
                    handView.update(latestFrame, latestX, latestY, latestFingers);
                }
            });
        }

        @Override
        public void onResult(float[] x, float[] y, int w, int h, long t) {
            final float[] cx;
            final float[] cy;
            final boolean[] f;
            GestureEngine.Event ev = GestureEngine.Event.NONE;
            if (x == null) {
                engine.onNoHand(t);
                cx = null;
                cy = null;
                f = null;
            } else {
                cx = x.clone();
                cy = y.clone();
                f = GestureEngine.fingers(x, y, w, h);
                ev = engine.onHand(x, y, w, h, t, lightState == CameraService.STATE_YELLOW);
            }
            latestX = cx;
            latestY = cy;
            latestFingers = f;
            final GestureEngine.Event fev = ev;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || isDestroyed()) return;
                    handView.update(latestFrame, latestX, latestY, latestFingers);
                    showFingers(f);
                    if (fev != GestureEngine.Event.NONE) handleGesture(fev);
                }
            });
        }

        @Override
        public void onError(final String msg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    addLog("LỖI: " + msg);
                    handView.setOverlayHint(msg);
                    Toast.makeText(TestActivity.this, msg, Toast.LENGTH_LONG).show();
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handler = new Handler(Looper.getMainLooper());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(buildUi());
        applyLight(CameraService.STATE_GREEN);
        refreshSim();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!CameraService.hasCameraPermission(this)) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
        } else {
            startTracking();
        }
        handler.post(ticker);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(ticker);
        stopTracking();
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAM) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startTracking();
            } else {
                handView.setOverlayHint("Cần cấp quyền Camera để test");
                Toast.makeText(this, "Cần quyền Camera để test", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void startTracking() {
        if (running) return;
        running = true;
        CameraService.setHold(true);
        handler.postDelayed(startCamRunnable, 350);
    }

    private void stopTracking() {
        running = false;
        handler.removeCallbacks(startCamRunnable);
        if (tracker != null) {
            tracker.release();
            tracker = null;
        }
        CameraService.setHold(false);
        engine.reset();
    }

    private void applyLight(int st) {
        lightState = st;
        if (tracker != null) tracker.setStandbyLowFps(st == CameraService.STATE_YELLOW);
        if (st == CameraService.STATE_GREEN) {
            tvLightBadge.setText("🟢 ĐÈN XANH · Đang nhận diện");
            tvLightBadge.setTextColor(0xFF10B981);
            glowView.showSteady(0xFF10B981, Prefs.glowAlpha(this));
        } else if (st == CameraService.STATE_YELLOW) {
            tvLightBadge.setText("🟡 ĐÈN VÀNG · Tạm nghỉ (giơ ngón giữa để bật lại)");
            tvLightBadge.setTextColor(0xFFF59E0B);
            glowView.showSteady(0xFFF59E0B, Prefs.glowAlpha(this));
        }
    }

    private void triggerRedExit() {
        tvLightBadge.setText("🔴 ĐÈN ĐỎ · Đang tắt camera…");
        tvLightBadge.setTextColor(0xFFEF4444);
        stopTracking();
        glowView.flashRedAndHide(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) finish();
            }
        });
    }

    private void handleGesture(GestureEngine.Event ev) {
        if (ev == GestureEngine.Event.YELLOW_TOGGLE) {
            int next = (lightState == CameraService.STATE_GREEN)
                    ? CameraService.STATE_YELLOW : CameraService.STATE_GREEN;
            applyLight(next);
            String msg = (next == CameraService.STATE_YELLOW) ? "Ngón giữa → ĐÈN VÀNG (Tạm nghỉ)" : "Ngón giữa → ĐÈN XANH (Tiếp tục)";
            tvEvent.setText("🖕 " + msg);
            addLog(msg);
            return;
        }

        if (lightState != CameraService.STATE_GREEN) return;

        glowView.pulseAction(0xFF38BDF8);
        String msg;
        switch (ev) {
            case SPIDER_DOWN:
                curVideo = (curVideo + 1) % VIDEOS.length;
                simPaused = false;
                msg = "🕷 Tơ nhện XUỐNG → Video dưới (#" + (curVideo + 1) + ")";
                break;
            case SPIDER_UP:
                curVideo = (curVideo - 1 + VIDEOS.length) % VIDEOS.length;
                simPaused = false;
                msg = "🕷 Tơ nhện LÊN → Video trên (#" + (curVideo + 1) + ")";
                break;
            case POINT_LEFT:
                if (curTab > 0) curTab--;
                msg = "👈 Chỉ TRÁI → Tab \"" + TABS[curTab] + "\"";
                break;
            case POINT_RIGHT:
                if (curTab < TABS.length - 1) curTab++;
                msg = "👉 Chỉ PHẢI → Tab \"" + TABS[curTab] + "\"";
                break;
            case PAUSE_TOGGLE:
                simPaused = !simPaused;
                msg = simPaused ? "🖐 5 ngón → TẠM DỪNG video" : "🖐 5 ngón → TIẾP TỤC phát";
                break;
            default:
                return;
        }
        tvEvent.setText(msg);
        addLog(msg);
        refreshSim();

        if (swReal.isChecked()) {
            if (ControlService.isReady()) ControlService.performGesture(this, ev);
            else Toast.makeText(this, "Cần bật Trợ năng dobyhand để vuốt thật", Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshSim() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < TABS.length; i++) {
            if (i > 0) sb.append("   |   ");
            sb.append(i == curTab ? "【" + TABS[i] + "】" : TABS[i]);
        }
        tvSimTabs.setText(sb.toString());
        tvSimVideo.setText(VIDEOS[curVideo]);
        tvSimPlay.setText(simPaused ? "⏸ ĐANG TẠM DỪNG" : "▶ ĐANG PHÁT");
        tvSimPlay.setTextColor(simPaused ? 0xFFF59E0B : 0xFF10B981);
    }

    private void showFingers(boolean[] f) {
        if (f == null) {
            tvFingers.setText("Chưa phát hiện bàn tay trong khung hình");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            sb.append(FINGER_NAMES[i]).append(f[i] ? " ✓" : " ✗");
            if (i < 4) sb.append("  ·  ");
        }
        tvFingers.setText(sb.toString());
    }

    private void addLog(String line) {
        logLines.addFirst(line);
        while (logLines.size() > 8) logLines.removeLast();
        StringBuilder sb = new StringBuilder();
        for (String s : logLines) sb.append("• ").append(s).append('\n');
        tvLog.setText(sb.toString());
    }

    private View buildUi() {
        FrameLayout outer = new FrameLayout(this);
        outer.setBackgroundColor(0xFF0A0E14);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(24), dp(14), dp(28));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        outer.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("📷 Test Camera · dobyhand", 19, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeBtn = btn("Đóng", 0xFF1E293B, Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(closeBtn);
        root.addView(top);

        tvLightBadge = text("", 13.5f, 0xFF10B981);
        tvLightBadge.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(tvLightBadge, lpTop(6));

        DisplayMetrics dm = getResources().getDisplayMetrics();
        handView = new HandView(this);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (dm.widthPixels * 0.88f));
        hlp.topMargin = dp(10);
        root.addView(handView, hlp);

        LinearLayout lights = new LinearLayout(this);
        lights.setOrientation(LinearLayout.HORIZONTAL);
        lights.addView(btn("🟢 Đèn Xanh", 0xFF065F46, Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { applyLight(CameraService.STATE_GREEN); addLog("Bấm nút Đèn Xanh"); }
        }), weight(6));
        lights.addView(btn("🟡 Đèn Vàng", 0xFF78350F, Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { applyLight(CameraService.STATE_YELLOW); addLog("Bấm nút Đèn Vàng"); }
        }), weight(6));
        lights.addView(btn("🔴 Đèn Đỏ", 0xFF991B1B, Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { triggerRedExit(); }
        }), weight(0));
        root.addView(lights, lpTop(10));

        LinearLayout simCard = card();
        tvSimTabs = text("", 12.5f, 0xFF94A3B8);
        tvSimTabs.setGravity(Gravity.CENTER);
        simCard.addView(tvSimTabs);

        tvSimVideo = text("", 16.5f, Color.WHITE);
        tvSimVideo.setTypeface(Typeface.DEFAULT_BOLD);
        tvSimVideo.setGravity(Gravity.CENTER);
        simCard.addView(tvSimVideo, lpTop(10));

        tvSimPlay = text("", 13f, 0xFF10B981);
        tvSimPlay.setTypeface(Typeface.DEFAULT_BOLD);
        tvSimPlay.setGravity(Gravity.CENTER);
        simCard.addView(tvSimPlay, lpTop(6));
        root.addView(simCard, lpTop(10));

        LinearLayout infoCard = card();
        tvFingers = text("Chưa thấy tay", 13f, 0xFFE2E8F0);
        infoCard.addView(tvFingers);
        tvPose = text("Tư thế: -", 14f, 0xFF10B981);
        infoCard.addView(tvPose, lpTop(6));
        tvEvent = text("Hãy thử giơ tay trước camera…", 14.5f, 0xFFF59E0B);
        tvEvent.setTypeface(Typeface.DEFAULT_BOLD);
        infoCard.addView(tvEvent, lpTop(6));
        tvStats = text("Đang khởi động camera…", 11.5f, 0xFF94A3B8);
        tvStats.setTypeface(Typeface.MONOSPACE);
        infoCard.addView(tvStats, lpTop(8));
        root.addView(infoCard, lpTop(10));

        swReal = new Switch(this);
        swReal.setText("Thực thi vuốt thật bằng Trợ năng (nếu đã bật)");
        swReal.setTextColor(0xFFE2E8F0);
        swReal.setTextSize(13.5f);
        root.addView(swReal, lpTop(10));

        TextView logTitle = text("Nhật ký cử chỉ", 13.5f, 0xFF94A3B8);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(logTitle, lpTop(12));
        tvLog = text("", 12f, 0xFFCBD5E1);
        tvLog.setTypeface(Typeface.MONOSPACE);
        root.addView(tvLog, lpTop(4));

        glowView = new GlowView(this);
        outer.addView(glowView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return outer;
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF131A24);
        g.setStroke(dp(1), 0xFF222E3D);
        g.setCornerRadius(dp(14));
        box.setBackground(g);
        return box;
    }

    private Button btn(String s, int bg, int fg, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(13f);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setOnClickListener(l);
        return b;
    }

    private TextView text(String s, float sp, int c) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(c);
        return t;
    }

    private LinearLayout.LayoutParams weight(int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp.rightMargin = dp(rightDp);
        return lp;
    }

    private LinearLayout.LayoutParams lpTop(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
