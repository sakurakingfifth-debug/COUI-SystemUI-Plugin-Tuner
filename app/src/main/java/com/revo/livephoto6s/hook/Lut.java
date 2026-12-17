package com.revo.livephoto6s.hook;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** MS-LUT（17³，116 字节头）解析 + JNI 三线性插值 + 就地写回 */
public final class Lut {
    static {
        System.loadLibrary("poplut");
    }

    private static native void nativeFisheye(int[] px, int w, int h, float strength);

    private static native void nativeAwb(int[] px, int w, int h, float strength, float targetMean);

    private static native void nativeApply(int[] px, int w, int h, byte[] lut, int size, float strength);

    public static final String[] LABELS = {"原图", "Inst 胶片", "CCD", "流光", "富士 NC", "鱼眼"};
    static final String[] FILES = {
            null,
            "Polaroid_normal.bin",
            "ccd_promist_neutral.bin",
            "glow_sdr_gen_0_1.bin",
            "fuji-nc.bin",
            null,
    };

    /** 已经把 116 字节头剥掉的数据，边长由长度反推 */
    public static int sizeOfData(byte[] data) {
        if (data == null || data.length % 3 != 0) {
            return 0;
        }
        int n = (int) Math.round(Math.cbrt(data.length / 3.0));
        return (n >= 2 && n * n * n * 3 == data.length) ? n : 0;
    }

    public static int sizeOf(byte[] d) {
        if (d == null || d.length < 128) {
            return 0;
        }
        int v = (d[12] & 0xFF) | ((d[13] & 0xFF) << 8) | ((d[14] & 0xFF) << 16) | ((d[15] & 0xFF) << 24);
        return (v >= 2 && v <= 65) ? v : 0;
    }

    public static byte[] readLut(File f) {
        try {
            if (f == null || !f.exists() || f.length() < 1000) {
                return null;
            }
            byte[] all = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            int off = 0;
            while (off < all.length) {
                int n = in.read(all, off, all.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
            in.close();
            int size = sizeOf(all);
            if (size == 0 || all.length < 116 + size * size * size * 3) {
                return null;
            }
            byte[] data = new byte[size * size * size * 3];
            System.arraycopy(all, 116, data, 0, data.length);
            return data;
        } catch (Throwable t) {
            XLog.w("readLut failed: " + t);
            return null;
        }
    }

    private static final String[] EXIF_TAGS = {
            android.media.ExifInterface.TAG_DATETIME,
            android.media.ExifInterface.TAG_DATETIME_ORIGINAL,
            android.media.ExifInterface.TAG_DATETIME_DIGITIZED,
            android.media.ExifInterface.TAG_MAKE,
            android.media.ExifInterface.TAG_MODEL,
            android.media.ExifInterface.TAG_ORIENTATION,
            android.media.ExifInterface.TAG_F_NUMBER,
            android.media.ExifInterface.TAG_EXPOSURE_TIME,
            android.media.ExifInterface.TAG_ISO_SPEED_RATINGS,
            android.media.ExifInterface.TAG_FOCAL_LENGTH,
            android.media.ExifInterface.TAG_FLASH,
            android.media.ExifInterface.TAG_WHITE_BALANCE,
            android.media.ExifInterface.TAG_IMAGE_WIDTH,
            android.media.ExifInterface.TAG_IMAGE_LENGTH,
            android.media.ExifInterface.TAG_GPS_LATITUDE,
            android.media.ExifInterface.TAG_GPS_LATITUDE_REF,
            android.media.ExifInterface.TAG_GPS_LONGITUDE,
            android.media.ExifInterface.TAG_GPS_LONGITUDE_REF,
            android.media.ExifInterface.TAG_GPS_ALTITUDE,
            android.media.ExifInterface.TAG_GPS_ALTITUDE_REF,
    };

    private static void copyFile(File from, File to) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(from);
            java.io.FileOutputStream out = new java.io.FileOutputStream(to);
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.getFD().sync();
            out.close();
            in.close();
        } catch (Throwable t) {
            XLog.w("copyFile failed: " + t);
        }
    }

    private static java.util.Map<String, String> readExif(String path) {
        java.util.HashMap<String, String> out = new java.util.HashMap<>();
        try {
            android.media.ExifInterface src = new android.media.ExifInterface(path);
            for (String tag : EXIF_TAGS) {
                String v = src.getAttribute(tag);
                if (v != null) {
                    out.put(tag, v);
                }
            }
        } catch (Throwable t) {
            XLog.w("readExif failed: " + t);
        }
        return out;
    }

    private static void writeExif(String path, java.util.Map<String, String> map) {
        if (map == null || map.isEmpty()) {
            return;
        }
        try {
            android.media.ExifInterface dst = new android.media.ExifInterface(path);
            for (java.util.Map.Entry<String, String> e : map.entrySet()) {
                dst.setAttribute(e.getKey(), e.getValue());
            }
            dst.saveAttributes();
        } catch (Throwable t) {
            XLog.w("writeExif failed: " + t);
        }
    }

    /** 实况照片（Motion Photo）= JPEG + 内嵌 MP4，重编码会毁掉动态段并让相机预览崩溃，直接跳过 */
    public static boolean isMotionPhoto(File f) {
        try {
            long len = f.length();
            // 实况的 XMP 在 JPEG 头部（前几百 KB），视频段在中后部，所以头尾都要看
            int headLen = (int) Math.min(len, 400 * 1024);
            byte[] head = new byte[headLen];
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            raf.readFully(head);
            raf.close();
            String h = new String(head, "ISO-8859-1");
            if (h.contains("MotionPhoto") || h.contains("Container:Directory")
                    || h.contains("OLivePhotoVersion") || h.contains("MicroVideo")) {
                return true;
            }
            if (len > 4 * 1024 * 1024) {
                byte[] tail = new byte[128 * 1024];
                raf = new java.io.RandomAccessFile(f, "r");
                raf.seek(len - tail.length);
                raf.readFully(tail);
                raf.close();
                String s = new String(tail, "ISO-8859-1");
                if (s.contains("ftyp")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return true;   // 读不出来就当作实况，宁可不处理
        }
    }

    /** 解码 → 套 LUT → 高质量 JPEG 写回同一个文件 */
    /** 先套 POP 基色（标定 LUT），再套胶片 LUT */
    public static boolean applyToFile(File f, byte[] lut, int size, float strength, Context ctx) {
        return applyToFile(f, null, lut, size, strength, ctx);
    }

    public static boolean applyToFile(File f, byte[] baseLut, byte[] lut, int size, float strength, Context ctx) {
        return applyToFile(f, true, baseLut, lut, size, strength, ctx);
    }

    public static boolean applyToFile(File f, boolean awb, byte[] baseLut, byte[] lut, int size,
                                      float strength, Context ctx) {
        return applyToFile(f, awb, baseLut, lut, size, strength, ctx, false);
    }

    public static boolean applyToFile(File f, boolean awb, byte[] baseLut, byte[] lut, int size,
                                      float strength, Context ctx, boolean fisheye) {
        long t0 = System.currentTimeMillis();
        Bitmap src = null;
        Bitmap out = null;
        try {
            final java.util.Map<String, String> exif = readExif(f.getAbsolutePath());
            // 原始 EXIF APP1 段（原样搬运，避免相机信息丢失）
            byte[] exifSeg = null;
            try {
                byte[] head = new byte[(int) Math.min(f.length(), 400 * 1024)];
                java.io.FileInputStream hs = new java.io.FileInputStream(f);
                int ho = 0;
                while (ho < head.length) {
                    int n = hs.read(head, ho, head.length - ho);
                    if (n <= 0) break;
                    ho += n;
                }
                hs.close();
                for (int i = 0; i + 10 < head.length; i++) {
                    if ((head[i] & 0xFF) == 0xFF && (head[i + 1] & 0xFF) == 0xE1) {
                        int len = ((head[i + 2] & 0xFF) << 8) | (head[i + 3] & 0xFF);
                        if (len > 10 && i + 4 + 4 < head.length
                                && head[i + 4] == 'E' && head[i + 5] == 'x'
                                && head[i + 6] == 'i' && head[i + 7] == 'f') {
                            exifSeg = new byte[len + 2];
                            System.arraycopy(head, i, exifSeg, 0, exifSeg.length);
                            break;
                        }
                    }
                }
            } catch (Throwable t) {
                XLog.w("read exif seg failed: " + t);
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                try {
                    android.graphics.ImageDecoder.Source source =
                            android.graphics.ImageDecoder.createSource(f);
                    src = android.graphics.ImageDecoder.decodeBitmap(source,
                            new android.graphics.ImageDecoder.OnHeaderDecodedListener() {
                                @Override
                                public void onHeaderDecoded(android.graphics.ImageDecoder decoder,
                                                            android.graphics.ImageDecoder.ImageInfo info,
                                                            android.graphics.ImageDecoder.Source s) {
                                    decoder.setAllocator(
                                            android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                                    decoder.setTargetColorSpace(
                                            android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB));
                                }
                            });
                } catch (Throwable t) {
                    XLog.w("ImageDecoder failed, fallback: " + t);
                }
            }
            if (src == null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                src = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            }
            if (src == null) {
                return false;
            }
            final int w = src.getWidth();
            final int h = src.getHeight();
            int[] px = new int[w * h];
            src.getPixels(px, 0, w, 0, 0, w, h);
            double sum = 0;
            for (int i = 0; i < px.length; i += 7) {
                int c = px[i];
                sum += 0.299 * ((c >> 16) & 0xFF) + 0.587 * ((c >> 8) & 0xFF) + 0.114 * (c & 0xFF);
            }
            final double meanLuma = sum / Math.max(1, px.length / 7);
            src.recycle();
            src = null;

            if (baseLut != null) {
                int baseSize = sizeOfData(baseLut);
                if (baseSize > 1) {
                    nativeApply(px, w, h, baseLut, baseSize, 1.0f);
                }
            }
            // 先白平衡（只拉 60%，保留现场色温），再套胶片 LUT
            if (awb) {
                nativeAwb(px, w, h, 0.0f, (float) meanLuma);
            }
            if (fisheye) {
                nativeFisheye(px, w, h, 1.0f);
            } else if (lut != null && size > 1) {
                nativeApply(px, w, h, lut, size, strength);
            }
            if (false) {
                nativeAwb(px, w, h, 1.0f, (float) meanLuma);
                // Java 侧兜底：把平均亮度拉回原片水平
                double sum2 = 0;
                for (int i = 0; i < px.length; i += 7) {
                    int c = px[i];
                    sum2 += 0.299 * ((c >> 16) & 0xFF) + 0.587 * ((c >> 8) & 0xFF) + 0.114 * (c & 0xFF);
                }
                double mean2 = sum2 / Math.max(1, px.length / 7);
                if (mean2 > 2 && meanLuma > 2) {
                    double k = meanLuma / mean2;
                    k = Math.max(0.8, Math.min(2.2, k));
                    if (Math.abs(k - 1) > 0.03) {
                        for (int i = 0; i < px.length; i++) {
                            int c = px[i];
                            int r = Math.min(255, (int) (((c >> 16) & 0xFF) * k));
                            int g = Math.min(255, (int) (((c >> 8) & 0xFF) * k));
                            int b = Math.min(255, (int) ((c & 0xFF) * k));
                            px[i] = (c & 0xFF000000) | (r << 16) | (g << 8) | b;
                        }
                    }
                    XLog.i(String.format("luma %.1f -> %.1f (k=%.2f)", meanLuma, mean2, k));
                }
            }

            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);

            File outDir = new File("/sdcard/Pictures/POP");
            if (!outDir.exists() && !outDir.mkdirs()) {
                XLog.w("cannot create " + outDir);
                return false;
            }
            String base = f.getName();
            if (base.toLowerCase().endsWith(".jpg")) {
                base = base.substring(0, base.length() - 4);
            }
            File target = new File(outDir, base + "_POP.jpg");
            File tmp = new File(outDir, "." + base + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            out.compress(Bitmap.CompressFormat.JPEG, 95, fos);
            fos.flush();
            fos.getFD().sync();
            fos.close();
            out.recycle();
            out = null;

            long t1 = System.currentTimeMillis();
            if (!tmp.renameTo(target)) {
                copyFile(tmp, target);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            f = target;
            if (new java.io.File("/data/user/0/com.oplus.camera/files/pop_port/no_exif").exists() == false) {
                writeExif(target.getAbsolutePath(), exif);
            }
            // 校验：能被正常解码、且大小合理，否则回滚
            android.graphics.Bitmap verify = BitmapFactory.decodeFile(target.getAbsolutePath());
            if (verify == null) {
                XLog.w("verify failed, remove output");
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                return false;
            }
            verify.recycle();
            if (ctx != null) {
                try {
                    MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()},
                            new String[]{"image/jpeg"}, null);
                } catch (Throwable ignore) {
                }
            }
            XLog.i("lut applied " + f.getName() + " " + w + "x" + h
                    + " decode+lut=" + (t1 - t0) + "ms total=" + (System.currentTimeMillis() - t0) + "ms");
            return true;
        } catch (Throwable t) {
            XLog.w("applyToFile failed: " + t);
            return false;
        } finally {
            if (src != null) {
                src.recycle();
            }
            if (out != null) {
                out.recycle();
            }
        }
    }

    /**
     * 实况照片 = JPEG + 尾部 MP4 + XMP(Container:Directory，Item:Length 从文件尾算)。
     * 视频段在最后，长度不变时 XMP 依然有效，所以只需：重编码 JPEG、把原 XMP 塞回去、再拼回视频段。
     */
    public static boolean applyToMotionPhoto(File f, byte[] lut, int size, float strength, Context ctx) {
        return applyToMotionPhoto(f, lut, size, strength, ctx, false);
    }

    public static boolean applyToMotionPhoto(File f, byte[] lut, int size, float strength,
                                             Context ctx, boolean fisheye) {
        long t0 = System.currentTimeMillis();
        Bitmap src = null;
        try {
            byte[] all = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0;
            while (off < all.length) {
                int n = in.read(all, off, all.length - off);
                if (n <= 0) break;
                off += n;
            }
            in.close();

            int ftyp = indexOf(all, "ftyp".getBytes(), 0);
            if (ftyp < 0) return false;
            int videoStart = ftyp - 4;
            if (videoStart <= 0) return false;

            // 原始 EXIF APP1 段（相机信息全在里面，原样搬过去）
            int exifStart = -1, exifLen = 0;
            for (int i = 0; i < videoStart - 4; i++) {
                if ((all[i] & 0xFF) == 0xFF && (all[i + 1] & 0xFF) == 0xE1) {
                    int len = ((all[i + 2] & 0xFF) << 8) | (all[i + 3] & 0xFF);
                    if (len > 10 && i + 10 < videoStart) {
                        String head = new String(all, i + 4, Math.min(6, len - 2), "ISO-8859-1");
                        if (head.startsWith("Exif")) {
                            exifStart = i;
                            exifLen = len + 2;
                            break;
                        }
                    }
                }
            }

            // 原始 XMP APP1 段（含 marker 和长度）
            int xmpStart = -1, xmpLen = 0;
            for (int i = 0; i < videoStart - 4; i++) {
                if ((all[i] & 0xFF) == 0xFF && (all[i + 1] & 0xFF) == 0xE1) {
                    int len = ((all[i + 2] & 0xFF) << 8) | (all[i + 3] & 0xFF);
                    if (len > 30 && i + 4 + 20 < videoStart) {
                        String head = new String(all, i + 4, Math.min(29, len - 2), "ISO-8859-1");
                        if (head.contains("ns.adobe.com/xap") || head.contains("xmpmeta")) {
                            xmpStart = i;
                            xmpLen = len + 2;
                            break;
                        }
                    }
                }
            }

            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            src = BitmapFactory.decodeByteArray(all, 0, videoStart, o);
            if (src == null) return false;
            int w = src.getWidth(), h = src.getHeight();
            int[] px = new int[w * h];
            src.getPixels(px, 0, w, 0, 0, w, h);
            src.recycle();
            src = null;
            // 优先用「视频帧」反推这一张的调色（相机已经给视频加了滤镜）
            // XMP 里的关键帧时间戳（微秒），取那一帧做参考更接近静态帧的曝光
            long frameUs = 0;
            try {
                String headStr = new String(all, 0, Math.min(all.length, 400 * 1024), "ISO-8859-1");
                int k = headStr.indexOf("MotionPhotoPresentationTimestampUs=\"");
                if (k < 0) {
                    k = headStr.indexOf("PrimaryPresentationTimestampUs=\"");
                }
                if (k > 0) {
                    int q = headStr.indexOf('"', k + 35);
                    int colon = headStr.lastIndexOf('"', k + 40);
                    String num = headStr.substring(headStr.indexOf('"', k) + 1,
                            headStr.indexOf('"', headStr.indexOf('"', k) + 1));
                    frameUs = Long.parseLong(num.trim());
                    XLog.i("xmp frame ts=" + frameUs);
                }
            } catch (Throwable ignore) {
            }
            boolean statsApplied = false;
            byte[] fitted = null;
            if (fisheye) {
                nativeFisheye(px, w, h, 1.0f);
                statsApplied = true;   // 跳过视频帧调色
            }
            try {
                if (fisheye) throw new RuntimeException("skip calib");
                File cache = null;
                try {
                    cache = ctx != null ? ctx.getExternalCacheDir() : null;
                } catch (Throwable ignore) {
                }
                if (cache == null) {
                    cache = new File("/sdcard/DCIM/.poptmp");
                    //noinspection ResultOfMethodCallIgnored
                    cache.mkdirs();
                }
                File video = MotionCalib.extractVideo(f, videoStart, cache);
                if (video != null) {
                    Bitmap frame = MotionCalib.firstFrame(video, frameUs);
                    if (frame != null) {
                        Bitmap still = BitmapFactory.decodeByteArray(all, 0, videoStart);
                        if (still != null) {
                            float[] st = MotionCalib.stats(still, frame);
                            // 直接按统计迁移处理全分辨率像素
                            for (int i = 0; i < px.length; i++) {
                                int c = px[i];
                                int r = (int) (((c >> 16) & 0xFF) * st[0] + st[1]);
                                int g = (int) (((c >> 8) & 0xFF) * st[2] + st[3]);
                                int b = (int) ((c & 0xFF) * st[4] + st[5]);
                                r = r < 0 ? 0 : (r > 255 ? 255 : r);
                                g = g < 0 ? 0 : (g > 255 ? 255 : g);
                                b = b < 0 ? 0 : (b > 255 ? 255 : b);
                                px[i] = (c & 0xFF000000) | (r << 16) | (g << 8) | b;
                            }
                            still.recycle();
                            statsApplied = true;
                        }
                        frame.recycle();
                    }
                    //noinspection ResultOfMethodCallIgnored
                    video.delete();
                }
            } catch (Throwable t) {
                XLog.w("motion calib failed: " + t);
            }
            if (statsApplied) {
                XLog.i("motion calib ok (stats transfer)");
            } else if (lut != null && size > 1) {
                nativeApply(px, w, h, lut, size, strength);
            }
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(all.length / 2);
            out.compress(Bitmap.CompressFormat.JPEG, 95, bos);
            out.recycle();
            byte[] jpeg = bos.toByteArray();

            // 把 XMP 段插到 SOI 之后
            java.io.ByteArrayOutputStream result = new java.io.ByteArrayOutputStream(jpeg.length + (all.length - videoStart));
            result.write(jpeg, 0, 2);   // SOI
            if (exifStart > 0 && exifLen > 0) {
                result.write(all, exifStart, exifLen);
            }
            if (xmpStart > 0 && xmpLen > 0) {
                result.write(all, xmpStart, xmpLen);
            }
            result.write(jpeg, 2, jpeg.length - 2);
            result.write(all, videoStart, all.length - videoStart);

            // 原地替换：只留一个文件，避免相册里出现「原图 / _POP」两份导致显示不一致
            File dir = f.getParentFile();
            String base = f.getName().replaceAll("\\.[^.]+$", "");
            File tmp = new File(dir, "." + base + ".motion.tmp");
            File bak = new File(dir, "." + base + ".motion.bak");
            File target = f;
            java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp);
            fo.write(result.toByteArray());
            fo.getFD().sync();
            fo.close();
            // 备份原文件 → 换上新的 → 校验
            copyFile(f, bak);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            if (!tmp.renameTo(target)) {
                copyFile(tmp, target);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            if (target.length() < 100_000) {
                XLog.w("motion write verify failed, rollback");
                copyFile(bak, target);
            } else {
                //noinspection ResultOfMethodCallIgnored
                bak.delete();
            }
            if (ctx != null) {
                try {
                    android.media.MediaScannerConnection.scanFile(ctx,
                            new String[]{target.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
                } catch (Throwable ignore) {
                }
            }
            try {
                if (ctx != null) {
                    android.media.MediaScannerConnection.scanFile(ctx,
                            new String[]{target.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
                    android.content.ContentValues cv = new android.content.ContentValues();
                    cv.put(android.provider.MediaStore.Images.Media.DATE_MODIFIED,
                            System.currentTimeMillis() / 1000);
                    ctx.getContentResolver().update(
                            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv,
                            android.provider.MediaStore.Images.Media.DATA + "=?",
                            new String[]{target.getAbsolutePath()});
                }
            } catch (Throwable ignore) {
            }
            XLog.i("motion photo rewritten " + target.getName() + " jpeg=" + jpeg.length
                    + " video=" + (all.length - videoStart) + " cost=" + (System.currentTimeMillis() - t0) + "ms");
            return true;
        } catch (Throwable t) {
            XLog.w("applyToMotionPhoto failed: " + t);
            return false;
        } finally {
            if (src != null) src.recycle();
        }
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

}
