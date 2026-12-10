package com.dobyhand.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Dich vu tro nang dobyhand:
 *  - Thuc hien vuot / cham man hinh he thong
 *  - Ve vien sang nhe lien tuc (Xanh / Vang) va nhay Do khi tat
 *  - Bong bong dieu khien noi tren man hinh
 */
public class ControlService extends AccessibilityService {

    public enum Act { SWIPE_UP, SWIPE_DOWN, SWIPE_LEFT, SWIPE_RIGHT, TAP }

    public static final int COLOR_GREEN = 0xFF10B981;
    public static final int COLOR_YELLOW = 0xFFF59E0B;
    public static final int COLOR_RED = 0xFFEF4444;
    public static final int COLOR_ACTION = 0xFF38BDF8;

    public static volatile ControlService instance;

    private WindowManager wm;
    private Handler main;

    private GlowView glow;
    private FrameLayout bubble;
    private TextView bubbleIcon;
    private WindowManager.LayoutParams bubbleLp;
    private LinearLayout menu;
    private boolean shown = false;
    private int bubbleSize;

    private final Runnable unlockBubble = new Runnable() {
        @Override
        public void run() {
            setBubbleTouchable(true);
        }
    };

    private interface Job {
        void run(ControlService s);
    }

    private static void post(final Job job) {
        final ControlService s = instance;
        if (s == null) return;
        s.main.post(new Runnable() {
            @Override
            public void run() {
                if (instance == s) job.run(s);
            }
        });
    }

    public static boolean isReady() {
        return instance != null;
    }

    public static void onState(final int state, final int mode) {
        post(new Job() {
            @Override
            public void run(ControlService s) {
                s.applyState(state, mode);
            }
        });
    }

    public static void perform(final Act a) {
        post(new Job() {
            @Override
            public void run(ControlService s) {
                s.doPerform(a);
            }
        });
    }

    /** Chuyen cu chi ban tay thanh thao tac he thong. */
    public static void performGesture(Context ctx, GestureEngine.Event ev) {
        boolean invV = Prefs.invV(ctx);
        boolean invH = Prefs.invH(ctx);
        switch (ev) {
            case PAUSE_TOGGLE:
                perform(Act.TAP);
                break;
            case SPIDER_UP:
                // Ban to nhen chong len -> vuot XUONG de xem video phia tren
                perform(invV ? Act.SWIPE_UP : Act.SWIPE_DOWN);
                break;
            case SPIDER_DOWN:
                // Ban to nhen chong xuong -> vuot LEN de xem video phia duoi
                perform(invV ? Act.SWIPE_DOWN : Act.SWIPE_UP);
                break;
            case POINT_LEFT:
                // Chi sang trai -> vuot sang PHAI de qua tab trai
                perform(invH ? Act.SWIPE_LEFT : Act.SWIPE_RIGHT);
                break;
            case POINT_RIGHT:
                // Chi sang phai -> vuot sang TRAI de qua tab phai
                perform(invH ? Act.SWIPE_RIGHT : Act.SWIPE_LEFT);
                break;
            default:
                break;
        }
    }

    public static void flashRedAndRun(final Runnable onDone) {
        final ControlService s = instance;
        if (s == null) {
            if (onDone != null) onDone.run();
            return;
        }
        post(new Job() {
            @Override
            public void run(ControlService svc) {
                if (svc.glow != null) {
                    svc.glow.flashRedAndHide(onDone);
                } else if (onDone != null) {
                    onDone.run();
                }
            }
        });
    }

    public static void toast(final String msg) {
        post(new Job() {
            @Override
            public void run(ControlService s) {
                Toast.makeText(s, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        main = new Handler(Looper.getMainLooper());
        bubbleSize = dp(50);
        instance = this;
        if (CameraService.state != CameraService.STATE_OFF) {
            applyState(CameraService.state, CameraService.runningMode);
        }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}

    @Override
    public boolean onUnbind(Intent intent) {
        hideOverlays();
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        hideOverlays();
        instance = null;
        super.onDestroy();
    }

    private void applyState(int state, int mode) {
        if (state == CameraService.STATE_OFF) {
            hideOverlays();
            return;
        }
        showOverlays();
        int ring = (state == CameraService.STATE_GREEN) ? COLOR_GREEN : COLOR_YELLOW;

        if (glow != null) {
            if (Prefs.glowOn(this)) {
                glow.showSteady(ring, Prefs.glowAlpha(this));
            } else {
                glow.hideGlow();
            }
        }

        if (bubble != null && bubbleIcon != null) {
            bubbleIcon.setText(mode == Prefs.MODE_VOICE ? "🎤" : "✋");
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xE8101620);
            bg.setStroke(dp(3), ring);
            bubble.setBackground(bg);
        }
    }

    private void doPerform(Act a) {
        switch (a) {
            case TAP: tap(); break;
            case SWIPE_UP: swipe(Act.SWIPE_UP); break;
            case SWIPE_DOWN: swipe(Act.SWIPE_DOWN); break;
            case SWIPE_LEFT: swipe(Act.SWIPE_LEFT); break;
            case SWIPE_RIGHT: swipe(Act.SWIPE_RIGHT); break;
        }
        if (glow != null && Prefs.glowOn(this)) {
            glow.pulseAction(COLOR_ACTION);
        }
    }

    private void swipe(Act dir) {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        float w = dm.widthPixels;
        float h = dm.heightPixels;
        float len = Prefs.swipeLen(this) / 100f;
        float cx = w / 2f;
        float cy = h / 2f;
        float x1 = cx, y1 = cy, x2 = cx, y2 = cy;
        long dur;
        if (dir == Act.SWIPE_UP) {
            y1 = cy + len * h / 2f;
            y2 = cy - len * h / 2f;
            dur = 210;
        } else if (dir == Act.SWIPE_DOWN) {
            y1 = cy - len * h / 2f;
            y2 = cy + len * h / 2f;
            dur = 210;
        } else {
            float hl = Math.min(0.8f, len * 1.45f);
            if (dir == Act.SWIPE_LEFT) {
                x1 = cx + hl * w / 2f;
                x2 = cx - hl * w / 2f;
            } else {
                x1 = cx - hl * w / 2f;
                x2 = cx + hl * w / 2f;
            }
            dur = 190;
        }
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        dispatch(p, dur);
    }

    private void tap() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        Path p = new Path();
        p.moveTo(dm.widthPixels / 2f, dm.heightPixels / 2f);
        dispatch(p, 55);
    }

    private void dispatch(Path p, long dur) {
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, dur);
        GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        hideMenu();
        setBubbleTouchable(false);
        main.removeCallbacks(unlockBubble);
        main.postDelayed(unlockBubble, dur + 220);
        dispatchGesture(g, null, null);
    }

    private void showOverlays() {
        if (shown) return;
        shown = true;
        try {
            glow = new GlowView(this);
            WindowManager.LayoutParams glp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            if (Build.VERSION.SDK_INT >= 28) {
                glp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            wm.addView(glow, glp);

            bubble = new FrameLayout(this);
            bubbleIcon = new TextView(this);
            bubbleIcon.setText("✋");
            bubbleIcon.setTextSize(22f);
            bubbleIcon.setGravity(Gravity.CENTER);
            bubble.addView(bubbleIcon, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            bubbleLp = new WindowManager.LayoutParams(
                    bubbleSize, bubbleSize,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            bubbleLp.gravity = Gravity.TOP | Gravity.START;
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            bubbleLp.x = 0;
            bubbleLp.y = (int) (dm.heightPixels * 0.35f);
            bubble.setOnTouchListener(new BubbleTouch());
            wm.addView(bubble, bubbleLp);
        } catch (Throwable ex) {
            shown = false;
            Toast.makeText(this, "Không hiện được lớp phủ: " + ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void hideOverlays() {
        if (!shown) return;
        shown = false;
        hideMenu();
        if (main != null) main.removeCallbacks(unlockBubble);
        try { if (glow != null) wm.removeViewImmediate(glow); } catch (Throwable ignored) {}
        try { if (bubble != null) wm.removeViewImmediate(bubble); } catch (Throwable ignored) {}
        glow = null;
        bubble = null;
        bubbleIcon = null;
    }

    private void setBubbleTouchable(boolean touchable) {
        if (bubble == null || bubbleLp == null) return;
        if (touchable) {
            bubbleLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            bubbleLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        try { wm.updateViewLayout(bubble, bubbleLp); } catch (Throwable ignored) {}
    }

    private class BubbleTouch implements View.OnTouchListener {
        private float downX, downY;
        private int startX, startY;
        private boolean dragging;
        private final int slop = ViewConfiguration.get(ControlService.this).getScaledTouchSlop();

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    startX = bubbleLp.x;
                    startY = bubbleLp.y;
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        hideMenu();
                    }
                    if (dragging) {
                        bubbleLp.x = startX + (int) dx;
                        bubbleLp.y = startY + (int) dy;
                        try { wm.updateViewLayout(bubble, bubbleLp); } catch (Throwable ignored) {}
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (dragging) snapToEdge();
                    else toggleMenu();
                    return true;
                default:
                    return true;
            }
        }
    }

    private void snapToEdge() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        int center = bubbleLp.x + bubbleSize / 2;
        bubbleLp.x = center < dm.widthPixels / 2 ? 0 : dm.widthPixels - bubbleSize;
        bubbleLp.y = Math.max(0, Math.min(bubbleLp.y, dm.heightPixels - bubbleSize));
        try { wm.updateViewLayout(bubble, bubbleLp); } catch (Throwable ignored) {}
    }

    private void toggleMenu() {
        if (menu != null) hideMenu();
        else showMenu();
    }

    private void showMenu() {
        final boolean green = CameraService.state == CameraService.STATE_GREEN;
        final boolean isVoice = CameraService.runningMode == Prefs.MODE_VOICE;

        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF5121822);
        bg.setStroke(dp(1), 0xFF283546);
        bg.setCornerRadius(dp(16));
        menu.setBackground(bg);
        menu.setPadding(dp(8), dp(8), dp(8), dp(8));

        menu.addView(menuItem("⚙  Mở dobyhand", new Runnable() {
            @Override public void run() { hideMenu(); openActivity(MainActivity.class); }
        }));
        menu.addView(menuItem(isVoice ? "🎤  Trang Test Mic" : "📷  Trang Test Camera", new Runnable() {
            @Override public void run() {
                hideMenu();
                openActivity(isVoice ? VoiceTestActivity.class : TestActivity.class);
            }
        }));
        menu.addView(menuItem(green ? "🟡  Đèn Vàng (Tạm nghỉ)" : "🟢  Đèn Xanh (Tiếp tục)", new Runnable() {
            @Override public void run() {
                hideMenu();
                CameraService.requestSetMode(green ? CameraService.STATE_YELLOW : CameraService.STATE_GREEN);
            }
        }));
        menu.addView(menuItem("🔴  Đèn Đỏ (Tắt hẳn)", new Runnable() {
            @Override public void run() {
                hideMenu();
                CameraService.requestRedStop();
            }
        }));

        menu.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE) hideMenu();
                return false;
            }
        });

        menu.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int mw = menu.getMeasuredWidth();
        int mh = menu.getMeasuredHeight();

        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        boolean onLeft = bubbleLp.x + bubbleSize / 2 < dm.widthPixels / 2;
        lp.x = onLeft ? bubbleLp.x + bubbleSize + dp(8) : bubbleLp.x - mw - dp(8);
        lp.y = Math.max(0, Math.min(bubbleLp.y, dm.heightPixels - mh));
        try { wm.addView(menu, lp); } catch (Throwable ex) { menu = null; }
    }

    private TextView menuItem(String text, final Runnable action) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFF1F5F9);
        t.setTextSize(14.5f);
        t.setPadding(dp(14), dp(11), dp(18), dp(11));
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return t;
    }

    private void hideMenu() {
        if (menu == null) return;
        try { wm.removeViewImmediate(menu); } catch (Throwable ignored) {}
        menu = null;
    }

    private void openActivity(Class<?> cls) {
        try {
            Intent i = new Intent(this, cls);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Throwable ex) {
            Toast.makeText(this, "Kéo thanh thông báo và bấm vào thông báo dobyhand.", Toast.LENGTH_LONG).show();
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
