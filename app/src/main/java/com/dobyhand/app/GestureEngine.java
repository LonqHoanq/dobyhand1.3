package com.dobyhand.app;

/**
 * Nhan dien cu chi ban tay chinh xac theo logic ban HTML:
 *  - SPIDER_UP      : ban to nhen (ngon 2 + 5 mo, 3 & 4 cup), 2 ngon chong len  -> vuot xuong (xem video tren)
 *  - SPIDER_DOWN    : ban to nhen (ngon 2 + 5 mo, 3 & 4 cup), 2 ngon chong xuong-> vuot len (xem video duoi)
 *  - POINT_LEFT     : chi mo ngon 1 (cai) hoac ngon 5 (ut), chi sang trai       -> vuot sang phai (qua tab trai)
 *  - POINT_RIGHT    : chi mo ngon 1 (cai) hoac ngon 5 (ut), chi sang phai       -> vuot sang trai (qua tab phai)
 *  - PAUSE_TOGGLE   : xoe ca 5 ngon tay                                         -> dung / tiep tuc video
 *  - YELLOW_TOGGLE  : chi gio ngon giua (ngon 3), cup 4 ngon con lai            -> bat/tat Den Vang (tam nghi)
 *
 * Bo loc chong chap chon (anti-flicker):
 *  - Neu tay o giua khung hinh ma mat tam thoi (< 400ms), giu nguyen trang thai, khong reset nham.
 *  - Neu tay di ra sat vien khung hinh roi mat, reset ngay (nguoi dung da ha tay).
 */
public class GestureEngine {

    public enum Event {
        NONE,
        SPIDER_UP,
        SPIDER_DOWN,
        POINT_LEFT,
        POINT_RIGHT,
        PAUSE_TOGGLE,
        YELLOW_TOGGLE
    }

    public static final int K_NONE = 0;
    public static final int K_SPIDER_UP = 1;
    public static final int K_SPIDER_DOWN = 2;
    public static final int K_POINT_LEFT = 3;
    public static final int K_POINT_RIGHT = 4;
    public static final int K_PAUSE = 5;
    public static final int K_YELLOW = 6;

    public static final String[] KIND_NAMES = {
            "Chưa có cử chỉ",
            "Tơ nhện LÊN (video trên)",
            "Tơ nhện XUỐNG (video dưới)",
            "Chỉ sang TRÁI (tab trái)",
            "Chỉ sang PHẢI (tab phải)",
            "5 ngón (Dừng / Tiếp tục)",
            "Ngón giữa (Đèn Vàng / Xanh)"
    };

    public volatile long cooldownMs = 850;
    public volatile long holdMs = 280;
    public volatile boolean mirror = true;

    private static final long LOST_CENTER_MS = 400; // chong chap chon khi tay o giua khung
    private static final long LOST_EDGE_MS = 100;   // tay ra sat vien -> reset nhanh
    private static final float EDGE_MARGIN = 0.09f;

    public volatile int curKind = K_NONE;
    public volatile long curStart = 0;
    public volatile boolean curFired = false;

    private long cooldownUntil = 0;
    private long lastSeen = -1;
    private float lastCenterX = 0.5f;
    private float lastCenterY = 0.5f;

    public void reset() {
        curKind = K_NONE;
        curStart = 0;
        curFired = false;
        lastSeen = -1;
    }

    public void onNoHand(long t) {
        if (curKind == K_NONE || lastSeen < 0) return;
        boolean nearEdge = lastCenterX < EDGE_MARGIN || lastCenterX > (1f - EDGE_MARGIN)
                || lastCenterY < EDGE_MARGIN || lastCenterY > (1f - EDGE_MARGIN);
        long limit = nearEdge ? LOST_EDGE_MS : LOST_CENTER_MS;
        if (t - lastSeen > limit) {
            curKind = K_NONE;
            curFired = false;
        }
    }

    /** Tra ve {1-cai, 2-tro, 3-giua, 4-ap ut, 5-ut}: true = ngon dang mo. */
    public static boolean[] fingers(float[] x, float[] y, int w, int h) {
        float[] px = new float[21];
        float[] py = new float[21];
        for (int i = 0; i < 21; i++) {
            px[i] = x[i] * w;
            py[i] = y[i] * h;
        }
        float palm = dist(px, py, 0, 9);
        if (palm < 2f) return null;

        // Ngon cai: do khoang cach tu dau ngon cai (4) den goc ngon ut (17) & goc ngon tro (5)
        float dThumbPinky = dist(px, py, 4, 17);
        float dIpPinky = dist(px, py, 3, 17);
        float dThumbIndex = dist(px, py, 4, 5);
        boolean thumbOpen = (dThumbPinky > dIpPinky * 1.08f) && (dThumbIndex > 0.52f * palm);

        return new boolean[]{
                thumbOpen,
                fingerOpen(px, py, 8, 6),
                fingerOpen(px, py, 12, 10),
                fingerOpen(px, py, 16, 14),
                fingerOpen(px, py, 20, 18)
        };
    }

    /**
     * @param yellowMode neu true: chi nhan cu chi ngon giua (YELLOW_TOGGLE) de bat lai Den Xanh.
     */
    public Event onHand(float[] x, float[] y, int w, int h, long t, boolean yellowMode) {
        boolean[] f = fingers(x, y, w, h);
        if (f == null) return Event.NONE;

        float[] px = new float[21];
        float[] py = new float[21];
        for (int i = 0; i < 21; i++) {
            px[i] = x[i] * w;
            py[i] = y[i] * h;
        }
        float palm = dist(px, py, 0, 9);
        lastCenterX = (x[0] + x[5] + x[9] + x[13] + x[17]) / 5f;
        lastCenterY = (y[0] + y[5] + y[9] + y[13] + y[17]) / 5f;

        boolean th = f[0], idx = f[1], mid = f[2], rng = f[3], pnk = f[4];

        int kind = K_NONE;

        // 1. Den vang: chi gio ngon giua (ngon 3), cup cac ngon con lai
        if (mid && !idx && !rng && !pnk) {
            kind = K_YELLOW;
        } else if (!yellowMode) {
            // 2. Xoe ca 5 ngon -> Dung / Tiep tuc video
            if (th && idx && mid && rng && pnk) {
                kind = K_PAUSE;
            }
            // 3. Ban to nhen: ngon 2 (tro) & ngon 5 (ut) mo, ngon 3 & 4 cup
            else if (idx && pnk && !mid && !rng) {
                float tipMidY = (py[8] + py[20]) / 2f;
                float dy = tipMidY - py[0]; // am = chong len, duong = chong xuong
                float tipMidX = (px[8] + px[20]) / 2f;
                float dx = tipMidX - px[0];
                if (Math.abs(dy) > 0.35f * palm && Math.abs(dx) <= 1.35f * Math.abs(dy)) {
                    kind = (dy < 0) ? K_SPIDER_UP : K_SPIDER_DOWN;
                }
            }
            // 4. Chi ngon cai (1) HOAC chi ngon ut (5) -> Trai / Phai (tu thich ung tay trai/phai)
            else if (th && !idx && !mid && !rng && !pnk) {
                float dx = px[4] - px[2];
                if (mirror) dx = -dx;
                if (Math.abs(dx) > 0.32f * palm) {
                    kind = (dx < 0) ? K_POINT_LEFT : K_POINT_RIGHT;
                }
            } else if (pnk && !th && !idx && !mid && !rng) {
                float dx = px[20] - px[17];
                if (mirror) dx = -dx;
                if (Math.abs(dx) > 0.25f * palm) {
                    kind = (dx < 0) ? K_POINT_LEFT : K_POINT_RIGHT;
                }
            }
        }

        if (kind == K_NONE) {
            onNoHand(t);
            return Event.NONE;
        }

        lastSeen = t;
        if (kind != curKind) {
            curKind = kind;
            curStart = t;
            curFired = false;
        }

        if (curFired || t < cooldownUntil) return Event.NONE;

        long need = (kind == K_YELLOW || kind == K_PAUSE) ? Math.max(holdMs, 380L) : holdMs;
        if (t - curStart < need) return Event.NONE;

        Event ev;
        switch (kind) {
            case K_SPIDER_UP: ev = Event.SPIDER_UP; break;
            case K_SPIDER_DOWN: ev = Event.SPIDER_DOWN; break;
            case K_POINT_LEFT: ev = Event.POINT_LEFT; break;
            case K_POINT_RIGHT: ev = Event.POINT_RIGHT; break;
            case K_PAUSE: ev = Event.PAUSE_TOGGLE; break;
            case K_YELLOW: ev = Event.YELLOW_TOGGLE; break;
            default: return Event.NONE;
        }

        curFired = true;
        cooldownUntil = t + cooldownMs;
        return ev;
    }

    public int holdPercent(long t) {
        int k = curKind;
        if (k == K_NONE) return 0;
        if (curFired) return 100;
        long need = (k == K_YELLOW || k == K_PAUSE) ? Math.max(holdMs, 380L) : holdMs;
        return (int) Math.max(0, Math.min(100, (t - curStart) * 100 / Math.max(1, need)));
    }

    private static boolean fingerOpen(float[] px, float[] py, int tip, int pip) {
        return dist(px, py, 0, tip) > 1.15f * dist(px, py, 0, pip);
    }

    private static float dist(float[] px, float[] py, int a, int b) {
        return (float) Math.hypot(px[a] - px[b], py[a] - py[b]);
    }
}
