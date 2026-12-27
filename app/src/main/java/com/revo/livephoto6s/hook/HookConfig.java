package com.revo.livephoto6s.hook;


/**
 * 运行期配置。
 *
 * UI 写 SharedPreferences（模块进程），Hook 在目标进程用 XSharedPreferences 读同一份文件；
 * 模块清单里声明了 {@code xposedsharedprefs=true}，LSPosed 会把这份 prefs 放开读权限。
 *
 * 开关缺失或读到 0 时一律视为关闭。运行期回调用的 cameraEnabled()/galleryEnabled() 是严格版：
 * 拿不到 Context、读取异常或解析不到值一律返回 false（fail-closed），只有当场成功读到 1 才生效。
 * 安装期专用的 cameraEnabledForInstall()/galleryEnabledForInstall() 仅在还没有 Context 时返回 true，
 * 目的是先把回调挂上（之后每个回调仍走严格版）；有 Context 但读取异常时返回 false。
 * 两个功能开关（camera / gallery）在回调里实时读 Settings.Global，不依赖安装期缓存：
 * 设置页把 1 改成 0 后，已经驻留的目标进程下一次回调就会放行原逻辑。
 */
public final class HookConfig {

    public static final String PKG_CAMERA = "com.oplus.camera";
    public static final String PKG_GALLERY = "com.coloros.gallery3d";

    /** UI 与 Hook 共用的 prefs 文件名 */
    public static final String PREFS = "livephoto6s_prefs";

    public static final String KEY_CAMERA = "fct_pop_camera";
    public static final String KEY_GALLERY = "fct_pop_gallery";
    public static final String KEY_SECONDS = "target_seconds";
    /** 相机内滑杆写入的精确时长（毫秒，3000..6000） */
    public static final String KEY_MS = "fct_pop_ms";
    /** 相册导出实况的秒数（3..60，和相机分开） */
    public static final String KEY_GALLERY_SEC = "fct_gallery_sec";
    /** 相册详情页强制圆角卡片样式（独立开关，不依赖实况照片总开关） */
    public static final String KEY_GALLERY_DETAIL_CARD = "fct_gallery_detail_card";
    /** 相册详情页使用模糊照片背景（独立开关） */
    public static final String KEY_GALLERY_DETAIL_BLUR = "fct_gallery_detail_blur";
    /** 相册详情模糊背景的模糊度（0..100） */
    public static final String KEY_GALLERY_DETAIL_BLUR_LEVEL = "fct_gallery_detail_blur_level";
    /** 相册详情模糊背景的透明度（0..100，越高越透出模糊照片） */
    public static final String KEY_GALLERY_DETAIL_BLUR_TRANSPARENCY =
            "fct_gallery_detail_blur_transparency";
    public static final int DEFAULT_GALLERY_DETAIL_BLUR_LEVEL = 80;
    public static final int DEFAULT_GALLERY_DETAIL_BLUR_TRANSPARENCY = 20;
    /** 模块 UI 每次改设置都刷新，用来判断相机本地缓存是否过期 */
    public static final String KEY_REV = "fct_pop_rev";

    public static final int DEFAULT_SECONDS = 6;
    public static final int MIN_MS = 500;
    public static final int MAX_MS = 30000;

    private static volatile boolean sLoaded = false;
    /** 初始 false，只有成功读到设置值才更新；读取失败绝不沿用上一次的 true。 */
    private static volatile boolean sCamera = false;
    private static volatile boolean sGallery = false;
    private static volatile int sSeconds = DEFAULT_SECONDS;
    private static volatile long sTargetMs = DEFAULT_SECONDS * 1000L;
    private static volatile int sGallerySec = 60;
    private static volatile long sConfigRev = 0L;

    /* ==================== 相机键 ==================== */

    /**
     * 四个 max 键的公共后缀（单位毫秒）：
     *   com.oplus.camera.livephoto.video.max.duration
     *   com.oplus.camera.highpixel.livephoto.video.max.duration
     *   com.oplus.camera.lowmemory.livephoto.video.max.duration
     *   com.oplus.camera.6g.livephoto.video.max.duration
     *
     * 必须后缀匹配：测试机上真正生效的往往是 lowmemory 变体
     * （y3() 里 only.before.shutter 默认 true）。
     */
    public static final String CAM_MAX_SUFFIX = ".livephoto.video.max.duration";
    public static final String CAM_PROP_MAX = "persist.camera.livephoto.durationMax";

    /* ==================== 相册键 ==================== */

    public static final String GAL_FLAG_DYNAMIC = "feature_is_support_olive_export_dynamic_duration";
    public static final String GAL_MAX_SEC = "video_editor_olive_save_max_duration";
    /** ColorOS 相册用来在旧的对话框详情与新的页内详情面板之间切换的配置键。 */
    public static final String GAL_DETAIL_FLAG = "feature_is_enable_photo_detail_page";
    /** 相册导出实况的时长上限（秒）：跟相机分开，上限 60 */
    public static final int GAL_MIN_SEC = 3;
    public static final int GAL_MAX_SEC_VALUE = 60;

    public static void load() {
        if (sLoaded) {
            return;
        }
        synchronized (HookConfig.class) {
            if (sLoaded) {
                return;
            }
            try {
                android.content.Context ctx = currentContext();
                android.content.ContentResolver cr = ctx != null ? ctx.getContentResolver() : null;
                if (cr == null) {
                    // 进程刚起来时还没有 Application，等下一次访问再读
                    return;
                }
                if (cr != null) {
                    sCamera = android.provider.Settings.Global.getInt(cr, KEY_CAMERA, 0) != 0;
                    sGallery = android.provider.Settings.Global.getInt(cr, KEY_GALLERY, 0) != 0;
                    int ms = android.provider.Settings.Global.getInt(cr, KEY_MS, DEFAULT_SECONDS * 1000);
                    sTargetMs = (ms >= MIN_MS && ms <= MAX_MS) ? ms : DEFAULT_SECONDS * 1000L;
                    sSeconds = clampSeconds(Math.round(sTargetMs / 1000f));
                    int gs = android.provider.Settings.Global.getInt(cr, KEY_GALLERY_SEC, 60);
                    sGallerySec = Math.max(GAL_MIN_SEC, Math.min(GAL_MAX_SEC_VALUE, gs));
                    sConfigRev = android.provider.Settings.Global.getLong(cr, KEY_REV, 0L);
                }
                XLog.i("config: camera=" + sCamera + " gallery=" + sGallery + " ms=" + sTargetMs);
            } catch (Throwable t) {
                XLog.w("config read failed, use defaults: " + t);
            }
            sLoaded = true;
        }
    }

    /** 拿到 Application 之后强制重读一次（安装时还没有 context，读到的是默认值）。 */
    public static synchronized void reload() {
        sLoaded = false;
        load();
    }

    public static boolean cameraEnabled() {
        Integer direct = readNow(KEY_CAMERA, 0);
        if (direct == null) return false;   // 读不到/异常：严格关闭，不放行改写
        sCamera = direct != 0;
        return sCamera;
    }

    public static boolean galleryEnabled() {
        Integer direct = readNow(KEY_GALLERY, 0);
        if (direct == null) return false;
        sGallery = direct != 0;
        return sGallery;
    }

    /** 相册详情圆角卡片：每次回调现场读取，关闭时立即放行原生配置。 */
    public static boolean galleryDetailCardEnabled() {
        Integer direct = readNow(KEY_GALLERY_DETAIL_CARD, 0);
        return direct != null && direct != 0;
    }

    /** 相册详情模糊背景：现场读取，关闭时放行原生纯色背景。 */
    public static boolean galleryDetailBlurEnabled() {
        Integer direct = readNow(KEY_GALLERY_DETAIL_BLUR, 0);
        return direct != null && direct != 0;
    }

    /** 相册详情模糊度：0..100，读不到时回退到安全的默认强度。 */
    public static int galleryDetailBlurLevel() {
        Integer direct = readNow(KEY_GALLERY_DETAIL_BLUR_LEVEL,
                DEFAULT_GALLERY_DETAIL_BLUR_LEVEL);
        int value = direct == null ? DEFAULT_GALLERY_DETAIL_BLUR_LEVEL : direct;
        return Math.max(0, Math.min(100, value));
    }

    /** 相册详情模糊背景透明度：0..100，数值越高越透出模糊照片。 */
    public static int galleryDetailBlurTransparency() {
        Integer direct = readNow(KEY_GALLERY_DETAIL_BLUR_TRANSPARENCY,
                DEFAULT_GALLERY_DETAIL_BLUR_TRANSPARENCY);
        int value = direct == null ? DEFAULT_GALLERY_DETAIL_BLUR_TRANSPARENCY : direct;
        return Math.max(0, Math.min(100, value));
    }

    /**
     * 仅安装期使用（PopHook / CameraHooks.install）：拿不到 Context（Application 还没建好）时
     * 返回 true，先允许把回调挂上；运行期严格版读不到真实的 1 仍会直通原结果。
     * 已有 Context 时按真实设置判断；读取异常则返回 false，不靠猜。
     */
    public static boolean cameraEnabledForInstall() {
        android.content.Context ctx = currentContext();
        if (ctx == null) return true;
        try {
            sCamera = android.provider.Settings.Global.getInt(
                    ctx.getContentResolver(), KEY_CAMERA, 0) != 0;
            return sCamera;
        } catch (Throwable t) {
            XLog.w("camera install gate read failed, skip install: " + t);
            return false;
        }
    }

    /** 相册版安装期宽松判定，规则同 cameraEnabledForInstall()。 */
    public static boolean galleryEnabledForInstall() {
        android.content.Context ctx = currentContext();
        if (ctx == null) return true;
        try {
            sGallery = android.provider.Settings.Global.getInt(
                    ctx.getContentResolver(), KEY_GALLERY, 0) != 0;
            return sGallery;
        } catch (Throwable t) {
            XLog.w("gallery install gate read failed, skip install: " + t);
            return false;
        }
    }

    /** 相册详情开关的安装期判定；拿不到 Context 时先挂回调，运行期仍严格读取。 */
    public static boolean galleryDetailCardEnabledForInstall() {
        android.content.Context ctx = currentContext();
        if (ctx == null) return true;
        try {
            return android.provider.Settings.Global.getInt(
                    ctx.getContentResolver(), KEY_GALLERY_DETAIL_CARD, 0) != 0;
        } catch (Throwable t) {
            XLog.w("gallery detail install gate read failed, skip install: " + t);
            return false;
        }
    }

    /** 相册详情模糊背景安装期判定，规则同其它相册独立开关。 */
    public static boolean galleryDetailBlurEnabledForInstall() {
        android.content.Context ctx = currentContext();
        if (ctx == null) return true;
        try {
            return android.provider.Settings.Global.getInt(
                    ctx.getContentResolver(), KEY_GALLERY_DETAIL_BLUR, 0) != 0;
        } catch (Throwable t) {
            XLog.w("gallery detail blur install gate read failed, skip install: " + t);
            return false;
        }
    }

    public static int seconds() {
        load();
        return clampSeconds(Math.round(sTargetMs / 1000f));
    }

    public static long targetMs() {
        load();
        return sTargetMs;
    }

    private static volatile boolean sLoggedGallerySec = false;

    /**
     * 当前进程可用的 Context。相册/相机进程里安装时 AppCtx 可能还没挂上
     * （只给 SystemUI 挂了 attach 钩子），退一步直接问 ActivityThread。
     */
    private static android.content.Context currentContext() {
        try {
            android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
            if (ctx != null) return ctx;
        } catch (Throwable ignore) {
        }
        try {
            Object app = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (app instanceof android.content.Context) return (android.content.Context) app;
        } catch (Throwable ignore) {
        }
        return null;
    }

    /**
     * 现场读一个 Global 整数（不等安装期缓存）。拿不到 Context / 读失败返回 null：
     * 严格开关判定拿到 null 一律 false（fail-closed）；只有 gallerySeconds 才回落到默认 60。
     * 开关读它，所以驻留进程里改设置下一次回调即生效。
     */
    private static Integer readNow(String key, int def) {
        try {
            android.content.Context ctx = currentContext();
            if (ctx == null) return null;
            return android.provider.Settings.Global.getInt(ctx.getContentResolver(), key, def);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 相册侧导出的秒数（3..60） */
    public static int gallerySeconds() {
        load();
        int value = sLoaded ? sGallerySec : 60;
        Integer direct = null;
        if (!sLoaded) {
            direct = readNow(KEY_GALLERY_SEC, 60);
            if (direct != null) {
                value = Math.max(GAL_MIN_SEC, Math.min(GAL_MAX_SEC_VALUE, direct));
            }
        }
        // 只在真正拿到值时打一次（进程刚起来时没有 context，读到的是默认值，不该当结论）
        if (!sLoggedGallerySec && (sLoaded || direct != null)) {
            sLoggedGallerySec = true;
            XLog.i("gallery seconds=" + value + (sLoaded ? " (cache)" : " (direct)"));
        }
        return value;
    }

    /** 相册侧用的上限（毫秒），与相机拍摄互不影响 */
    public static long galleryTargetMs() {
        return gallerySeconds() * 1000L;
    }

    public static long configRev() {
        load();
        return sConfigRev;
    }

    /** 相机内滑杆实时改的时长，立刻对下一次拍摄生效 */
    public static void setRuntimeMs(long ms) {
        sTargetMs = Math.max(MIN_MS, Math.min(MAX_MS, ms));
    }

    private static int clampSeconds(int s) {
        return s < 1 ? 1 : (s > 30 ? 30 : s);
    }

    public static boolean isCameraMaxKey(String key) {
        return key != null
                && key.length() > CAM_MAX_SUFFIX.length()
                && key.startsWith("com.oplus.camera")
                && key.endsWith(CAM_MAX_SUFFIX);
    }

    private HookConfig() {
    }
}
