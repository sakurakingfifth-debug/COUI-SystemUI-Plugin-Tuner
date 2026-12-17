package com.revo.livephoto6s.hook;

import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 相机自己的背景模糊：直接调 ColorOS 的 {@code com.oplus.view.ViewRootManager}。
 *
 * 反编译相机（classes.dex 的 {@code h4.a}「BackgroundBlurBuilder」）可以看到它就是这么做的：
 *
 * <pre>
 *   ViewRootManager vrm = new ViewRootManager(view);
 *   Drawable blur = vrm.getBackgroundBlurDrawable();
 *   OplusBlurParam p = new OplusBlurParam();
 *   p.setBlurType(2);
 *   p.setMaterialParams(2, mix[], blend[]);
 *   p.setSmoothCornerWeight(weight);
 *   p.setSmoothCornerType(1);
 *   vrm.setBlurParams(p);
 *   vrm.setBlurRadius(radius);
 *   view.setBackground(blur);
 * </pre>
 *
 * 这个 drawable 由系统合成，**实时跟随背景**、且是真正的高斯模糊（不是截帧放大那种马赛克），
 * 和相机 EV 面板用的是同一条管线。全部走反射，非 ColorOS 设备上失败就返回 false 交给兜底实现。
 */
final class OplusBlur {

    private static boolean sUnavailable;

    static boolean isSupported(ClassLoader cl) {
        XLog.i("blur.chk sdk=" + Build.VERSION.SDK_INT + " cl=" + cl
                + " cachedUnavailable=" + sUnavailable);
        if (sUnavailable) {
            return false;
        }
        if (Build.VERSION.SDK_INT < 31) {
            XLog.i("blur.chk sdk too low");
            return false;
        }
        try {
            Class<?> vrm = Class.forName("com.oplus.view.ViewRootManager", false, cl);
            XLog.i("blur.chk ViewRootManager ok, ctors=" + vrm.getDeclaredConstructors().length
                    + " methods=" + vrm.getDeclaredMethods().length);
            Class<?> param = Class.forName("com.oplus.graphics.OplusBlurParam", false, cl);
            XLog.i("blur.chk OplusBlurParam ok, methods=" + param.getDeclaredMethods().length);
            return true;
        } catch (Throwable t) {
            XLog.w("blur.chk class not found: " + t);
            return false;
        }
    }

    /**
     * 给 view 装上系统级模糊背景。
     *
     * @param radiusPx 模糊半径（px）
     * @param cornerPx 圆角（px），胶囊传高度的一半
     */
    static Drawable create(View view, ClassLoader cl, int radiusPx, final float cornerPx,
                      float[] mix, float[] blend) {
        if (!isSupported(cl)) {
            return null;
        }
        XLog.i("blur.create enter");
        try {
            // 让系统按胶囊轮廓裁剪模糊：必须在 setBlurParams 之前就位
            view.setClipToOutline(true);
            view.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), cornerPx);
                }
            });
            view.invalidateOutline();

            Class<?> vrmClass = Class.forName("com.oplus.view.ViewRootManager", false, cl);
            Constructor<?> ctor = vrmClass.getConstructor(View.class);
            Object vrm = ctor.newInstance(view);
            XLog.i("blur.create vrm=" + vrm);

            Method getDrawable = vrmClass.getMethod("getBackgroundBlurDrawable");
            Drawable blur = (Drawable) getDrawable.invoke(vrm);
            XLog.i("blur.create drawable=" + blur);
            try {
                // BackgroundBlurDrawable.setCornerRadius(float)：官方胶囊的圆角就靠它
                Method setCorner = blur.getClass().getDeclaredMethod("setCornerRadius", float.class);
                setCorner.setAccessible(true);
                // 8 个半径的版本更可靠：TL,TR,BR,BL 各 (x,y)
                float r8 = cornerPx;
                try {
                    Method m8 = blur.getClass().getDeclaredMethod("setCornerRadius",
                            float.class, float.class, float.class, float.class,
                            float.class, float.class, float.class, float.class);
                    m8.setAccessible(true);
                    m8.invoke(blur, r8, r8, r8, r8, r8, r8, r8, r8);
                } catch (Throwable t2) {
                    setCorner.invoke(blur, cornerPx);
                }
                try {
                    Method up = blur.getClass().getDeclaredMethod("updatePath");
                    up.setAccessible(true);
                    up.invoke(blur);
                } catch (Throwable ignore) {
                }
                XLog.i("blur.corner radius=" + cornerPx);
            } catch (Throwable t) {
                XLog.w("blur.corner failed: " + t);
            }
            try {
                Method setBlurColor = blur.getClass().getDeclaredMethod(
                        "setBlurColor", float.class, float.class, float.class, float.class);
                setBlurColor.setAccessible(true);
                setBlurColor.invoke(blur, mix[0], mix[1], mix[2], mix[3]);
                XLog.i("blur.color set -> " + blur);
            } catch (Throwable t) {
                XLog.w("blur.color failed: " + t);
            }
            try {
                StringBuilder sb = new StringBuilder();
                for (java.lang.reflect.Method m : blur.getClass().getDeclaredMethods()) {
                    sb.append(m.getName()).append('(');
                    for (Class<?> c : m.getParameterTypes()) sb.append(c.getSimpleName()).append(',');
                    sb.append(") ");
                }
                XLog.i("blur.drawable methods: " + sb);
                StringBuilder sb2 = new StringBuilder();
                for (java.lang.reflect.Field f : blur.getClass().getDeclaredFields()) {
                    sb2.append(f.getName()).append(':').append(f.getType().getSimpleName()).append(' ');
                }
                XLog.i("blur.drawable fields: " + sb2);
            } catch (Throwable ignore) {
            }
            if (blur == null) {
                return null;
            }

            Class<?> paramClass = Class.forName("com.oplus.graphics.OplusBlurParam", false, cl);
            try {
                StringBuilder sb = new StringBuilder();
                for (Method mm : paramClass.getDeclaredMethods()) {
                    sb.append(mm.getName()).append('(');
                    for (Class<?> c : mm.getParameterTypes()) sb.append(c.getSimpleName()).append(',');
                    sb.append(") ");
                }
                XLog.i("blurParam methods: " + sb);
            } catch (Throwable ignore) {
            }
            Object param = paramClass.getConstructor().newInstance();

            paramClass.getMethod("setBlurType", int.class).invoke(param, 2);
            paramClass.getMethod("setMaterialParams", int.class, float[].class, float[].class)
                    .invoke(param, 3, mix, blend);

            // 圆角平滑：相机在高版本上才设，失败不影响主流程
            try {
                paramClass.getMethod("setSmoothCornerWeight", float.class)
                        .invoke(param, Math.min(1f, cornerPx / Math.max(1f, view.getHeight())));
            } catch (Throwable ignore) {
            }
            try {
                paramClass.getMethod("setSmoothCornerType", int.class).invoke(param, 2);
            } catch (Throwable ignore) {
            }

            vrmClass.getMethod("setBlurParams", paramClass).invoke(vrm, param);
            vrmClass.getMethod("setBlurRadius", int.class).invoke(vrm, radiusPx);
            try {
                java.lang.reflect.Field f = blur.getClass().getDeclaredField("mBlurColor");
                f.setAccessible(true);
                XLog.i("blurParams now: " + blur);
            } catch (Throwable ignore) {
            }

            XLog.i("oplus blur ready, radius=" + radiusPx);
            return blur;
        } catch (Throwable t) {
            XLog.w("oplus blur unavailable: " + t);
            return null;
        }
    }

    private OplusBlur() {
    }
}
