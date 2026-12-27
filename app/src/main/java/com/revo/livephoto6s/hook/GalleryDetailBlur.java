package com.revo.livephoto6s.hook;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.ImageView;

import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * 相册新版页内详情的背景通常是纯白/纯黑 drawable。开启开关后，在详情面板上滑前
 * 暂时隐藏面板，截取面板下方当前照片，再把背景替换为照片的模糊快照并叠加亮/暗色
 * 半透明蒙层保证文字可读；模糊度与透明度由模块滑杆控制，默认值优先保证可读性。
 * 只作用于相册进程里的详情滚动容器，不改变内容与点击行为。
 */
final class GalleryDetailBlur {
    private static final String CLS_PANEL_SCROLL_VIEW =
            "com.oplus.gallery.photo_page.ui.section.details.widget.PanelScrollView";
    private static final int MIN_SAMPLE_DIVISOR = 4;
    private static final int MAX_SAMPLE_DIVISOR = 20;
    private static final int MAX_BLUR_RADIUS = 10;
    private static final int LIGHT_FALLBACK = Color.rgb(255, 255, 255);
    private static final int DARK_FALLBACK = Color.rgb(0, 0, 0);
    private static final int MAX_RETRIES = 3;
    private static final long RETRY_DELAY_MS = 120L;
    private static final long CAPTURE_TIMEOUT_MS = 800L;
    private static final WeakHashMap<View, State> STATES = new WeakHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class State {
        long version;
        boolean night;
        int blurLevel;
        int transparency;
        boolean capturePending;
        int retries;
        boolean verticalOpen;
        boolean panelOpen;
        boolean openHandled;
        boolean activeEnabled;
        long nextConfigCheck;
        Capture activeCapture;
        ViewTreeObserver observer;
        ViewTreeObserver.OnPreDrawListener watcher;
        Drawable nativeBackground;
        Drawable appliedDrawable;
    }

    private GalleryDetailBlur() {
    }

    static void install(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_PANEL_SCROLL_VIEW, cl,
                    "setBackgroundResource", int.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (!HookConfig.galleryDetailBlurEnabled()) return;
                            if (!(param.thisObject instanceof View)) return;
                            int resid = param.args[0] instanceof Integer ? (Integer) param.args[0] : 0;
                            if (resid == 0) return;
                            apply((View) param.thisObject, resid);
                        }
                    });
            XLog.i("gallery detail blur hook installed");
        } catch (Throwable t) {
            XLog.w("gallery detail blur hook failed: " + t);
        }
    }

    private static void apply(View panel, int resid) {
        String name = null;
        try {
            name = panel.getResources().getResourceEntryName(resid);
        } catch (Throwable ignored) {
        }
        boolean night = name != null && name.endsWith("_night");
        if (name == null) {
            night = (panel.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        }
        int level = HookConfig.galleryDetailBlurLevel();
        int transparency = HookConfig.galleryDetailBlurTransparency();
        final State state;
        Drawable fallback = null;
        synchronized (STATES) {
            state = STATES.computeIfAbsent(panel, ignored -> new State());
            Drawable current = panel.getBackground();
            if (current != null && current != state.appliedDrawable
                    && !(current instanceof BlurDrawable)) {
                Drawable copy = cloneDrawable(current, panel);
                if (copy != null) state.nativeBackground = copy;
            }
            state.night = night;
            state.blurLevel = level;
            state.transparency = transparency;
            state.version++;
            if (state.activeCapture == null) state.capturePending = false;
            state.retries = 0;
            state.openHandled = false;
            if (!state.verticalOpen) {
                fallback = new ColorDrawable(fallbackColor(night));
                state.appliedDrawable = fallback;
            }
        }
        // 面板尚未打开时先用原生纯色兜底；打开时再重新读取滑杆并截图。
        if (fallback != null) panel.setBackground(fallback);
        ensureWatcher(panel, state);
    }

    /**
     * 每个 PanelScrollView 只挂一个常驻的 OnPreDrawListener：负责识别面板每次打开/关闭、
     * 重新读取模糊度与透明度，并在打开时触发截图。这样即使相册复用同一个面板实例、
     * 不再重新调用 setBackgroundResource，滑杆改动也能在下一次打开时生效。
     */
    private static void ensureWatcher(final View panel, final State state) {
        synchronized (STATES) {
            if (state.watcher != null && state.observer != null && state.observer.isAlive()) {
                return;
            }
        }
        final ViewTreeObserver observer = panel.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener watcher =
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        return handlePreDraw(panel, state);
                    }
                };
        synchronized (STATES) {
            if (state.watcher != null && state.observer != null && state.observer.isAlive()) {
                return;
            }
            state.watcher = watcher;
            state.observer = observer;
        }
        observer.addOnPreDrawListener(watcher);
    }

    private static boolean handlePreDraw(View panel, State state) {
        if (!panel.isAttachedToWindow() || panel.getWidth() <= 0 || panel.getHeight() <= 0) {
            return true;
        }
        int[] location = new int[2];
        panel.getLocationInWindow(location);
        int screenHeight = panel.getResources().getDisplayMetrics().heightPixels;
        boolean vertical = location[1] < screenHeight - 2;
        boolean settled = location[0] > -16 && location[0] < 16;
        boolean resetClosed = false;
        boolean needHandle = false;
        Capture stale = null;
        synchronized (STATES) {
            if (vertical && !state.verticalOpen) {
                state.verticalOpen = true;
                state.retries = 0;
            } else if (!vertical && state.verticalOpen) {
                state.verticalOpen = false;
                state.panelOpen = false;
                state.openHandled = false;
                state.version++;
                stale = state.activeCapture;
                if (stale == null) state.capturePending = false;
                resetClosed = true;
            }
            if (vertical && !settled) {
                if (state.panelOpen) {
                    state.panelOpen = false;
                    state.openHandled = false;
                    state.version++;
                    stale = state.activeCapture;
                    if (stale == null) state.capturePending = false;
                }
            } else if (vertical && settled && !state.panelOpen) {
                state.panelOpen = true;
                state.openHandled = false;
                state.version++;
                state.capturePending = false;
                state.retries = 0;
            }
            if (state.panelOpen && !state.openHandled && !state.capturePending) {
                needHandle = true;
            }
        }
        if (stale != null) stale.cancel();
        if (resetClosed) resetClosedBackground(panel, state);
        if (!needHandle) {
            boolean shouldCheck = false;
            boolean activeEnabled = false;
            int level = 0;
            int transparency = 0;
            synchronized (STATES) {
                if (state.panelOpen && state.openHandled && !state.capturePending) {
                    long now = SystemClock.uptimeMillis();
                    if (now >= state.nextConfigCheck) {
                        state.nextConfigCheck = now + 500L;
                        shouldCheck = true;
                        activeEnabled = state.activeEnabled;
                        level = state.blurLevel;
                        transparency = state.transparency;
                    }
                }
            }
            if (shouldCheck) {
                boolean enabled = HookConfig.galleryDetailBlurEnabled();
                int currentLevel = HookConfig.galleryDetailBlurLevel();
                int currentTransparency = HookConfig.galleryDetailBlurTransparency();
                if (enabled != activeEnabled
                        || (enabled && (currentLevel != level
                        || currentTransparency != transparency))) {
                    synchronized (STATES) {
                        if (state.panelOpen && state.openHandled && !state.capturePending) {
                            state.openHandled = false;
                            needHandle = true;
                        }
                    }
                }
            }
        }
        if (needHandle) handleOpen(panel, state);
        return true;
    }

    private static void handleOpen(final View panel, final State state) {
        boolean enabled = HookConfig.galleryDetailBlurEnabled();
        int level = HookConfig.galleryDetailBlurLevel();
        int transparency = HookConfig.galleryDetailBlurTransparency();
        long version = 0;
        Drawable nextBackground = null;
        synchronized (STATES) {
            if (!state.panelOpen) return;
            if (state.activeCapture != null) {
                state.openHandled = false;
                return;
            }
            state.openHandled = true;
            state.version++;
            state.capturePending = false;
            state.nextConfigCheck = SystemClock.uptimeMillis() + 500L;
            if (!enabled) {
                state.activeEnabled = false;
                if (isOurBackground(panel, state)) {
                    nextBackground = nativeDrawableCopy(state, panel);
                    state.appliedDrawable = nextBackground;
                }
            } else {
                state.activeEnabled = true;
                state.blurLevel = level;
                state.transparency = transparency;
                version = state.version;
                nextBackground = new ColorDrawable(fallbackColor(state.night));
                state.appliedDrawable = nextBackground;
            }
        }
        if (!enabled) {
            if (nextBackground != null) panel.setBackground(nextBackground);
            return;
        }
        if (nextBackground != null) panel.setBackground(nextBackground);
        stripDetailsIconBackdrops(panel);
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                stripDetailsIconBackdrops(panel);
            }
        }, 250L);
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                stripDetailsIconBackdrops(panel);
            }
        }, 800L);
        startCapture(panel, state, version);
    }

    /**
     * 详情卡片右侧的类型图标（截屏/录屏等）矢量资源自带一层与原生纯色背景同色的不透明方形底，
     * 换成模糊背景后会露出方块。这里把图标绘制到小位图，检测外圈是否为不透明纯白/纯黑方形底，
     * 若是则只抠掉底色像素，保留前景图形，再替换回 ImageView。
     */
    private static void stripDetailsIconBackdrops(View root) {
        if (root == null) return;
        if (root instanceof ImageView) {
            stripIconBackdrop((ImageView) root);
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                stripDetailsIconBackdrops(group.getChildAt(i));
            }
        }
    }

    private static void stripIconBackdrop(ImageView view) {
        Drawable drawable = view.getDrawable();
        if (drawable == null) return;
        int width = drawable.getIntrinsicWidth();
        int height = drawable.getIntrinsicHeight();
        if (width <= 0 || height <= 0) {
            width = view.getWidth();
            height = view.getHeight();
        }
        if (width <= 0 || height <= 0 || width > 160 || height > 160) return;
        Bitmap bitmap = null;
        try {
            Drawable source = drawable;
            Drawable.ConstantState state = drawable.getConstantState();
            if (state != null) source = state.newDrawable(view.getResources()).mutate();
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            source.setBounds(0, 0, width, height);
            source.draw(canvas);
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            int bandX = Math.max(1, width / 10);
            int bandY = Math.max(1, height / 10);
            int ringCount = 0;
            int lightCount = 0;
            int darkCount = 0;
            for (int y = 1; y < height - 1; y++) {
                boolean yBand = y < bandY || y >= height - bandY;
                for (int x = 1; x < width - 1; x++) {
                    if (!yBand && x >= bandX && x < width - bandX) continue;
                    ringCount++;
                    int pixel = pixels[y * width + x];
                    if ((pixel >>> 24) < 250) continue;
                    int r = (pixel >>> 16) & 0xff;
                    int g = (pixel >>> 8) & 0xff;
                    int b = pixel & 0xff;
                    if (r >= 240 && g >= 240 && b >= 240) {
                        lightCount++;
                    } else if (r <= 15 && g <= 15 && b <= 15) {
                        darkCount++;
                    }
                }
            }
            if (ringCount == 0) {
                bitmap.recycle();
                return;
            }
            boolean stripLight = lightCount * 10 >= ringCount * 6;
            boolean stripDark = darkCount * 10 >= ringCount * 6;
            if (!stripLight && !stripDark) {
                bitmap.recycle();
                return;
            }
            int changed = 0;
            for (int i = 0; i < pixels.length; i++) {
                int pixel = pixels[i];
                if ((pixel >>> 24) < 250) continue;
                int r = (pixel >>> 16) & 0xff;
                int g = (pixel >>> 8) & 0xff;
                int b = pixel & 0xff;
                boolean base = stripLight
                        ? r >= 240 && g >= 240 && b >= 240
                        : r <= 15 && g <= 15 && b <= 15;
                if (base) {
                    pixels[i] = 0;
                    changed++;
                }
            }
            if (changed == 0) {
                bitmap.recycle();
                return;
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            bitmap.setDensity(view.getResources().getDisplayMetrics().densityDpi);
            view.setImageDrawable(new BitmapDrawable(view.getResources(), bitmap));
        } catch (Throwable ignored) {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private static boolean isOurBackground(View panel, State state) {
        Drawable current = panel.getBackground();
        return current != null && (current == state.appliedDrawable
                || current instanceof BlurDrawable);
    }

    private static Drawable nativeDrawableCopy(State state, View panel) {
        Drawable copy = cloneDrawable(state.nativeBackground, panel);
        if (copy == null) copy = new ColorDrawable(fallbackColor(state.night));
        return copy;
    }

    private static Drawable cloneDrawable(Drawable source, View panel) {
        if (source == null) return null;
        try {
            Drawable.ConstantState constantState = source.getConstantState();
            if (constantState != null) {
                return constantState.newDrawable(panel.getResources()).mutate();
            }
        } catch (Throwable ignored) {
        }
        return source;
    }

    private static void resetClosedBackground(View panel, State state) {
        Drawable target = null;
        synchronized (STATES) {
            if (isOurBackground(panel, state)) {
                target = nativeDrawableCopy(state, panel);
                state.appliedDrawable = target;
            }
        }
        if (target != null) panel.setBackground(target);
    }

    private static void startCapture(final View panel, final State state, final long version) {
        synchronized (STATES) {
            if (state.version != version || !state.panelOpen
                    || state.activeCapture != null) return;
        }
        final Window window = findWindow(panel);
        if (window == null) {
            scheduleRetry(state, version);
            return;
        }
        final int width = panel.getWidth();
        final int height = panel.getHeight();
        final int screenWidth = panel.getResources().getDisplayMetrics().widthPixels;
        final int screenHeight = panel.getResources().getDisplayMetrics().heightPixels;
        if (width <= 0 || height <= 0 || width > screenWidth || height > screenHeight) {
            scheduleRetry(state, version);
            return;
        }
        final Bitmap raw;
        try {
            raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (Throwable ignored) {
            scheduleRetry(state, version);
            return;
        }
        Capture capture = new Capture(panel, state, version, window, raw, width, height,
                Math.max(0, (screenWidth - width) / 2),
                Math.max(0, screenHeight - height));
        synchronized (STATES) {
            if (state.version != version || !state.panelOpen
                    || state.activeCapture != null) {
                raw.recycle();
                return;
            }
            state.capturePending = true;
            state.activeCapture = capture;
        }
        capture.run();
    }

    private static void scheduleRetry(final State state, final long version) {
        synchronized (STATES) {
            if (state.version != version) return;
            state.capturePending = false;
            if (state.retries >= MAX_RETRIES) {
                return;
            }
            state.retries++;
        }
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                synchronized (STATES) {
                    if (state.version != version || !state.panelOpen) return;
                    state.openHandled = false;
                }
            }
        }, RETRY_DELAY_MS);
    }

    private static Window findWindow(View view) {
        Window window = unwrapWindow(view.getContext());
        if (window != null) return window;
        return unwrapWindow(view.getRootView().getContext());
    }

    private static Window unwrapWindow(Context context) {
        for (int i = 0; i < 8 && context != null; i++) {
            if (context instanceof Activity) return ((Activity) context).getWindow();
            if (!(context instanceof ContextWrapper)) break;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    private static final class Capture implements PixelCopy.OnPixelCopyFinishedListener {
        private final View panel;
        private final State state;
        private final long version;
        private final Window window;
        private final Bitmap raw;
        private final int width;
        private final int height;
        private final int left;
        private final int top;
        private final int oldVisibility;
        private boolean finished;
        private boolean requested;

        Capture(View panel, State state, long version, Window window, Bitmap raw,
                int width, int height, int left, int top) {
            this.panel = panel;
            this.state = state;
            this.version = version;
            this.window = window;
            this.raw = raw;
            this.width = width;
            this.height = height;
            this.left = left;
            this.top = top;
            this.oldVisibility = panel.getVisibility();
        }

        void run() {
            panel.setVisibility(View.INVISIBLE);
            MAIN.postDelayed(new Runnable() {
                @Override public void run() {
                    timeout();
                }
            }, CAPTURE_TIMEOUT_MS);
            awaitFrames(2);
        }

        private void awaitFrames(final int remaining) {
            Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
                @Override public void doFrame(long frameTimeNanos) {
                    if (finished) return;
                    if (state.version != version) {
                        abort();
                        return;
                    }
                    if (remaining > 0) {
                        awaitFrames(remaining - 1);
                    } else {
                        request();
                    }
                }
            });
        }

        private void request() {
            if (finished) return;
            requested = true;
            try {
                PixelCopy.request(window,
                        new Rect(left, top, left + width, top + height), raw, this, MAIN);
            } catch (Throwable ignored) {
                requested = false;
                fail();
            }
        }

        @Override public void onPixelCopyFinished(int copyResult) {
            if (finished) {
                raw.recycle();
                return;
            }
            finished = true;
            if (state.version != version) {
                finishCleanup();
                raw.recycle();
                return;
            }
            boolean owned = finishCleanup();
            if (!owned) {
                raw.recycle();
                return;
            }
            if (copyResult != PixelCopy.SUCCESS) {
                raw.recycle();
                scheduleRetry(state, version);
                return;
            }
            Bitmap blur = blurCaptured(raw, width, height, state.blurLevel);
            raw.recycle();
            if (blur == null) {
                scheduleRetry(state, version);
                return;
            }
            BlurDrawable drawable = new BlurDrawable(blur,
                    scrimColor(state.night, state.transparency));
            synchronized (STATES) {
                state.appliedDrawable = drawable;
            }
            panel.setBackground(drawable);
            stripDetailsIconBackdrops(panel);
        }

        private void abort() {
            if (finished) return;
            finished = true;
            finishCleanup();
            if (!requested) raw.recycle();
        }

        private void fail() {
            if (finished) return;
            finished = true;
            boolean owned = finishCleanup();
            if (!requested) raw.recycle();
            if (owned) scheduleRetry(state, version);
        }

        private void timeout() {
            if (finished) return;
            finished = true;
            boolean owned = finishCleanup();
            if (!requested) raw.recycle();
            if (!owned) return;
            scheduleRetry(state, version);
        }

        void cancel() {
            if (finished) return;
            finished = true;
            finishCleanup();
            if (!requested) raw.recycle();
        }

        private boolean finishCleanup() {
            boolean owned;
            synchronized (STATES) {
                owned = state.activeCapture == this;
                if (owned) {
                    state.activeCapture = null;
                    state.capturePending = false;
                }
            }
            if (owned) panel.setVisibility(oldVisibility);
            return owned;
        }
    }

    private static Bitmap blurCaptured(Bitmap raw, int width, int height, int blurLevel) {
        float level = clamp(blurLevel, 0, 100) / 100f;
        int divisor = Math.round(MIN_SAMPLE_DIVISOR
                + (MAX_SAMPLE_DIVISOR - MIN_SAMPLE_DIVISOR) * level);
        int radius = Math.round(MAX_BLUR_RADIUS * level);
        int bw = Math.max(1, width / divisor);
        int bh = Math.max(1, height / divisor);
        Bitmap small = null;
        try {
            small = Bitmap.createScaledBitmap(raw, bw, bh, true);
            int[] pixels = new int[bw * bh];
            small.getPixels(pixels, 0, bw, 0, 0, bw, bh);
            blur(pixels, bw, bh, radius);
            small.setPixels(pixels, 0, bw, 0, 0, bw, bh);
            return small;
        } catch (Throwable ignored) {
            if (small != null) small.recycle();
            return null;
        }
    }

    private static int scrimColor(boolean night, int transparency) {
        int percent = clamp(transparency, 0, 100);
        int alpha = 255 - Math.round(255f * percent / 100f);
        return night ? Color.argb(alpha, 0, 0, 0) : Color.argb(alpha, 255, 255, 255);
    }

    private static int fallbackColor(boolean night) {
        return night ? DARK_FALLBACK : LIGHT_FALLBACK;
    }

    private static void blur(int[] pixels, int width, int height, int radius) {
        if (radius <= 0 || width <= 0 || height <= 0) return;
        int[] temp = new int[pixels.length];
        for (int pass = 0; pass < 3; pass++) {
            boxBlurHorizontal(pixels, temp, width, height, radius);
            boxBlurVertical(temp, pixels, width, height, radius);
        }
    }

    private static void boxBlurHorizontal(int[] src, int[] dst,
            int width, int height, int radius) {
        int div = radius * 2 + 1;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            int a = 0, r = 0, g = 0, b = 0;
            for (int x = -radius; x <= radius; x++) {
                int pixel = src[row + clamp(x, 0, width - 1)];
                a += (pixel >>> 24) & 0xff;
                r += (pixel >>> 16) & 0xff;
                g += (pixel >>> 8) & 0xff;
                b += pixel & 0xff;
            }
            for (int x = 0; x < width; x++) {
                dst[row + x] = ((a / div) << 24) | ((r / div) << 16)
                        | ((g / div) << 8) | (b / div);
                int out = src[row + clamp(x - radius, 0, width - 1)];
                int in = src[row + clamp(x + radius + 1, 0, width - 1)];
                a += ((in >>> 24) & 0xff) - ((out >>> 24) & 0xff);
                r += ((in >>> 16) & 0xff) - ((out >>> 16) & 0xff);
                g += ((in >>> 8) & 0xff) - ((out >>> 8) & 0xff);
                b += (in & 0xff) - (out & 0xff);
            }
        }
    }

    private static void boxBlurVertical(int[] src, int[] dst,
            int width, int height, int radius) {
        int div = radius * 2 + 1;
        for (int x = 0; x < width; x++) {
            int a = 0, r = 0, g = 0, b = 0;
            for (int y = -radius; y <= radius; y++) {
                int pixel = src[clamp(y, 0, height - 1) * width + x];
                a += (pixel >>> 24) & 0xff;
                r += (pixel >>> 16) & 0xff;
                g += (pixel >>> 8) & 0xff;
                b += pixel & 0xff;
            }
            for (int y = 0; y < height; y++) {
                dst[y * width + x] = ((a / div) << 24) | ((r / div) << 16)
                        | ((g / div) << 8) | (b / div);
                int out = src[clamp(y - radius, 0, height - 1) * width + x];
                int in = src[clamp(y + radius + 1, 0, height - 1) * width + x];
                a += ((in >>> 24) & 0xff) - ((out >>> 24) & 0xff);
                r += ((in >>> 16) & 0xff) - ((out >>> 16) & 0xff);
                g += ((in >>> 8) & 0xff) - ((out >>> 8) & 0xff);
                b += (in & 0xff) - (out & 0xff);
            }
        }
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : Math.min(value, max);
    }

    private static final class BlurDrawable extends Drawable {
        private final Bitmap bitmap;
        private final int scrim;
        private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BlurDrawable(Bitmap bitmap, int scrim) {
            this.bitmap = bitmap;
            this.scrim = scrim;
        }

        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            canvas.drawBitmap(bitmap, null, bounds, bitmapPaint);
            scrimPaint.setColor(scrim);
            canvas.drawRect(bounds, scrimPaint);
        }

        @Override public void setAlpha(int alpha) {
        }

        @Override public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }
}
