package com.panl.hook.plugin.tuner;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.panl.hook.plugin.tuner.panorama.DensityKeeper;

/** 开机后把用户改过的最小宽度写回去（系统会在开机时把它清掉）。 */
public class BootRestoreReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // 开机后立刻 + 1s + 5s 各补一次：
        // 系统清空 display_density_forced 的时机不固定，多打几次总能接住。
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            long[] delays = {0L, 1000L, 5000L};
            for (long d : delays) {
                if (d > 0) {
                    try {
                        Thread.sleep(d);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                try {
                    DensityKeeper.apply(app);
                } catch (Throwable ignored) {
                }
            }
            // 只在用户曾手动开启过对应增强时恢复系统属性；未触碰过的项保持系统原值。
            try {
                com.panl.hook.plugin.tuner.feature.FeatureProperties.restore(app);
            } catch (Throwable ignored) {
            }
            // 若这次启动时已有 root（或稍早的 root 恢复已把 su 带上），同步 service.d 恢复脚本。
            try {
                boolean watchBridge = android.provider.Settings.Global.getInt(
                        app.getContentResolver(), Const.K_DEVICE_SPACE_WATCH_BRIDGE, 0) != 0;
                WatchRecoveryScript.INSTANCE.sync(app, watchBridge);
            } catch (Throwable ignored) {
            }
        }, "fct-boot-restore").start();
    }
}
