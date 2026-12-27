package com.revo.livephoto6s.hook;

import android.app.Application;
import android.content.pm.PackageInfo;

import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * 模块入口。
 *
 * 作用域只有两个包：
 *   com.oplus.camera          —— 相机拍摄端（3s -> 6s）
 *   com.coloros.gallery3d     —— 相册「视频编辑 -> 导出为实况照片」（3s -> 6s）
 *
 * 设计原则：只替换「配置读取」的返回值，不碰编码器/媒体写入逻辑，
 * 关闭作用域即原样恢复。
 */
public final class PopHook {

    /** 由主模块在相机 / 相册进程里调用。 */
    public static void install(LoadPackageParam lp) {
        if (lp == null || lp.packageName == null) {
            return;
        }

        if (HookConfig.PKG_CAMERA.equals(lp.packageName)) {
            HookConfig.load();
            logVersion(lp, "camera");
            // fct_pop_camera 是相机「实况时长 + 刻度条」这一套 Hook 的总开关：
            //  - 安装时读得到且为 0：整套 CameraHooks 不安装，相机保持原厂行为；
            //  - 安装时还拿不到 Context：先装，CameraHooks 的每个回调都会实时读
            //    严格版 cameraEnabled()，读不到 1 时直接放行原结果，不会生效；
            //  - 安装时已开启：之后在驻留进程里关掉，回调实时读 0 立即直通；
            //    若安装时为 0（整套未装），再打开需要重启相机进程才会装。
            if (HookConfig.cameraEnabledForInstall()) {
                CameraHooks.install(lp.classLoader);
            } else {
                XLog.i("camera hooks disabled by fct_pop_camera=0 (enable after camera restart)");
            }
            // 大师模式调色盘入口是独立开关（fct_camera_palette_entry，默认关），
            // 不受 fct_pop_camera 影响；MasterPaletteHook 自己在回调里实时读开关。
            // 初始化失败只记日志，不能影响上面的旧相机逻辑。
            CameraHooks.installPalette(lp.classLoader);
            // 旧 POP 实验遗留配置的清理与功能开关无关，关掉相机功能也照常清一次。
            CameraHooks.cleanupPopArtifacts();
            return;
        }

        if (HookConfig.PKG_GALLERY.equals(lp.packageName)) {
            HookConfig.load();
            boolean livePhoto = HookConfig.galleryEnabledForInstall();
            boolean detailCard = HookConfig.galleryDetailCardEnabledForInstall();
            boolean detailBlur = HookConfig.galleryDetailBlurEnabledForInstall();
            if (!livePhoto && !detailCard && !detailBlur) {
                XLog.i("gallery hooks disabled by fct_pop_gallery=0, "
                        + "fct_gallery_detail_card=0 and fct_gallery_detail_blur=0 "
                        + "(enable after gallery restart)");
                return;
            }
            logVersion(lp, "gallery");
            GalleryHooks.install(lp.classLoader, lp.appInfo != null ? lp.appInfo.sourceDir : null);
        }
    }

    /** 只打日志，不做阻断：混淆名在同一个大版本内稳定，类不存在时各 Hook 点自己会跳过 */
    private static void logVersion(LoadPackageParam lp, String tag) {
        try {
            android.content.Context app = com.panl.hook.plugin.tuner.AppCtx.current();
            if (app == null) {
                return;
            }
            PackageInfo pi = app.getPackageManager().getPackageInfo(lp.packageName, 0);
            XLog.i(tag + " version " + pi.versionName + " (" + pi.getLongVersionCode() + ")");
        } catch (Throwable ignore) {
        }
    }
}
