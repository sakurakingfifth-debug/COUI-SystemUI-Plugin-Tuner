package com.revo.livephoto6s.hook;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;

/** 抓相机预览里某个矩形，缩小后做多遍盒式模糊，得到平滑（不是马赛克）的底图 */
final class Capture {

    interface Cb {
        void onBitmap(Bitmap bmp);
    }

    static void preview(final Activity activity, Rect barRect, final Cb cb) {
        try {
            ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            int id = activity.getResources().getIdentifier("gl_root_view", "id", HookConfig.PKG_CAMERA);
            View sv = id == 0 ? null : decor.findViewById(id);
            if (!(sv instanceof SurfaceView) || sv.getWidth() <= 0) {
                // 没有预览 SurfaceView 时，直接抓整个窗口（含相机 UI），效果一样
                captureWindow(activity, barRect, cb);
                return;
            }
            int[] svLoc = new int[2];
            sv.getLocationOnScreen(svLoc);
            Rect src = new Rect(barRect);
            src.offset(-svLoc[0], -svLoc[1]);
            if (!src.intersect(new Rect(0, 0, sv.getWidth(), sv.getHeight()))) {
                cb.onBitmap(null);
                return;
            }
            final int w = Math.max(1, src.width() / 4);
            final int h = Math.max(1, src.height() / 4);
            final Bitmap small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            PixelCopy.request((SurfaceView) sv, src, small, result -> {
                if (result != PixelCopy.SUCCESS) {
                    cb.onBitmap(null);
                    return;
                }
                cb.onBitmap(boxBlur(small, Math.max(2, w / 20)));
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            XLog.w("capture failed: " + t);
            cb.onBitmap(null);
        }
    }

    private static void captureWindow(final Activity activity, Rect barRect, final Cb cb) {
        try {
            final int w = Math.max(1, barRect.width() / 4);
            final int h = Math.max(1, barRect.height() / 4);
            final Bitmap small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            PixelCopy.request(activity.getWindow(), barRect, small, result ->
                    cb.onBitmap(result == PixelCopy.SUCCESS ? boxBlur(small, Math.max(2, w / 20)) : null),
                    new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            cb.onBitmap(null);
        }
    }

    /** 三遍盒式模糊，近似高斯；在 1/4 缩略图上跑，几毫秒完成 */
    static Bitmap boxBlur(Bitmap src, int radius) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] pix = new int[w * h];
        src.getPixels(pix, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        for (int pass = 0; pass < 3; pass++) {
            blurPass(pix, tmp, w, h, radius, true);
            blurPass(tmp, pix, w, h, radius, false);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(pix, 0, w, 0, 0, w, h);
        return out;
    }

    private static void blurPass(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h;
        int lines = horizontal ? h : w;
        for (int line = 0; line < lines; line++) {
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int c = get(in, w, horizontal, line, Math.max(0, Math.min(n - 1, i)));
                a += (c >>> 24) & 0xFF;
                rr += (c >> 16) & 0xFF;
                gg += (c >> 8) & 0xFF;
                bb += c & 0xFF;
            }
            int count = 2 * r + 1;
            for (int i = 0; i < n; i++) {
                int c = ((a / count) << 24) | ((rr / count) << 16) | ((gg / count) << 8) | (bb / count);
                set(out, w, horizontal, line, i, c);
                int addIdx = Math.min(n - 1, i + r + 1);
                int subIdx = Math.max(0, i - r);
                int add = get(in, w, horizontal, line, addIdx);
                int sub = get(in, w, horizontal, line, subIdx);
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static int get(int[] a, int w, boolean horizontal, int line, int i) {
        return horizontal ? a[line * w + i] : a[i * w + line];
    }

    private static void set(int[] a, int w, boolean horizontal, int line, int i, int c) {
        if (horizontal) {
            a[line * w + i] = c;
        } else {
            a[i * w + line] = c;
        }
    }

    private Capture() {
    }
}
