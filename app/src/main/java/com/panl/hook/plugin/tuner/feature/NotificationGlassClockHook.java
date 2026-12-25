package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 原生通知中心的“玻璃紧凑时钟”。
 *
 * <p>图一的原生通知中心本身已是左上角紧凑排版；本功能不移动日期/时间/运营商，
 * 而是在开启时只给原生时间 TextView（qs_footer_clock）加一层通透的银白—冰蓝—淡紫
 * 线性渐变玻璃色。保留原生粗体、字号、位置、分钟跳动及运营商行。关闭即还原原始
 * 文字颜色、着色器、阴影与图层类型，不改通知卡片，也不依赖其它 LSP 插件。</p>
 */
public final class NotificationGlassClockHook {
    public static final String K_GLASS_CLOCK = "fct_cc_glass_clock";
    private static final String TAG = "[FCT-GlassClock] ";
    private static final String TIME_ID = "qs_footer_clock";
    private static final Map<TextView, Saved> SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, Saved>());

    private NotificationGlassClockHook() {
    }

    public static void install(ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof TextView)) return;
                    TextView tv = (TextView) param.thisObject;
                    try {
                        if (tv.getId() == View.NO_ID) return;
                        String name = tv.getResources().getResourceEntryName(tv.getId());
                        if (!TIME_ID.equals(name)) return;
                        Context c = tv.getContext();
                        boolean on = Settings.Global.getInt(
                                c.getContentResolver(), K_GLASS_CLOCK, 0) != 0;
                        if (on) apply(tv);
                        else restore(tv);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + "hook installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    private static void apply(TextView tv) {
        Saved s = SAVED.get(tv);
        if (s == null) {
            s = new Saved(tv);
            SAVED.put(tv, s);
        }
        // 斜向渐变模拟玻璃对壁纸冷暖色的折射；保留一定透明感，后面的模糊背景仍透出。
        LinearGradient glass = new LinearGradient(
                0f, 0f, 560f, 190f,
                new int[]{
                        0xF2FFFFFF,
                        0xC8D9F7F5,
                        0xC9E9D9F6,
                        0xD9F5E9E2,
                        0xF2FFFFFF
                },
                new float[]{0f, 0.26f, 0.55f, 0.78f, 1f},
                Shader.TileMode.CLAMP);
        Paint p = tv.getPaint();
        p.setShader(glass);
        p.setColor(0xFFFFFFFF);
        p.setAlpha(255);
        tv.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        tv.setShadowLayer(7f, 0f, 1.5f, 0x66FFFFFF);
        tv.setTextColor(ColorStateList.valueOf(0xFFFFFFFF));
        tv.invalidate();
    }

    private static void restore(TextView tv) {
        Saved s = SAVED.remove(tv);
        if (s == null) return;
        tv.setLayerType(s.layerType, null);
        tv.setShadowLayer(s.shadowRadius, s.shadowDx, s.shadowDy, s.shadowColor);
        tv.setPaintFlags(s.paintFlags);
        tv.setTextColor(s.colors);
        Paint p = tv.getPaint();
        p.setShader(s.shader);
        p.setAlpha(s.paintAlpha);
        tv.invalidate();
    }

    /** 设置切换后只重启系统界面作用域，不重启手机、不碰 system_server。 */
    public static void reloadAsync() {
        new Thread(() -> {
            for (String cmd : new String[]{"killall com.android.systemui", "pkill -f com.android.systemui"}) {
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                    if (p.waitFor() == 0) return;
                } catch (Throwable ignored) {
                }
            }
        }, "FCT-GlassClock-Reload").start();
    }

    private static final class Saved {
        final ColorStateList colors;
        final int paintAlpha;
        final int paintFlags;
        final Shader shader;
        final int layerType;
        final float shadowRadius, shadowDx, shadowDy;
        final int shadowColor;

        Saved(TextView tv) {
            colors = tv.getTextColors();
            paintAlpha = tv.getPaint().getAlpha();
            paintFlags = tv.getPaintFlags();
            shader = tv.getPaint().getShader();
            layerType = tv.getLayerType();
            shadowRadius = tv.getShadowRadius();
            shadowDx = tv.getShadowDx();
            shadowDy = tv.getShadowDy();
            shadowColor = tv.getShadowColor();
        }
    }
}
