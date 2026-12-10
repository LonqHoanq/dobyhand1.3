package com.dobyhand.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Trang Test Mic (dobyhand):
 *  - Hien thanh am luong micro truc tiep
 *  - Hien trang thai dong co nhan dien (Vosk Offline / Android Speech)
 *  - Hien chuoi dang nghe duoc & lam sang chip khau lenh
 *  - Mo phong TikTok truc tiep (len/xuong/trai/phai/dung/den xanh/vang/do)
 */
public class VoiceTestActivity extends ComponentActivity {

    private static final int REQ_MIC = 301;
    private static final String[] TABS = {"Khám phá", "Đang theo dõi", "Dành cho bạn"};
    private static final String[] VIDEOS = {
            "Video #1 · Mèo nhảy điệu Salsa 🐱",
            "Video #2 · Công thức mì cay 5 phút 🍜",
            "Video #3 · Review Đà Lạt mùa sương 🌲",
            "Video #4 · Mẹo điều khiển bằng giọng nói 🎤",
            "Video #5 · Nhạc chill cuối tuần 🎧"
    };

    private GlowView glowView;
    private TextView tvStatus, tvLightBadge, tvHeard, tvEvent, tvLog;
    private TextView tvSimTabs, tvSimVideo, tvSimPlay;
    private ProgressBar pbVolume;
    private Button btnToggleMic;
    private Switch swReal;

    private final Map<VoiceEngine.Cmd, TextView> chipMap = new HashMap<>();
    private final ArrayDeque<String> logLines = new ArrayDeque<>();

    private boolean listening = false;
    private int lightState = CameraService.STATE_GREEN;
    private int curTab = 2;
    private int curVideo = 0;
    private boolean simPaused = false;

    private final VoiceEngine.Listener voiceListener = new VoiceEngine.Listener() {
        @Override
        public void onCommand(VoiceEngine.Cmd cmd, String heard) {
            if (isFinishing() || isDestroyed()) return;
            highlightChip(cmd);
            handleCommand(cmd, heard);
        }

        @Override
        public void onHeard(String text) {
            if (isFinishing() || isDestroyed()) return;
            tvHeard.setText("Nghe được: \"" + text + "\"");
        }

        @Override
        public void onStatus(String status) {
            if (isFinishing() || isDestroyed()) return;
            tvStatus.setText("Trạng thái Mic: " + status);
        }

        @Override
        public void onVolume(float level01) {
            if (isFinishing() || isDestroyed()) return;
            pbVolume.setProgress((int) (Math.max(0f, Math.min(1f, level01)) * 100));
        }

        @Override
        public void onFailed(String msg) {
            if (isFinishing() || isDestroyed()) return;
            tvStatus.setText("Lỗi Mic: " + msg);
            addLog("LỖI: " + msg);
            stopMic();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(buildUi());
        applyLight(CameraService.STATE_GREEN);
        refreshSim();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!CameraService.hasMicPermission(this)) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        } else {
            startMic();
        }
    }

    @Override
    protected void onStop() {
        stopMic();
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startMic();
            } else {
                tvStatus.setText("Chưa có quyền Micro");
                Toast.makeText(this, "Cần quyền Micro để test giọng nói", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void startMic() {
        if (listening) return;
        listening = true;
        CameraService.setHold(true);
        VoiceEngine.get().acquire(this, voiceListener);
        btnToggleMic.setText("⏹  Tạm tắt Micro");
        btnToggleMic.setBackground(rounded(0xFF1E293B, 14));
    }

    private void stopMic() {
        if (!listening) return;
        listening = false;
        VoiceEngine.get().release(voiceListener);
        CameraService.setHold(false);
        pbVolume.setProgress(0);
        btnToggleMic.setText("🎤  Bật Micro Test");
        btnToggleMic.setBackground(rounded(0xFF0284C7, 14));
    }

    private void applyLight(int st) {
        lightState = st;
        if (st == CameraService.STATE_GREEN) {
            tvLightBadge.setText("🟢 ĐÈN XANH · Đang nhận mọi khẩu lệnh");
            tvLightBadge.setTextColor(0xFF10B981);
            glowView.showSteady(0xFF10B981, Prefs.glowAlpha(this));
        } else if (st == CameraService.STATE_YELLOW) {
            tvLightBadge.setText("🟡 ĐÈN VÀNG · Tạm nghỉ (nói \"Đèn xanh\" để tiếp tục)");
            tvLightBadge.setTextColor(0xFFF59E0B);
            glowView.showSteady(0xFFF59E0B, Prefs.glowAlpha(this));
        }
    }

    private void handleCommand(VoiceEngine.Cmd cmd, String heard) {
        if (cmd == VoiceEngine.Cmd.GREEN) {
            applyLight(CameraService.STATE_GREEN);
            tvEvent.setText("🎤 \"Đèn xanh\" → Hoạt động");
            addLog("Đèn xanh (hoạt động)");
            return;
        }
        if (cmd == VoiceEngine.Cmd.YELLOW) {
            applyLight(CameraService.STATE_YELLOW);
            tvEvent.setText("🎤 \"Đèn vàng\" → Tạm nghỉ");
            addLog("Đèn vàng (tạm nghỉ)");
            return;
        }
        if (cmd == VoiceEngine.Cmd.RED) {
            tvLightBadge.setText("🔴 ĐÈN ĐỎ · Đang tắt…");
            tvLightBadge.setTextColor(0xFFEF4444);
            addLog("Đèn đỏ (tắt)");
            stopMic();
            glowView.flashRedAndHide(new Runnable() {
                @Override public void run() { if (!isFinishing()) finish(); }
            });
            return;
        }

        if (lightState != CameraService.STATE_GREEN) {
            addLog("Bỏ qua \"" + cmd.name() + "\" vì đang Đèn Vàng");
            return;
        }

        glowView.pulseAction(0xFF38BDF8);
        String msg;
        ControlService.Act realAct = null;
        switch (cmd) {
            case DOWN:
                curVideo = (curVideo + 1) % VIDEOS.length;
                simPaused = false;
                msg = "🎤 \"Xuống\" → Video dưới (#" + (curVideo + 1) + ")";
                realAct = ControlService.Act.SWIPE_UP;
                break;
            case UP:
                curVideo = (curVideo - 1 + VIDEOS.length) % VIDEOS.length;
                simPaused = false;
                msg = "🎤 \"Lên\" → Video trên (#" + (curVideo + 1) + ")";
                realAct = ControlService.Act.SWIPE_DOWN;
                break;
            case LEFT:
                if (curTab > 0) curTab--;
                msg = "🎤 \"Trái\" → Tab \"" + TABS[curTab] + "\"";
                realAct = ControlService.Act.SWIPE_RIGHT;
                break;
            case RIGHT:
                if (curTab < TABS.length - 1) curTab++;
                msg = "🎤 \"Phải\" → Tab \"" + TABS[curTab] + "\"";
                realAct = ControlService.Act.SWIPE_LEFT;
                break;
            case STOP:
                simPaused = !simPaused;
                msg = simPaused ? "🎤 \"Dừng\" → TẠM DỪNG video" : "🎤 \"Dừng\" → TIẾP TỤC phát";
                realAct = ControlService.Act.TAP;
                break;
            default:
                return;
        }
        tvEvent.setText(msg);
        addLog(msg);
        refreshSim();

        if (swReal.isChecked() && realAct != null) {
            if (ControlService.isReady()) ControlService.perform(realAct);
            else Toast.makeText(this, "Cần bật Trợ năng dobyhand để vuốt thật", Toast.LENGTH_SHORT).show();
        }
    }

    private void highlightChip(VoiceEngine.Cmd active) {
        for (Map.Entry<VoiceEngine.Cmd, TextView> e : chipMap.entrySet()) {
            boolean hit = (e.getKey() == active);
            TextView tv = e.getValue();
            GradientDrawable g = new GradientDrawable();
            g.setColor(hit ? 0xFF0284C7 : 0xFF1A2433);
            g.setStroke(dp(1), hit ? 0xFF38BDF8 : 0xFF2B394D);
            g.setCornerRadius(dp(99));
            tv.setBackground(g);
            tv.setTextColor(hit ? Color.WHITE : 0xFFCBD5E1);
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
        root.setPadding(dp(16), dp(24), dp(16), dp(30));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        outer.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("🎤 Test Mic · dobyhand", 19, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeBtn = new Button(this);
        closeBtn.setText("Đóng");
        closeBtn.setAllCaps(false);
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setBackground(rounded(0xFF1E293B, 12));
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(closeBtn);
        root.addView(top);

        tvLightBadge = text("", 13.5f, 0xFF10B981);
        tvLightBadge.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(tvLightBadge, lpTop(6));

        // Mic Monitor Card
        LinearLayout micCard = card();
        tvStatus = text("Trạng thái Mic: Đang khởi động…", 14f, 0xFF38BDF8);
        tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
        micCard.addView(tvStatus);

        pbVolume = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pbVolume.setMax(100);
        pbVolume.setProgress(0);
        LinearLayout.LayoutParams pblp = lpTop(10);
        pblp.height = dp(10);
        micCard.addView(pbVolume, pblp);

        tvHeard = text("Nghe được: (hãy thử nói \"xuống\", \"lên\", \"dừng\"…)", 14.5f, Color.WHITE);
        micCard.addView(tvHeard, lpTop(10));

        tvEvent = text("Chưa có lệnh nào được kích hoạt", 14.5f, 0xFFF59E0B);
        tvEvent.setTypeface(Typeface.DEFAULT_BOLD);
        micCard.addView(tvEvent, lpTop(6));

        btnToggleMic = new Button(this);
        btnToggleMic.setText("⏹  Tạm tắt Micro");
        btnToggleMic.setAllCaps(false);
        btnToggleMic.setTextColor(Color.WHITE);
        btnToggleMic.setBackground(rounded(0xFF1E293B, 14));
        btnToggleMic.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listening) stopMic();
                else startMic();
            }
        });
        LinearLayout.LayoutParams tlp = lpTop(12);
        tlp.height = dp(44);
        micCard.addView(btnToggleMic, tlp);
        root.addView(micCard, lpTop(12));

        // Command Chips
        LinearLayout chipCard = card();
        TextView ct = text("Các khẩu lệnh hỗ trợ (tự sáng khi nhận diện)", 13f, 0xFF94A3B8);
        chipCard.addView(ct);

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.addView(makeChip("Lên", VoiceEngine.Cmd.UP), weight(6));
        r1.addView(makeChip("Xuống", VoiceEngine.Cmd.DOWN), weight(6));
        r1.addView(makeChip("Trái", VoiceEngine.Cmd.LEFT), weight(6));
        r1.addView(makeChip("Phải", VoiceEngine.Cmd.RIGHT), weight(0));
        chipCard.addView(r1, lpTop(8));

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(makeChip("Dừng", VoiceEngine.Cmd.STOP), weight(6));
        r2.addView(makeChip("Đèn xanh", VoiceEngine.Cmd.GREEN), weight(6));
        r2.addView(makeChip("Đèn vàng", VoiceEngine.Cmd.YELLOW), weight(6));
        r2.addView(makeChip("Đèn đỏ", VoiceEngine.Cmd.RED), weight(0));
        chipCard.addView(r2, lpTop(6));
        root.addView(chipCard, lpTop(10));

        // Mini TikTok Simulator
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

        swReal = new Switch(this);
        swReal.setText("Thực thi vuốt thật bằng Trợ năng (nếu đã bật)");
        swReal.setTextColor(0xFFE2E8F0);
        swReal.setTextSize(13.5f);
        root.addView(swReal, lpTop(10));

        TextView lt = text("Nhật ký giọng nói", 13.5f, 0xFF94A3B8);
        lt.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(lt, lpTop(12));
        tvLog = text("", 12f, 0xFFCBD5E1);
        tvLog.setTypeface(Typeface.MONOSPACE);
        root.addView(tvLog, lpTop(4));

        glowView = new GlowView(this);
        outer.addView(glowView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return outer;
    }

    private TextView makeChip(String label, VoiceEngine.Cmd cmd) {
        TextView tv = text(label, 12f, 0xFFCBD5E1);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(6), dp(8), dp(6), dp(8));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF1A2433);
        g.setStroke(dp(1), 0xFF2B394D);
        g.setCornerRadius(dp(99));
        tv.setBackground(g);
        chipMap.put(cmd, tv);
        return tv;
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

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int c) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(c);
        return t;
    }

    private LinearLayout.LayoutParams weight(int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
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
