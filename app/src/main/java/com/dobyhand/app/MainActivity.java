package com.dobyhand.app;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Giao dien chinh dobyhand:
 *  - Phan loai ro rang o dau trang: Che do Vay tay (Camera) va Che do Giong noi (Mic)
 *  - Moi che do co nut Bat dau/Tat rieng, trang Test rieng, kiem tra quyen rieng va huong dan rieng
 */
public class MainActivity extends ComponentActivity {

    private static final int REQ_PERMS = 101;

    private static final int BG_DARK = 0xFF0A0E14;
    private static final int CARD_BG = 0xFF131A24;
    private static final int CARD_BORDER = 0xFF222E3D;
    private static final int TEXT_MAIN = 0xFFF1F5F9;
    private static final int TEXT_SUB = 0xFF94A3B8;
    private static final int ACCENT_HAND = 0xFF10B981;
    private static final int ACCENT_VOICE = 0xFF38BDF8;
    private static final int ACCENT_YELLOW = 0xFFF59E0B;
    private static final int ACCENT_RED = 0xFFEF4444;

    private SharedPreferences sp;
    private Handler handler;
    private int selectedMode = Prefs.MODE_HAND;

    private TextView tabHand, tabVoice;
    private TextView tvStatusBadge, tvModeTitle, tvModeDesc;
    private Button btnStart, btnTest;
    private TextView tvPermPrimary, tvPermAccess, tvPermNotif;
    private TextView tvGuideTitle, tvGuideBody;
    private LinearLayout handOnlySettings;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, 900);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = Prefs.get(this);
        selectedMode = Prefs.mode(this);
        handler = new Handler(Looper.getMainLooper());
        setContentView(buildUi());
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 900);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(ticker);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshUi();
    }

    private boolean hasCamera() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasMic() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotif() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean accessibilityOn() {
        if (ControlService.instance != null) return true;
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        ComponentName me = new ComponentName(this, ControlService.class);
        TextUtils.SimpleStringSplitter split = new TextUtils.SimpleStringSplitter(':');
        split.setString(enabled);
        while (split.hasNext()) {
            ComponentName c = ComponentName.unflattenFromString(split.next());
            if (me.equals(c)) return true;
        }
        return false;
    }

    private void requestNeededPerms() {
        List<String> need = new ArrayList<>();
        if (selectedMode == Prefs.MODE_HAND && !hasCamera()) need.add(Manifest.permission.CAMERA);
        if (selectedMode == Prefs.MODE_VOICE && !hasMic()) need.add(Manifest.permission.RECORD_AUDIO);
        if (!hasNotif()) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        } else {
            Toast.makeText(this, "Đã cấp đủ quyền cho chế độ này", Toast.LENGTH_SHORT).show();
        }
    }

    private void openAccessibilitySettings() {
        Toast.makeText(this, "Tìm \"dobyhand\" trong Trợ năng và bật lên.", Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable e) {
            Toast.makeText(this, "Không mở được cài đặt Trợ năng", Toast.LENGTH_SHORT).show();
        }
    }

    private void openAppInfo() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable ignored) {}
    }

    private void openBatterySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Throwable e) {
            openAppInfo();
        }
    }

    private void selectMode(int mode) {
        selectedMode = mode;
        Prefs.setMode(this, mode);
        refreshUi();
    }

    private void onStartStop() {
        boolean isRunningThisMode = (CameraService.state != CameraService.STATE_OFF)
                && (CameraService.runningMode == selectedMode);

        if (isRunningThisMode) {
            CameraService.requestRedStop();
            Toast.makeText(this, "Đèn Đỏ — đang tắt dobyhand…", Toast.LENGTH_SHORT).show();
            return;
        }

        if (selectedMode == Prefs.MODE_HAND && !hasCamera()) {
            requestNeededPerms();
            return;
        }
        if (selectedMode == Prefs.MODE_VOICE && !hasMic()) {
            requestNeededPerms();
            return;
        }
        if (!hasNotif()) {
            requestNeededPerms();
            return;
        }
        if (!accessibilityOn() || ControlService.instance == null) {
            if (!accessibilityOn()) openAccessibilitySettings();
            else Toast.makeText(this, "Dịch vụ Trợ năng đang khởi động, thử lại sau 2 giây.", Toast.LENGTH_SHORT).show();
            return;
        }

        String action = (selectedMode == Prefs.MODE_VOICE)
                ? CameraService.ACTION_START_VOICE
                : CameraService.ACTION_START_HAND;
        Intent i = new Intent(this, CameraService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);

Toast.makeText(this, selectedMode == Prefs.MODE_VOICE
                ? "🟢 Đèn Xanh (Mic) — hãy nói lệnh: lên, xuống, trái, phải, dừng…"
                : "🟢 Đèn Xanh (Vẫy tay) — đang mở camera, vui lòng chờ 1 giây…", Toast.LENGTH_SHORT).show();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && CameraService.state != CameraService.STATE_OFF) {
                    moveTaskToBack(true);
                }
            }
        }, 1200);
    }

    private void refreshUi() {
        if (tabHand == null) return;
        boolean hand = (selectedMode == Prefs.MODE_HAND);

        // Style tabs
        styleTab(tabHand, hand, ACCENT_HAND);
        styleTab(tabVoice, !hand, ACCENT_VOICE);

        // Status pill
        int st = CameraService.state;
        int rm = CameraService.runningMode;
        String runningTag = (rm == Prefs.MODE_VOICE) ? "Mic" : "Vẫy tay";
        if (st == CameraService.STATE_GREEN) {
            tvStatusBadge.setText("🟢 ĐÈN XANH · " + runningTag);
            tvStatusBadge.setTextColor(ACCENT_HAND);
            tvStatusBadge.setBackground(pill(0x2210B981, ACCENT_HAND));
        } else if (st == CameraService.STATE_YELLOW) {
            tvStatusBadge.setText("🟡 ĐÈN VÀNG · " + runningTag);
            tvStatusBadge.setTextColor(ACCENT_YELLOW);
            tvStatusBadge.setBackground(pill(0x22F59E0B, ACCENT_YELLOW));
        } else {
            tvStatusBadge.setText("⚪ ĐANG TẮT");
            tvStatusBadge.setTextColor(TEXT_SUB);
            tvStatusBadge.setBackground(pill(0xFF1A2230, CARD_BORDER));
        }

        // Hero card content
        if (hand) {
            tvModeTitle.setText("Chế độ Vẫy tay (Camera)");
            tvModeDesc.setText("Dùng camera trước nhận diện 21 khớp tay siêu mượt. Bắn tơ nhện lên/xuống, ngón 1/5 chuyển tab, 5 ngón dừng video, ngón giữa bật Đèn Vàng.");
            btnTest.setText("📷  Mở trang Test Camera & Mô phỏng TikTok");
        } else {
            tvModeTitle.setText("Chế độ Giọng nói (Mic)");
            tvModeDesc.setText("Điều khiển rảnh tay hoàn toàn bằng giọng nói tiếng Việt. Không mở camera, tiết kiệm pin, hỗ trợ offline và tự động dự phòng.");
            btnTest.setText("🎤  Mở trang Test Mic & Mô phỏng TikTok");
        }

        boolean runningThis = (st != CameraService.STATE_OFF) && (rm == selectedMode);
        if (runningThis) {
            btnStart.setText("🔴  ĐÈN ĐỎ — TẮT " + (hand ? "VẪY TAY" : "GIỌNG NÓI"));
            btnStart.setBackground(rounded(ACCENT_RED, 16));
            btnStart.setTextColor(Color.WHITE);
        } else {
            btnStart.setText("🟢  BẮT ĐẦU " + (hand ? "VẪY TAY (ĐÈN XANH)" : "GIỌNG NÓI (ĐÈN XANH)"));
            btnStart.setBackground(rounded(hand ? ACCENT_HAND : ACCENT_VOICE, 16));
            btnStart.setTextColor(0xFF04110B);
        }

        // Permissions
        if (hand) {
            tvPermPrimary.setText((hasCamera() ? "✅  " : "❌  ") + "Quyền Camera (nhận diện bàn tay)");
        } else {
            tvPermPrimary.setText((hasMic() ? "✅  " : "❌  ") + "Quyền Micro (nhận lệnh giọng nói)");
        }
        tvPermAccess.setText((accessibilityOn() ? "✅  " : "❌  ") + "Trợ năng dobyhand (vuốt & chạm thay bạn)");
        tvPermNotif.setText((hasNotif() ? "✅  " : "⚠️  ") + "Thông báo nền (giữ app không bị tắt)");

        // Settings visibility
        handOnlySettings.setVisibility(hand ? View.VISIBLE : View.GONE);

        // Guide
        if (hand) {
            tvGuideTitle.setText("Hướng dẫn cử chỉ tay");
            tvGuideBody.setText(
                    "• 🕷 Bắn tơ nhện (ngón 2 & 5 mở, 3 & 4 cụp):\n"
                            + "    – Chỏng XUỐNG (mu bàn tay) → Vuốt lên (video dưới)\n"
                            + "    – Chỏng LÊN (lòng bàn tay) → Vuốt xuống (video trên)\n"
                            + "• 👈👉 Chuyển tab (tự thích ứng tay trái & tay phải):\n"
                            + "    – Chỉ mở ngón cái (1) hoặc ngón út (5)\n"
                            + "    – Ngón chỉ bên nào → chuyển sang tab bên đó\n"
                            + "• 🖐 Xòe cả 5 ngón → Dừng / Tiếp tục video\n"
                            + "• 🖕 Chỉ giơ ngón giữa (3) → Bật/Tắt Đèn Vàng (tạm nghỉ)\n"
                            + "• 🔴 Đèn Đỏ → Bấm trên app hoặc bong bóng để nháy đỏ & tắt hẳn");
        } else {
            tvGuideTitle.setText("Hướng dẫn khẩu lệnh giọng nói");
            tvGuideBody.setText(
                    "• \"Xuống\" → Vuốt lên (xem video dưới)\n"
                            + "• \"Lên\" → Vuốt xuống (xem video trên)\n"
                            + "• \"Trái\" → Vuốt sang phải (qua tab trái)\n"
                            + "• \"Phải\" → Vuốt sang trái (qua tab phải)\n"
                            + "• \"Dừng\" → Chạm dừng / tiếp tục video\n"
                            + "• \"Đèn vàng\" → Tạm nghỉ (viền vàng, chỉ chờ lệnh đèn)\n"
                            + "• \"Đèn xanh\" → Hoạt động lại (viền xanh lá)\n"
                            + "• \"Đèn đỏ\" → Nháy viền đỏ 3 nhịp rồi tắt hẳn chương trình");
        }
    }

    private void styleTab(TextView tab, boolean active, int accent) {
        if (active) {
            tab.setTextColor(0xFF04110B);
            tab.setTypeface(Typeface.DEFAULT_BOLD);
            tab.setBackground(rounded(accent, 14));
        } else {
            tab.setTextColor(TEXT_SUB);
            tab.setTypeface(Typeface.DEFAULT);
            tab.setBackground(null);
        }
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG_DARK);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(28), dp(18), dp(36));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- Header ----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout brandBox = new LinearLayout(this);
        brandBox.setOrientation(LinearLayout.VERTICAL);
        TextView logo = text("dobyhand", 26, Color.WHITE);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        brandBox.addView(logo);
        brandBox.addView(text("Điều khiển rảnh tay thông minh", 12.5f, TEXT_SUB));
        header.addView(brandBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvStatusBadge = text("⚪ ĐANG TẮT", 11.5f, TEXT_SUB);
        tvStatusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvStatusBadge.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(tvStatusBadge);
        root.addView(header);

        // ---- Top Mode Switcher (Phan loai o dau trang) ----
        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(dp(4), dp(4), dp(4), dp(4));
        segWrap.setBackground(cardBg(0xFF111824, CARD_BORDER, 18));

        tabHand = makeTab("✋  Vẫy tay (Camera)", new View.OnClickListener() {
            @Override public void onClick(View v) { selectMode(Prefs.MODE_HAND); }
        });
        tabVoice = makeTab("🎤  Giọng nói (Mic)", new View.OnClickListener() {
            @Override public void onClick(View v) { selectMode(Prefs.MODE_VOICE); }
        });
        segWrap.addView(tabHand, new LinearLayout.LayoutParams(0, dp(46), 1f));
        segWrap.addView(tabVoice, new LinearLayout.LayoutParams(0, dp(46), 1f));
        root.addView(segWrap, lpTop(18));

        // ---- Hero Card ----
        LinearLayout hero = card();
        tvModeTitle = text("", 19, Color.WHITE);
        tvModeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hero.addView(tvModeTitle);

        tvModeDesc = text("", 13.5f, TEXT_SUB);
        tvModeDesc.setLineSpacing(dp(2), 1f);
        hero.addView(tvModeDesc, lpTop(6));

        btnStart = button("", new View.OnClickListener() {
            @Override public void onClick(View v) { onStartStop(); }
        });
        btnStart.setTextSize(15.5f);
        btnStart.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams startLp = lpTop(16);
        startLp.height = dp(52);
        hero.addView(btnStart, startLp);

        btnTest = button("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Class<?> cls = (selectedMode == Prefs.MODE_VOICE) ? VoiceTestActivity.class : TestActivity.class;
                startActivity(new Intent(MainActivity.this, cls));
            }
        });
        btnTest.setBackground(cardBg(0xFF1A2433, 0xFF334155, 14));
        btnTest.setTextColor(TEXT_MAIN);
        LinearLayout.LayoutParams testLp = lpTop(10);
        testLp.height = dp(48);
        hero.addView(btnTest, testLp);
        root.addView(hero, lpTop(14));

        // ---- Permissions Card ----
        LinearLayout permCard = card();
        TextView permTitle = text("Quyền cần thiết", 15.5f, Color.WHITE);
        permTitle.setTypeface(Typeface.DEFAULT_BOLD);
        permCard.addView(permTitle);

        tvPermPrimary = text("", 13.5f, TEXT_MAIN);
        tvPermAccess = text("", 13.5f, TEXT_MAIN);
        tvPermNotif = text("", 13.5f, TEXT_MAIN);
        permCard.addView(tvPermPrimary, lpTop(10));
        permCard.addView(tvPermAccess, lpTop(6));
        permCard.addView(tvPermNotif, lpTop(6));

        LinearLayout permBtns = new LinearLayout(this);
        permBtns.setOrientation(LinearLayout.HORIZONTAL);
        Button bPerm = smallBtn("Cấp quyền", new View.OnClickListener() {
            @Override public void onClick(View v) { requestNeededPerms(); }
        });
        Button bAcc = smallBtn("Bật Trợ năng", new View.OnClickListener() {
            @Override public void onClick(View v) { openAccessibilitySettings(); }
        });
        Button bBat = smallBtn("Pin / Nền", new View.OnClickListener() {
            @Override public void onClick(View v) { openBatterySettings(); }
        });
        permBtns.addView(bPerm, weight(6));
        permBtns.addView(bAcc, weight(6));
        permBtns.addView(bBat, weight(0));
        permCard.addView(permBtns, lpTop(12));
        root.addView(permCard, lpTop(14));

        // ---- Guide Card ----
        LinearLayout guideCard = card();
        tvGuideTitle = text("", 15.5f, Color.WHITE);
        tvGuideTitle.setTypeface(Typeface.DEFAULT_BOLD);
        guideCard.addView(tvGuideTitle);

        tvGuideBody = text("", 13.5f, 0xFFCBD5E1);
        tvGuideBody.setLineSpacing(dp(4), 1f);
        guideCard.addView(tvGuideBody, lpTop(8));
        root.addView(guideCard, lpTop(14));

        // ---- Settings Card ----
        LinearLayout setCard = card();
        TextView setTitle = text("Tùy chỉnh", 15.5f, Color.WHITE);
        setTitle.setTypeface(Typeface.DEFAULT_BOLD);
        setCard.addView(setTitle);

        setCard.addView(buildSwitch("Hiện viền sáng nhẹ quanh màn hình", Prefs.K_GLOW_ON, true), lpTop(10));
        setCard.addView(buildSeek("Độ sáng viền màn hình", Prefs.K_GLOW_ALPHA, 10, 50, Prefs.DEF_GLOW_ALPHA, "%"), lpTop(10));
        setCard.addView(buildSeek("Độ dài đường vuốt", Prefs.K_SWIPE_LEN, 22, 65, Prefs.DEF_SWIPE_LEN, "%"), lpTop(10));

        handOnlySettings = new LinearLayout(this);
        handOnlySettings.setOrientation(LinearLayout.VERTICAL);
        handOnlySettings.addView(buildSeek("Thời gian nghỉ giữa 2 cử chỉ", Prefs.K_COOLDOWN, 400, 1800, Prefs.DEF_COOLDOWN, " ms"), lpTop(10));
        handOnlySettings.addView(buildSeek("Độ trễ giữ tư thế", Prefs.K_HOLD, 150, 800, Prefs.DEF_HOLD, " ms"), lpTop(10));
        handOnlySettings.addView(buildSeek("Tốc độ quét camera", Prefs.K_FPS, 8, 24, Prefs.DEF_FPS, " fps"), lpTop(10));
        handOnlySettings.addView(buildSwitch("Đảo hướng vuốt dọc", Prefs.K_INV_V, false), lpTop(10));
        handOnlySettings.addView(buildSwitch("Đảo hướng vuốt ngang", Prefs.K_INV_H, false), lpTop(4));
        handOnlySettings.addView(buildSwitch("Dùng GPU tăng tốc (nếu máy hỗ trợ)", Prefs.K_GPU, false), lpTop(4));
        setCard.addView(handOnlySettings);
        root.addView(setCard, lpTop(14));

        TextView foot = text("Mẹo HyperOS / MIUI: vào Thông tin ứng dụng → Tự khởi động: Bật, Tiết kiệm pin: Không hạn chế để dịch vụ chạy ổn định.", 11.5f, 0xFF64748B);
        foot.setLineSpacing(dp(2), 1f);
        foot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openAppInfo(); }
        });
        root.addView(foot, lpTop(14));

        return scroll;
    }

    private TextView makeTab(String label, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(14f);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(l);
        return t;
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        box.setBackground(cardBg(CARD_BG, CARD_BORDER, 18));
        return box;
    }

    private View buildSwitch(String label, final String key, boolean def) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(TEXT_MAIN);
        sw.setTextSize(14f);
        sw.setChecked(sp.getBoolean(key, def));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                sp.edit().putBoolean(key, checked).apply();
            }
        });
        return sw;
    }

    private View buildSeek(final String label, final String key, final int min, final int max, int def, final String unit) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final TextView tv = text("", 13.5f, TEXT_MAIN);
        box.addView(tv);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        int cur = Math.max(min, Math.min(max, sp.getInt(key, def)));
        sb.setProgress(cur - min);
        tv.setText(label + ": " + cur + unit);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                int v = progress + min;
                tv.setText(label + ": " + v + unit);
                if (fromUser) sp.edit().putInt(key, v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sb);
        return box;
    }

    private Button smallBtn(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextSize(12.5f);
        b.setBackground(cardBg(0xFF1C2636, CARD_BORDER, 12));
        return b;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14f);
        b.setOnClickListener(l);
        return b;
    }

    private TextView text(String s, float spSize, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(spSize);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable cardBg(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(1), stroke);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable pill(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(1), stroke);
        g.setCornerRadius(dp(99));
        return g;
    }

    private LinearLayout.LayoutParams weight(int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp.rightMargin = dp(rightMarginDp);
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
