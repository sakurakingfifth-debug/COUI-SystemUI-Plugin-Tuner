package com.panl.hook.plugin.tuner;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 模块自己的日志。LSPosed 的 modules 日志会被轮转/截断，
 * 调试钩子时机问题时完全不可靠，所以关键路径直接写文件。
 * 位置：/data/data/com.panl.hook.plugin.tuner/files/fct.log（root 可读）
 */
public final class FctLog {

    private static final Object LOCK = new Object();
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private FctLog() {
    }

    public static void log(String msg) {
        // logcat 永远可读，先用它保底
        try {
            android.util.Log.i("FCT", msg);
        } catch (Throwable ignore) {
        }
        synchronized (LOCK) {
            try {
                android.content.Context ctx = AppCtx.current();
                if (ctx == null) {
                    return;
                }
                File f = new File(ctx.getFilesDir(), "fct.log");
                if (f.length() > 512 * 1024) {
                    f.delete();
                }
                FileWriter w = new FileWriter(f, true);
                w.write(FMT.format(new Date()) + " " + msg + "\n");
                w.close();
            } catch (Throwable ignore) {
            }
        }
    }
}
