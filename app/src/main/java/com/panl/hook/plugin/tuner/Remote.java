package com.panl.hook.plugin.tuner;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

import de.robv.android.xposed.XposedBridge;

/**
 * SystemUI 进程内的设置缓存。600ms 内的多次调用只读一次 Settings.Global。
 */
public final class Remote {

    /** 没有保存过 fct_enabled 时按关闭处理，避免首次授权失败就默认改写界面。 */
    public boolean enabled = false;
    /** 0f..1f，卡片压暗强度倍率 */
    public float opacity = 1f;
    /** 0f..3f，模糊半径倍率，1f = 原厂 */
    public float blurScale = 1f;
    /** 卡片色调（只用 RGB，alpha 由各处自己算）；0 = 跟随原厂 */
    public int color = Const.DEF_COLOR;
    /** 0f..1f，展开卡片渐变底色的 alpha 倍率；1f = 原厂 */
    public float cardBg = 1f;
    /** 侧滑返回箭头是否改成竖向小胶囊 */
    public boolean backCapsule = false;
    public int version = 0;
    /** 第三方流体云卡片是否跟随普通通知卡片的背景 */
    public boolean matchNormalCard = true;

    private static final Remote INSTANCE = new Remote();
    private static long lastRead = 0L;
    private static boolean logged = false;
    private static Context ctx;

    private Remote() {
    }

    public static void attachContext(Context c) {
        if (c == null) {
            return;
        }
        Context app = c.getApplicationContext();
        ctx = (app != null) ? app : c;
    }

    public static Context context() {
        return ctx;
    }

    public static Remote get() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRead > 600L) {
            lastRead = now;
            reload();
        }
        return INSTANCE;
    }

    private static void reload() {
        Context c = ctx;
        if (c == null) {
            return;
        }
        try {
            int op = Prefs.getInt(c, Const.K_OPACITY, Const.DEF_OPACITY);
            int bl = Prefs.getInt(c, Const.K_BLUR, Const.DEF_BLUR);
            int ver = Prefs.getInt(c, Const.K_VER, 0);
            int oldVer = INSTANCE.version;
            INSTANCE.enabled = Prefs.getBool(c, Const.K_ENABLED, false);
            INSTANCE.opacity = clamp(op / 100f, 0f, 1f);
            INSTANCE.blurScale = clamp(bl / 100f, 0f, 3f);
            INSTANCE.color = Prefs.getInt(c, Const.K_COLOR, Const.DEF_COLOR);
            INSTANCE.cardBg = clamp(Prefs.getInt(c, Const.K_CARD_BG, Const.DEF_CARD_BG) / 100f, 0f, 1f);
            INSTANCE.backCapsule = Prefs.getBool(c, Const.K_BACK_CAPSULE, false);
            INSTANCE.version = ver;
            INSTANCE.matchNormalCard = Prefs.getBool(c, Const.K_MATCH, true);
            // 首次启动 + 每次版本号变化都打一行，方便判断「app 存进去了没」
            if (!logged || ver != oldVer) {
                logged = true;
                XposedBridge.log("[FCT] prefs enabled=" + INSTANCE.enabled
                        + " op=" + INSTANCE.opacity
                        + " blur=" + INSTANCE.blurScale
                        + " color=" + Integer.toHexString(INSTANCE.color)
                        + " cardBg=" + INSTANCE.cardBg
                        + " ver=" + ver + (ver != oldVer ? " (changed)" : ""));
            }
        } catch (Throwable t) {
            if (!logged) {
                logged = true;
                XposedBridge.log("[FCT] read prefs failed: " + t);
            }
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
