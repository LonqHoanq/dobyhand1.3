package com.dobyhand.app;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {
    public static final String NAME = "dobyhand_prefs";

    public static final int MODE_HAND = 0;
    public static final int MODE_VOICE = 1;

    public static final String K_MODE = "active_mode";
    public static final String K_GLOW_ON = "glow_on";
    public static final String K_GLOW_ALPHA = "glow_alpha"; // % do dam vien sang nhe
    public static final String K_COOLDOWN = "cooldown_ms";
    public static final String K_HOLD = "hold_ms";          // giu tu the de kich hoat
    public static final String K_FPS = "fps_active";
    public static final String K_INV_V = "inv_v";
    public static final String K_INV_H = "inv_h";
    public static final String K_SWIPE_LEN = "swipe_len";   // % man hinh
    public static final String K_GPU = "use_gpu";

    public static final int DEF_GLOW_ALPHA = 22;            // vien sang nhe, vua du nhin thay
    public static final int DEF_COOLDOWN = 850;
    public static final int DEF_HOLD = 280;
    public static final int DEF_FPS = 15;
    public static final int DEF_SWIPE_LEN = 42;

    private Prefs() {}

    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static int mode(Context c) { return get(c).getInt(K_MODE, MODE_HAND); }
    public static void setMode(Context c, int m) { get(c).edit().putInt(K_MODE, m).apply(); }

    public static boolean glowOn(Context c) { return get(c).getBoolean(K_GLOW_ON, true); }
    public static int glowAlpha(Context c) { return get(c).getInt(K_GLOW_ALPHA, DEF_GLOW_ALPHA); }
    public static int cooldown(Context c) { return get(c).getInt(K_COOLDOWN, DEF_COOLDOWN); }
    public static int hold(Context c) { return get(c).getInt(K_HOLD, DEF_HOLD); }
    public static int fps(Context c) { return get(c).getInt(K_FPS, DEF_FPS); }
    public static boolean invV(Context c) { return get(c).getBoolean(K_INV_V, false); }
    public static boolean invH(Context c) { return get(c).getBoolean(K_INV_H, false); }
    public static int swipeLen(Context c) { return get(c).getInt(K_SWIPE_LEN, DEF_SWIPE_LEN); }
    public static boolean useGpu(Context c) { return get(c).getBoolean(K_GPU, false); }
}
