package com.revo.livephoto6s.hook;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 相机进程里的悬浮小条：
 *   点一下 = 换滤镜（原图/Inst 胶片/CCD/流光/富士 NC）
 *   长按   = 开关"拍完自动套滤镜"
 * 拍照后由 FileObserver 监听 DCIM/Camera，把新出的 jpg 就地套 LUT。
 */
public final class PopOverlay {
    private static final String DIR = "/sdcard/DCIM/Camera";
    private static TextView sView;
    private static volatile android.app.Activity sActivity;

    static void onActivityResumed(android.app.Activity a) {
        sActivity = a;
        setVisible(true);
    }

    static void onActivityPaused() {
        setVisible(false);
        try {
            flushPending();
        } catch (Throwable ignore) {
        }
    }

    private static void setVisible(final boolean visible) {
        final TextView v = sView;
        if (v == null) {
            return;
        }
        v.post(new Runnable() {
            @Override
            public void run() {
                v.setVisibility(visible ? View.VISIBLE : View.GONE);
            }
        });
    }

    private static final java.util.List<android.view.ViewGroup> sCands = new java.util.ArrayList<>();

    private static void collect(android.view.View root) {
        if (!(root instanceof android.view.ViewGroup)) {
            return;
        }
        android.view.ViewGroup g = (android.view.ViewGroup) root;
        int n = g.getChildCount();
        if (n >= 4 && n <= 8) {
            int clickable = 0;
            for (int i = 0; i < n; i++) {
                if (g.getChildAt(i).isClickable()) {
                    clickable++;
                }
            }
            if (clickable >= 4) {
                sCands.add(g);
            }
        }
        for (int i = 0; i < n; i++) {
            collect(g.getChildAt(i));
        }
    }

    private static void dumpCandidates(android.view.View decor) {
        sCands.clear();
        collect(decor);
        StringBuilder sb = new StringBuilder("candidates=" + sCands.size());
        for (android.view.ViewGroup g : sCands) {
            int[] loc = new int[2];
            g.getLocationOnScreen(loc);
            sb.append("\n  ").append(g.getClass().getName())
                    .append(" n=").append(g.getChildCount())
                    .append(" at ").append(loc[0]).append(',').append(loc[1])
                    .append(" size ").append(g.getWidth()).append('x').append(g.getHeight());
        }
        XLog.i(sb.toString());
        try {
            java.io.FileWriter w = new java.io.FileWriter("/sdcard/pop_diag.txt", false);
            w.write(sb.toString());
            w.close();
        } catch (Throwable ignore) {
        }
    }

    /** 在界面里找滤镜胶囊那一行：底部、够宽、至少 4 个可点子 View */
    private static android.view.ViewGroup findChipRow(android.view.View root, int screenH) {
        if (!(root instanceof android.view.ViewGroup)) {
            return null;
        }
        android.view.ViewGroup g = (android.view.ViewGroup) root;
        int[] loc = new int[2];
        g.getLocationOnScreen(loc);
        boolean bottom = loc[1] > screenH * 0.62;
        boolean wide = g.getWidth() > root.getWidth() * 0.45;
        boolean grid5 = g.getClass().getName().contains("GridLayout") && g.getChildCount() >= 5;
        if (grid5 || (bottom && wide && g.getChildCount() >= 4)) {
            int clickable = 0;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (g.getChildAt(i).isClickable()) {
                    clickable++;
                }
            }
            if (clickable >= 4) {
                return g;
            }
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.ViewGroup r = findChipRow(g.getChildAt(i), screenH);
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    private static void dispatchChipTap(final int idx) {
        final android.app.Activity a = sActivity;
        if (a == null || idx < 0 || idx >= Lut.LABELS.length) {
            return;
        }
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    android.view.View decor = a.getWindow().getDecorView();
                    dumpCandidates(decor);
                    android.view.ViewGroup row = findChipRow(decor, decor.getHeight());
                    if (row == null) {
                        XLog.w("chip row not found");
                        return;
                    }
                    int pick = Math.min(Math.max(idx, 0), row.getChildCount() - 1);
                    android.view.View chip = row.getChildAt(pick);
                    XLog.i("chip row=" + row.getClass().getName() + " n=" + row.getChildCount()
                            + " pick=" + pick);
                    long now = android.os.SystemClock.uptimeMillis();
                    float cx = chip.getWidth() / 2f, cy = chip.getHeight() / 2f;
                    android.view.MotionEvent down = android.view.MotionEvent.obtain(
                            now, now, android.view.MotionEvent.ACTION_DOWN, cx, cy, 0);
                    android.view.MotionEvent up = android.view.MotionEvent.obtain(
                            now, now + 70, android.view.MotionEvent.ACTION_UP, cx, cy, 0);
                    down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    boolean r1 = chip.dispatchTouchEvent(down);
                    boolean r2 = chip.dispatchTouchEvent(up);
                    if (!r1 && !r2) {
                        chip.performClick();
                    }
                    down.recycle();
                    up.recycle();
                } catch (Throwable t) {
                    XLog.w("dispatchChipTap failed: " + t);
                }
            }
        });
    }
    private static int sIndex = 1;
    private static final AtomicBoolean sBusy = new AtomicBoolean(false);
    private static final AtomicBoolean sStarted = new AtomicBoolean(false);

    static void start(final Context ctx) {
        if (!sStarted.compareAndSet(false, true)) {
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    sAppCtx = ctx.getApplicationContext();
                    loadSaved();
                    addView(ctx);
                    startModeWatcher();
                    probeExisting();
                } catch (Throwable t) {
                    XLog.w("overlay add failed: " + t);
                }
                startContentWatcher(ctx);
                startWatcher(ctx);
            }
        });
    }

    private static void addView(final Context ctx) {
        final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) {
            return;
        }
        final TextView tv = new TextView(ctx);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(12f);
        tv.setPadding(28, 14, 28, 14);
        tv.setBackgroundColor(0xCC202020);
        tv.setText(label());
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sIndex = (sIndex + 1) % Lut.LABELS.length;
                tv.setText(label());
                save();
                if (sIndex > 0) {
                    dispatchChipTap(sIndex);   // 让相机预览同步切到同一个滤镜
                }
            }
        });
        tv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                autoOn = !autoOn;
                tv.setText(label());
                save();
                return true;
            }
        });

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = 24;
        lp.y = 420;
        wm.addView(tv, lp);
        sView = tv;
        XLog.i("overlay shown");
    }

    private static boolean autoOn = true;

    /** 启动时恢复上次选的滤镜与自动开关 */
    private static void loadSaved() {
        try {
            File f = new File(DIR_POP(), "lut_choice");
            if (!f.exists()) {
                return;
            }
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int n = in.read(b);
            in.close();
            String txt = new String(b, 0, Math.max(0, n)).trim();
            String[] parts = txt.split(",");
            if (parts.length >= 1) {
                int idx = Integer.parseInt(parts[0].trim());
                if (idx >= 0 && idx < Lut.LABELS.length) {
                    sIndex = idx;
                }
            }
            if (parts.length >= 2) {
                autoOn = "1".equals(parts[1].trim());
            }
            XLog.i("restored lut choice idx=" + sIndex + " auto=" + autoOn);
        } catch (Throwable t) {
            XLog.w("loadSaved failed: " + t);
        }
    }

    private static String label() {
        String base = Lut.LABELS[sIndex];
        return autoOn ? (base + " ▪ 自动") : base;
    }

    private static void save() {
        try {
            FileOutputStream fo = new FileOutputStream(new File(DIR_POP(), "lut_choice"));
            fo.write((sIndex + "," + (autoOn ? 1 : 0)).getBytes());
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    private static String DIR_POP() {
        return "/data/user/0/com.oplus.camera/files/pop_port";
    }

    /** 旋钮 probe：把最近若干张 DCIM 照片逐一解码，只记录亮度，不写文件 */
    private static void probeExisting() {
        if (new File(DIR_POP(), "probe").exists() == false) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File[] arr = new File(DIR).listFiles();
                    if (arr == null) {
                        return;
                    }
                    java.util.Arrays.sort(arr, new java.util.Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return Long.compare(b.lastModified(), a.lastModified());
                        }
                    });
                    int n = 0;
                    for (File f : arr) {
                        if (!f.getName().toLowerCase().endsWith(".jpg") || f.getName().startsWith(".")) {
                            continue;
                        }
                        android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
                        if (bm == null) {
                            XLog.i("probe " + f.getName() + " decode=NULL size=" + f.length());
                        } else {
                            int[] px = new int[bm.getWidth() * bm.getHeight()];
                            bm.getPixels(px, 0, bm.getWidth(), 0, 0, bm.getWidth(), bm.getHeight());
                            double s2 = 0;
                            for (int i = 0; i < px.length; i += 11) {
                                int c = px[i];
                                s2 += 0.299 * ((c >> 16) & 0xFF) + 0.587 * ((c >> 8) & 0xFF) + 0.114 * (c & 0xFF);
                            }
                            double m = s2 / Math.max(1, px.length / 11);
                            XLog.i(String.format("probe %s size=%.2fMB mean=%.1f %dx%d cs=%s",
                                    f.getName(), f.length() / 1048576.0, m, bm.getWidth(), bm.getHeight(),
                                    bm.getColorSpace() == null ? "-" : bm.getColorSpace().getName()));
                            bm.recycle();
                        }
                        if (++n >= 8) {
                            break;
                        }
                    }
                    XLog.i("probe done");
                } catch (Throwable t) {
                    XLog.w("probe failed: " + t);
                }
            }
        }).start();
    }

    /** POP 判定：看界面里有没有 RetroCamFilterUIContainer（gq.w），比请求猜测可靠 */
    private static boolean sPopCache;
    private static long sPopCacheAt;

    static boolean isPopUi() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sPopCacheAt < 1500) {
            return sPopCache;
        }
        boolean found = false;
        try {
            android.app.Activity a = sActivity;
            if (a != null) {
                found = hasRetroContainer(a.getWindow().getDecorView());
            }
        } catch (Throwable ignore) {
        }
        sPopCache = found;
        sPopCacheAt = now;
        return found;
    }

    private static boolean hasRetroContainer(android.view.View v) {
        if (v == null) {
            return false;
        }
        String cn = v.getClass().getName();
        if (cn.equals("gq.w") || cn.contains("RetroCamFilterUIContainer")) {
            return v.getVisibility() == android.view.View.VISIBLE && v.getWidth() > 0;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasRetroContainer(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 诊断：把整棵视图树写到文件，方便定位灵感图标 */
    private static void dumpTree(android.view.View v, int depth, StringBuilder sb) {
        if (v == null || depth > 20) {
            return;
        }
        try {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            sb.append(depth).append(' ')
                    .append(v.getClass().getName())
                    .append(" @").append(loc[0]).append(',').append(loc[1])
                    .append(' ').append(v.getWidth()).append('x').append(v.getHeight())
                    .append(" vis=").append(v.getVisibility());
            if (v instanceof android.widget.TextView) {
                CharSequence t = ((android.widget.TextView) v).getText();
                if (t != null && t.length() > 0) {
                    sb.append(" text=").append(t);
                }
            }
            if (v.getContentDescription() != null) {
                sb.append(" desc=").append(v.getContentDescription());
            }
            sb.append('\n');
        } catch (Throwable ignore) {
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                dumpTree(g.getChildAt(i), depth + 1, sb);
            }
        }
    }

    static void dumpHintViews() {
        try {
            android.app.Activity a = sActivity;
            StringBuilder sb = new StringBuilder();
            sb.append("activity=").append(a).append('\n');
            if (a != null) {
                dumpTree(a.getWindow().getDecorView(), 0, sb);
            }
            java.io.FileOutputStream fo = new java.io.FileOutputStream(
                    new File(DIR_POP(), "views.txt"));
            fo.write(sb.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Throwable t) {
            XLog.w("dumpHintViews failed: " + t);
        }
    }

    /** POP 下把「辅助构图」按钮往里挪，避免压在预览边框上 */
    private static android.view.View findAICompose(android.view.View v, int depth) {
        if (v == null || depth > 32) {
            return null;
        }
        String cn = v.getClass().getName();
        if (cn.contains("AIComposition") || (v.getContentDescription() != null
                && v.getContentDescription().toString().contains("辅助构图"))) {
            return v;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.View r = findAICompose(g.getChildAt(i), depth + 1);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private static long sPopSeenAt;

    /** POP 预览右下角那个圆钮（柔光/滤镜效果键），作为对齐锚点 */
    private static android.view.View findAnchor() {
        try {
            android.app.Activity a = sActivity;
            if (a == null) {
                return null;
            }
            java.util.List<android.view.View> all = new java.util.ArrayList<>();
            collectViews(a.getWindow().getDecorView(), 0, all);
            for (android.view.View v : all) {
                if (v.getVisibility() != 0 || v.getWidth() < 60) {
                    continue;
                }
                String cn = v.getClass().getName();
                CharSequence desc = v.getContentDescription();
                boolean isMenuRight = cn.endsWith("MenuRightButton");
                boolean isSoft = desc != null && (desc.toString().contains("柔光")
                        || desc.toString().contains("滤镜已关闭"));
                if (isMenuRight && isSoft) {
                    return v;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static android.view.View findAlbum() {
        try {
            android.app.Activity a = sActivity;
            if (a == null) {
                return null;
            }
            android.view.View root = a.getWindow().getDecorView();
            java.util.List<android.view.View> all = new java.util.ArrayList<>();
            collectViews(root, 0, all);
            android.view.View best = null;
            for (android.view.View v : all) {
                String cn = v.getClass().getName();
                if (cn.contains("Thumbnail") || cn.contains("Album") || cn.contains("Gallery")) {
                    if (v.getWidth() > 40 && v.getWidth() < 260 && v.getVisibility() == 0) {
                        best = v;
                    }
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void collectViews(android.view.View v, int depth, java.util.List<android.view.View> out) {
        if (v == null || depth > 32) {
            return;
        }
        out.add(v);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectViews(g.getChildAt(i), depth + 1, out);
            }
        }
    }

    private static void nudgeAICompose(boolean retro) {
        try {
            long now = android.os.SystemClock.elapsedRealtime();
            if (retro) {
                sPopSeenAt = now;
            }
            // POP 判定会抖，用"3 秒内进过 POP"做迟滞，避免按钮在两个位置之间跳
            boolean inPop = sPopSeenAt > 0 && now - sPopSeenAt < 5000;
            android.app.Activity a = sActivity;
            if (a == null) {
                return;
            }
            android.view.View v = findAICompose(a.getWindow().getDecorView(), 0);
            if (v == null) {
                return;
            }
            float density = a.getResources().getDisplayMetrics().density;
            // 目标：贴在预览右下角那个圆钮（柔光/滤镜键）的正上方、左右居中
            float tx = 0f;
            float ty = 0f;
            if (inPop) {
                android.view.View anchor = findAnchor();
                if (anchor != null) {
                    int[] pa = new int[2];
                    int[] pb = new int[2];
                    anchor.getLocationOnScreen(pa);
                    v.getLocationOnScreen(pb);
                    float anchorCx = pa[0] + anchor.getWidth() / 2f;
                    float btnCx = pb[0] + v.getWidth() / 2f - v.getTranslationX();
                    tx = anchorCx - btnCx;
                    float anchorTop = pa[1];
                    float btnTopNoShift = pb[1] - v.getTranslationY();
                    ty = (anchorTop - 10f * density - v.getHeight()) - btnTopNoShift;
                } else {
                    ty = -60f * density;
                }
            }
            final float ftx = tx, fty = ty;
            if (v.getTag(0x7f0f0001) == null) {
                v.setTag(0x7f0f0001, Boolean.TRUE);
                v.getViewTreeObserver().addOnPreDrawListener(
                        new android.view.ViewTreeObserver.OnPreDrawListener() {
                            @Override
                            public boolean onPreDraw() {
                                try {
                                    v.setTranslationX(ftx);
                                    v.setTranslationY(fty);
                                } catch (Throwable ignore) {
                                }
                                return true;
                            }
                        });
            }
            v.setTranslationX(tx);
            v.setTranslationY(ty);
            try {
                java.io.FileOutputStream fo = new java.io.FileOutputStream(
                        new File(DIR_POP(), "nudge.txt"));
                fo.write((inPop + " tx=" + tx + " ty=" + ty + " v=" + v.getWidth() + "x" + v.getHeight())
                        .getBytes("UTF-8"));
                fo.close();
            } catch (Throwable ignore) {
            }
        } catch (Throwable ignore) {
        }
    }

    /** 每秒看看当前是不是 POP 模式，不是就把悬浮条藏起来 */
    private static void startModeWatcher() {
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean retro = isPopUi() || CameraHooks.inRetroMode();
                    nudgeAICompose(retro);
                    if (new File(DIR_POP(), "hint_dump").exists()) {
                        dumpHintViews();
                    }
                    if (sView != null && sActivity != null && !sActivity.hasWindowFocus()) {
                        sView.setVisibility(View.GONE);
                    } else {
                        setVisible(retro);
                    }
                } catch (Throwable ignore) {
                }
                h.postDelayed(this, 1200);
            }
        }, 1200);
    }

    private static void startContentWatcher(final Context ctx) {
        try {
            android.database.ContentObserver co = new android.database.ContentObserver(
                    new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean self, android.net.Uri uri) {
                    if (!autoOn) {
                        return;
                    }
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            processNewest(ctx);
                        }
                    }).start();
                }
            };
            ctx.getContentResolver().registerContentObserver(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, co);
            XLog.i("media observer started");
        } catch (Throwable t) {
            XLog.w("media observer failed: " + t);
        }
    }

    private static long sLastId = -1;
    private static volatile File sPending;
    private static volatile boolean sPendingRetro;
    private static volatile android.content.Context sAppCtx;

    /**
     * 相机把当前滤镜写在 APS 日志里（filter_type, polaroid_sdr.mslut,RETRO_FILTER_SOFT）。
     * SDK 钩子钩不上，但 READ_LOGS + logcat 能读到最近一次取值，用它跟应用内胶囊对齐。
     */
    private static int detectFromLogcat() {
        java.io.BufferedReader br = null;
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "600"});
            br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line;
            String last = null;
            while ((line = br.readLine()) != null) {
                int from = 0;
                while (true) {
                    int i = line.indexOf("filter_type, ", from);
                    if (i < 0) {
                        break;
                    }
                    from = i + 12;
                    // 排除 star_light_filter_type 之类的干扰：前一个字符必须是 '[' 或 ','
                    if (i > 0) {
                        char prev = line.charAt(i - 1);
                        if (prev != '[' && prev != ',') {
                            continue;
                        }
                    }
                    int end = line.indexOf(',', i + 12);
                    if (end < 0) {
                        continue;
                    }
                    String v = line.substring(i + 12, end).trim();
                    if (!v.isEmpty()) {
                        last = v;
                    }
                }
            }
            if (last == null) {
                return -1;
            }
            if (new File(DIR_POP(), "watch_debug").exists()) {
                XLog.i("logcat filter_type=" + last);
            }
            String v = last.toLowerCase();
            if (v.contains("polaroid")) {
                return 1;
            }
            if (v.contains("ccd_")) {
                return 2;
            }
            if (v.contains("glow")) {
                return 3;
            }
            if (v.contains("fuji")) {
                return 4;
            }
            return -1;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    private static void processNewest(Context ctx) {
        if (!sBusy.compareAndSet(false, true)) {
            return;
        }
        try {
            android.database.Cursor c = ctx.getContentResolver().query(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{android.provider.MediaStore.Images.Media._ID,
                            android.provider.MediaStore.Images.Media.DATA},
                    null, null,
                    android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC");
            if (c == null) {
                return;
            }
            String path = null;
            long id = -1;
            if (c.moveToFirst()) {
                id = c.getLong(0);
                path = c.getString(1);
            }
            c.close();
            if (path == null || id == sLastId || !path.contains("/DCIM/Camera/")) {
                return;
            }
            sLastId = id;
            final File f = new File(path);
            if (!f.exists() || f.length() < 200_000) {
                return;
            }
            if (new File(DIR_POP(), "watch_debug").exists()) {
                XLog.i("new photo: " + path + " " + f.length());
            }
            // 过渡图可能已经带了 MotionPhoto 的 XMP 但还没写视频，这里不做判断，
            // 等文件稳定后在 doProcess 里再看一次
            sPending = f;
            sPendingRetro = CameraHooks.inRetroMode() || isPopUi();
            XLog.i("queued for processing: " + f.getName() + " pop=" + sPendingRetro);
            // 立刻起线程（内部会等文件稳定），不必等用户离开相机
            new Thread(new Runnable() {
                @Override
                public void run() {
                    doProcess(f);
                    if (sPending == f) {
                        sPending = null;
                    }
                }
            }).start();
            return;
        } catch (Throwable t) {
            XLog.w("processNewest failed: " + t);
        } finally {
            sBusy.set(false);
        }
    }

    /** 相机离开前台后再处理，避免重写文件时相机还在读它 */
    private static void flushPending() {
        final File f = sPending;
        if (f == null || !autoOn) {
            return;
        }
        sPending = null;
        new Thread(new Runnable() {
            @Override
            public void run() {
                doProcess(f);
            }
        }).start();
    }

    private static void doProcess(File f) {
        android.content.Context ctx = sAppCtx;
        if (ctx == null || !f.exists()) {
            return;
        }
        if (!sPendingRetro) {
            XLog.i("captured outside POP, skip: " + f.getName());
            return;
        }
        try {
            if (!sBusy.compareAndSet(false, true)) {
                return;
            }
            // 相机先落一张小的过渡图（约 1.4MB），十几秒后才用最终图（约 3MB）覆盖，
            // 所以必须等大小连续 5 秒不变再动手，否则会处理到过渡图（偏暗）。
            long last = -1;
            int stable = 0;
            long startAt = System.currentTimeMillis();
            for (int i = 0; i < 90; i++) {
                long now = f.length();
                boolean oldEnough = System.currentTimeMillis() - startAt > 14000;
                if (now == last && now > 200_000) {
                    if (++stable >= 5 && oldEnough) {
                        break;      // 大小稳定 5 秒、且已经等了 14 秒，认定是最终文件
                    }
                } else {
                    stable = 0;
                    last = now;
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignore) {
                }
            }
            XLog.i("source stable at " + f.length() + " bytes");
            boolean motion = Lut.isMotionPhoto(f);
            int idx = sIndex;
            int fromApp = -1;
            if (fromApp > 0) {
                idx = fromApp;
                if (idx != sIndex) {
                    final int ni = idx;
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        @Override
                        public void run() {
                            sIndex = ni;
                            if (sView != null) {
                                sView.setText(label());
                            }
                        }
                    });
                }
            }
            File lutDir = new File(DIR_POP(), "lut");
            byte[] baseLut = null;   // 基色改由灰世界 AWB 完成，不再叠固定暖调 LUT
            boolean fisheye = idx == Lut.LABELS.length - 1;
            File lutFile = (idx > 0 && !fisheye) ? new File(lutDir, Lut.FILES[idx]) : null;
            byte[] lut = lutFile == null ? null : Lut.readLut(lutFile);
            if (baseLut == null && lut == null && !fisheye) {
                XLog.w("no lut available");
                return;
            }
            XLog.i("using base=" + (baseLut != null) + " film=" + (lutFile == null ? "-" : lutFile.getName())
                    + " idx=" + idx + " srcLen=" + f.length() + " motion=" + motion);
            if (motion) {
                Lut.applyToMotionPhoto(f, lut, lut == null ? 0 : Lut.sizeOfData(lut), 0.35f, ctx, fisheye);
                return;
            }
            if (fisheye) {
                Lut.applyToFile(f, false, baseLut, null, 0, 1.0f, ctx, true);
            } else {
                Lut.applyToFile(f, baseLut, lut, lut == null ? 0 : Lut.sizeOfData(lut), 0.35f, ctx);
            }
        } catch (Throwable t) {
            XLog.w("doProcess failed: " + t);
        } finally {
            sBusy.set(false);
        }
    }

    private static void startWatcher(final Context ctx) {
        try {
            final File lutDir = new File(DIR_POP(), "lut");
            FileObserver fo = new FileObserver(DIR,
                    FileObserver.CREATE | FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
                @Override
                public void onEvent(int event, String path) {
                    if (path == null || path.startsWith(".") || !path.toLowerCase().endsWith(".jpg")) {
                        return;
                    }
                    if (new File(DIR_POP(), "watch_debug").exists()) {
                        XLog.i("watch event=" + Integer.toHexString(event) + " " + path);
                    }
                    if (event == FileObserver.CREATE) {
                        return; // 等 rename/close 再处理，避免读到半截文件
                    }
                    if (!autoOn || sIndex <= 0 || sBusy.get()) {
                        return;
                    }
                    final File f = new File(DIR, path);
                    if (!f.exists() || f.length() < 100_000) {
                        return;
                    }
                    if (!sBusy.compareAndSet(false, true)) {
                        return;
                    }
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                // 等相机把文件写完
                                long last = -1;
                                for (int i = 0; i < 40 && f.length() != last; i++) {
                                    last = f.length();
                                    try {
                                        Thread.sleep(120);
                                    } catch (InterruptedException ignore) {
                                    }
                                }
                                File lutFile = new File(lutDir, Lut.FILES[sIndex]);
                                byte[] lut = Lut.readLut(lutFile);
                                if (lut == null) {
                                    XLog.w("lut missing: " + lutFile);
                                    return;
                                }
                                Lut.applyToFile(f, lut, Lut.sizeOfData(lut), 1.0f, ctx);
                            } finally {
                                sBusy.set(false);
                            }
                        }
                    }).start();
                }
            };
            fo.startWatching();
            XLog.i("dcim watcher started");
        } catch (Throwable t) {
            XLog.w("watcher failed: " + t);
        }
    }

    private PopOverlay() {
    }
}
