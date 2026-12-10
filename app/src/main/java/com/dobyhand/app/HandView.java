package com.dobyhand.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * Hien thi khung hinh camera (soi guong) + khung xuong ban tay:
 * duong noi cac ngon va long ban tay, dau ngon danh so 1..5 tu ngon cai den ngon ut.
 */
public class HandView extends View {

    private static final int[][] PALM = {{0, 1}, {0, 5}, {5, 9}, {9, 13}, {13, 17}, {0, 17}};
    private static final int[][] FINGER_CHAINS = {
            {1, 2, 3, 4},        // 1: cai
            {5, 6, 7, 8},        // 2: tro
            {9, 10, 11, 12},     // 3: giua
            {13, 14, 15, 16},    // 4: ap ut
            {17, 18, 19, 20}     // 5: ut
    };
    private static final int[] TIPS = {4, 8, 12, 16, 20};
    private static final int[] FINGER_COLORS = {
            0xFFF59E0B, 0xFF38BDF8, 0xFF10B981, 0xFFA855F7, 0xFFF43F5E
    };

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();
    private final RectF badgeRect = new RectF();
    private final float dp;

    private Bitmap frame;
    private float[] lx, ly;
    private boolean[] fingers;
    private String overlayHint = "Đang khởi động camera…";

    public HandView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(3.5f * dp);
        line.setStrokeCap(Paint.Cap.ROUND);

        dot.setColor(0xEEFFFFFF);

        tipRing.setStyle(Paint.Style.STROKE);
        tipRing.setStrokeWidth(2f * dp);
        tipRing.setColor(Color.WHITE);

        tipText.setColor(Color.WHITE);
        tipText.setTextAlign(Paint.Align.CENTER);
        tipText.setTypeface(Typeface.DEFAULT_BOLD);
        tipText.setTextSize(13f * dp);

        hint.setColor(0xFFCBD5E1);
        hint.setTextAlign(Paint.Align.CENTER);
        hint.setTextSize(14f * dp);

        badgeBg.setColor(0xAA0F172A);
        setBackgroundColor(0xFF0B111A);
    }

    public void setOverlayHint(String msg) {
        overlayHint = msg;
        invalidate();
    }

    public void update(Bitmap f, float[] x, float[] y, boolean[] fing) {
        frame = f;
        lx = x;
        ly = y;
        fingers = fing;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float vw = getWidth();
        float vh = getHeight();
        Bitmap f = frame;
        if (f == null || f.isRecycled()) {
            canvas.drawText(overlayHint, vw / 2f, vh / 2f, hint);
            return;
        }
        float fw = f.getWidth();
        float fh = f.getHeight();
        float s = Math.max(vw / fw, vh / fh); // center-crop full bleed
        float dw = fw * s;
        float dh = fh * s;
        float left = (vw - dw) / 2f;
        float top = (vh - dh) / 2f;
        dst.set(left, top, left + dw, top + dh);

        // Anh soi guong
        canvas.save();
        canvas.scale(-1f, 1f, vw / 2f, vh / 2f);
        canvas.drawBitmap(f, null, dst, null);
        canvas.restore();

        float[] x = lx, y = ly;
        if (x == null || y == null) {
            badgeRect.set(vw / 2f - 86f * dp, 14f * dp, vw / 2f + 86f * dp, 42f * dp);
            canvas.drawRoundRect(badgeRect, 14f * dp, 14f * dp, badgeBg);
            canvas.drawText("Chưa thấy bàn tay", vw / 2f, 33f * dp, hint);
            return;
        }

        // Long ban tay
        line.setColor(0xCCFFFFFF);
        for (int[] seg : PALM) drawSeg(canvas, x, y, seg[0], seg[1], left, top, dw, dh);

        // Cac ngon
        for (int i = 0; i < 5; i++) {
            line.setColor(FINGER_COLORS[i]);
            int[] ch = FINGER_CHAINS[i];
            for (int k = 0; k + 1 < ch.length; k++) {
                drawSeg(canvas, x, y, ch[k], ch[k + 1], left, top, dw, dh);
            }
        }

        // 21 diem khop
        for (int i = 0; i < 21; i++) {
            canvas.drawCircle(px(x[i], left, dw), top + y[i] * dh, 3f * dp, dot);
        }

        // Dau ngon 1..5 (xanh = mo, do = cup)
        for (int i = 0; i < 5; i++) {
            int tip = TIPS[i];
            boolean open = fingers != null && fingers[i];
            tipFill.setColor(open ? 0xFF10B981 : 0xFFEF4444);
            float cx = px(x[tip], left, dw);
            float cy = top + y[tip] * dh;
            canvas.drawCircle(cx, cy, 13f * dp, tipFill);
            canvas.drawCircle(cx, cy, 13f * dp, tipRing);
            canvas.drawText(String.valueOf(i + 1), cx, cy + 4.8f * dp, tipText);
        }
    }

    private float px(float nx, float left, float dw) {
        return left + (1f - nx) * dw;
    }

    private void drawSeg(Canvas c, float[] x, float[] y, int a, int b, float left, float top, float dw, float dh) {
        c.drawLine(px(x[a], left, dw), top + y[a] * dh, px(x[b], left, dw), top + y[b] * dh, line);
    }
}
