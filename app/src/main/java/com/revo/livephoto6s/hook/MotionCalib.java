package com.revo.livephoto6s.hook;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;

/**
 * 用实况照片里那段「已经带了相机滤镜」的视频，反推这一张照片的调色：
 * 取视频帧（低分辨率但有滤镜）+ 同一张静态图（无滤镜），拟合 17³ LUT，再套回全分辨率静态图。
 */
final class MotionCalib {

    static final int SIZE = 17;

    /** 从容器里切出视频段写到临时文件，返回文件；失败返回 null */
    static File extractVideo(File src, int videoStart, File cacheDir) {
        try {
            byte[] buf = new byte[1024 * 1024];
            RandomAccessFile in = new RandomAccessFile(src, "r");
            in.seek(videoStart);
            File out = new File(cacheDir, "motion_" + System.currentTimeMillis() + ".mp4");
            FileOutputStream fo = new FileOutputStream(out);
            int n;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
            }
            fo.close();
            in.close();
            XLog.i("extractVideo: " + out.length() + " bytes, srcLen=" + src.length()
                    + " from=" + videoStart);
            return out;
        } catch (Throwable t) {
            XLog.w("extractVideo failed: " + t);
            return null;
        }
    }

    static Bitmap firstFrame(File video, long timeUs) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        java.io.FileInputStream fis = null;
        try {
            // 用 fd 而不是路径：缓存目录是应用私有的，mediaserver 读不到会 EINVAL
            fis = new java.io.FileInputStream(video);
            r.setDataSource(fis.getFD());
            Bitmap b = r.getFrameAtTime(timeUs > 0 ? timeUs : 0,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) {
                b = r.getFrameAtTime(0);
            }
            return b;
        } catch (Throwable t) {
            XLog.w("firstFrame failed: " + t);
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignore) {
            }
            if (fis != null) {
                try {
                    fis.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /**
     * 拟合 LUT：src（静态图缩放到视频尺寸）→ dst（视频帧）
     * 返回 SIZE³×3 的字节数组，供 nativeApply 用
     */
    static byte[] fit(Bitmap src, Bitmap dst) {
        int w = Math.min(src.getWidth(), dst.getWidth());
        int h = Math.min(src.getHeight(), dst.getHeight());
        Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
        Bitmap d = Bitmap.createScaledBitmap(dst, w, h, true);
        int[] sp = new int[w * h];
        int[] dp = new int[w * h];
        s.getPixels(sp, 0, w, 0, 0, w, h);
        d.getPixels(dp, 0, w, 0, 0, w, h);
        if (s != src) s.recycle();
        if (d != dst) d.recycle();

        int n = SIZE;
        double[][][][] acc = new double[n][n][n][];
        int[][][] cnt = new int[n][n][n];
        int S = n - 1;

        for (int i = 0; i < sp.length; i++) {
            int a = sp[i], b = dp[i];
            int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
            int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
            // 跳过纯黑/过曝
            if (ar + ag + ab < 20 || Math.min(br, Math.min(bg, bb)) > 250) {
                continue;
            }
            int ri = Math.round(ar * S / 255f);
            int gi = Math.round(ag * S / 255f);
            int bi = Math.round(ab * S / 255f);
            if (acc[ri][gi][bi] == null) {
                acc[ri][gi][bi] = new double[3];
            }
            acc[ri][gi][bi][0] += br;
            acc[ri][gi][bi][1] += bg;
            acc[ri][gi][bi][2] += bb;
            cnt[ri][gi][bi]++;
        }

        // 归一 + 空位用邻域迭代填充
        for (int pass = 0; pass < 8; pass++) {
            for (int r = 0; r < n; r++) {
                for (int g = 0; g < n; g++) {
                    for (int b = 0; b < n; b++) {
                        if (cnt[r][g][b] > 0) {
                            if (acc[r][g][b] == null) continue;
                            acc[r][g][b][0] /= cnt[r][g][b];
                            acc[r][g][b][1] /= cnt[r][g][b];
                            acc[r][g][b][2] /= cnt[r][g][b];
                            cnt[r][g][b] = -1;    // 标记已归一
                            continue;
                        }
                        if (cnt[r][g][b] == -1) continue;
                        double[] sum = null;
                        int k = 0;
                        for (int dr = -1; dr <= 1; dr++) {
                            for (int dg = -1; dg <= 1; dg++) {
                                for (int db = -1; db <= 1; db++) {
                                    int rr = r + dr, gg = g + dg, bb2 = b + db;
                                    if (rr < 0 || gg < 0 || bb2 < 0 || rr >= n || gg >= n || bb2 >= n) continue;
                                    if (cnt[rr][gg][bb2] != -1 || acc[rr][gg][bb2] == null) continue;
                                    if (sum == null) sum = new double[3];
                                    sum[0] += acc[rr][gg][bb2][0];
                                    sum[1] += acc[rr][gg][bb2][1];
                                    sum[2] += acc[rr][gg][bb2][2];
                                    k++;
                                }
                            }
                        }
                        if (k > 0) {
                            acc[r][g][b] = new double[]{sum[0] / k, sum[1] / k, sum[2] / k};
                            cnt[r][g][b] = -1;
                        }
                    }
                }
            }
        }

        byte[] out = new byte[n * n * n * 3];
        int idx = 0;
        for (int r = 0; r < n; r++) {
            for (int g = 0; g < n; g++) {
                for (int b = 0; b < n; b++) {
                    double[] v = acc[r][g][b];
                    if (v == null) {
                        // 兜底：恒等
                        out[idx++] = (byte) Math.round(r * 255.0 / S);
                        out[idx++] = (byte) Math.round(g * 255.0 / S);
                        out[idx++] = (byte) Math.round(b * 255.0 / S);
                    } else {
                        out[idx++] = (byte) clamp(v[0]);
                        out[idx++] = (byte) clamp(v[1]);
                        out[idx++] = (byte) clamp(v[2]);
                    }
                }
            }
        }
        return out;
    }

    /** 统计迁移：让静态图的均值/方差贴近视频帧（比拟合 3D LUT 稳） */
    static float[] stats(Bitmap src, Bitmap dst) {
        int w = Math.min(src.getWidth(), dst.getWidth());
        int h = Math.min(src.getHeight(), dst.getHeight());
        w = Math.min(w, 480);
        h = Math.min(h, 640);
        Bitmap s = Bitmap.createScaledBitmap(src, w, h, true);
        Bitmap d = Bitmap.createScaledBitmap(dst, w, h, true);
        int[] sp = new int[w * h];
        int[] dp = new int[w * h];
        s.getPixels(sp, 0, w, 0, 0, w, h);
        d.getPixels(dp, 0, w, 0, 0, w, h);
        if (s != src) s.recycle();
        if (d != dst) d.recycle();

        double[] ms = new double[3], md = new double[3];
        double[] vs = new double[3], vd = new double[3];
        for (int i = 0; i < sp.length; i++) {
            int a = sp[i], b = dp[i];
            for (int c = 0; c < 3; c++) {
                int shift = 16 - c * 8;
                int av = (a >> shift) & 0xFF;
                int bv = (b >> shift) & 0xFF;
                ms[c] += av;
                md[c] += bv;
                vs[c] += av * av;
                vd[c] += bv * bv;
            }
        }
        int n = sp.length;
        float[] out = new float[6];
        for (int c = 0; c < 3; c++) {
            double m1 = ms[c] / n, m2 = md[c] / n;
            double s1 = Math.sqrt(Math.max(1e-6, vs[c] / n - m1 * m1));
            double s2 = Math.sqrt(Math.max(1e-6, vd[c] / n - m2 * m2));
            double k = s2 / s1;
            if (k < 0.5) k = 0.5;
            if (k > 2.0) k = 2.0;
            out[c * 2] = (float) k;
            out[c * 2 + 1] = (float) (m2 - m1 * k);
            XLog.i(String.format("calib ch%d mean %.1f->%.1f std %.1f->%.1f k=%.2f", c, m1, m2, s1, s2, k));
        }
        return out;
    }

    private static int clamp(double v) {
        int i = (int) Math.round(v);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private MotionCalib() {
    }
}
