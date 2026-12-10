package com.dobyhand.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * Vien sang nhe bao quanh man hinh.
 * - Den xanh / Den vang: hien lien tuc o muc nhe (steady).
 * - Khi nhan lenh: nhay sang len nhe roi ve lai trang thai lien tuc.
 * - Den do: nhay do 3 nhip roi tat han.
 */
public class GlowView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float edge;
    private int color = 0xFF10B981;
    private int alphaPct = 22;
    private boolean steadyActive = false;
    private int steadyColor = 0xFF10B981;
    private int steadyAlphaPct = 22;
    private Shader top, bottom, left, right;

    public GlowView(Context c) {
        super(c);
        edge = 22f * c.getResources().getDisplayMetrics().density;
        setAlpha(0f);
        setVisibility(View.GONE);
    }

    private void applyStyle(int c, int alphaPercent) {
        color = c;
        alphaPct = Math.max(5, Math.min(85, alphaPercent));
        buildShaders(getWidth(), getHeight());
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        buildShaders(w, h);
    }

    private void buildShaders(int w, int h) {
        if (w <= 0 || h <= 0) return;
        int a = (int) (255f * alphaPct / 100f);
        int solid = (color & 0x00FFFFFF) | (a << 24);
        int clear = color & 0x00FFFFFF;
        top = new LinearGradient(0, 0, 0, edge, solid, clear, Shader.TileMode.CLAMP);
        bottom = new LinearGradient(0, h, 0, h - edge, solid, clear, Shader.TileMode.CLAMP);
        left = new LinearGradient(0, 0, edge, 0, solid, clear, Shader.TileMode.CLAMP);
        right = new LinearGradient(w, 0, w - edge, 0, solid, clear, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (top == null) return;
        paint.setShader(top);
        canvas.drawRect(0, 0, w, edge, paint);
        paint.setShader(bottom);
        canvas.drawRect(0, h - edge, w, h, paint);
        paint.setShader(left);
        canvas.drawRect(0, 0, edge, h, paint);
        paint.setShader(right);
        canvas.drawRect(w - edge, 0, w, h, paint);
    }

    /** Hien vien sang nhe lien tuc (Den Xanh / Den Vang). */
    public void showSteady(int c, int alphaPercent) {
        animate().cancel();
        steadyActive = true;
        steadyColor = c;
        steadyAlphaPct = Math.max(8, Math.min(60, alphaPercent));
        applyStyle(steadyColor, steadyAlphaPct);
        setVisibility(View.VISIBLE);
        animate().alpha(1f).setDuration(220).start();
    }

    /** Nhip sang nhe khi thuc hien lenh, sau do quay ve vien lien tuc. */
    public void pulseAction(int pulseColor) {
        animate().cancel();
        applyStyle(pulseColor, Math.min(75, steadyAlphaPct + 28));
        setVisibility(View.VISIBLE);
        setAlpha(1f);
        animate().alpha(0.55f).setDuration(260).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (steadyActive) {
                    applyStyle(steadyColor, steadyAlphaPct);
                    setAlpha(1f);
                } else {
                    setVisibility(View.GONE);
                }
            }
        }).start();
    }

    /** Nhay do 3 nhip roi tat han va goi callback. */
    public void flashRedAndHide(final Runnable onDone) {
        animate().cancel();
        steadyActive = false;
        applyStyle(0xFFEF4444, 58);
        setVisibility(View.VISIBLE);
        setAlpha(0f);
        pulseRed(3, onDone);
    }

    private void pulseRed(final int remaining, final Runnable onDone) {
        animate().alpha(1f).setDuration(140).withEndAction(new Runnable() {
            @Override
            public void run() {
                animate().alpha(0f).setDuration(180).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (remaining > 1) {
                            pulseRed(remaining - 1, onDone);
                        } else {
                            setVisibility(View.GONE);
                            if (onDone != null) onDone.run();
                        }
                    }
                }).start();
            }
        }).start();
    }

    public void hideGlow() {
        animate().cancel();
        steadyActive = false;
        setAlpha(0f);
        setVisibility(View.GONE);
    }
}
