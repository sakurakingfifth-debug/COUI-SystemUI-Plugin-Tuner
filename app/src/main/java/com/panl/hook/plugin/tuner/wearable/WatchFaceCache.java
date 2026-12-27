package com.panl.hook.plugin.tuner.wearable;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * “我的表盘”在 MyDevices 进程内的只读离线快照。
 *
 * <p>OHealth 只负责在存活时提供真实数据和执行原厂 BLE 切换；这里保存它最近一次成功同步的
 * 名称、顺序、选中项、缩略图和当前表盘原图。文件位于 MyDevices 自己的私有目录，不依赖
 * OHealth 常驻、作用域持续生效或外部存储权限。采用单文件、版本号与长度校验，并通过同目录
 * 临时文件原子替换，进程被杀时不会留下半份可见缓存。</p>
 */
final class WatchFaceCache {
    private static final int MAGIC = 0x46574331; // "FWC1"
    /** v2 起缩略图为透明 WebP；v1 的铺白底 JPEG 在深色卡片上会出现白块，直接弃用。 */
    private static final int FORMAT_VERSION = 2;
    private static final int MAX_ITEMS = 128;
    private static final int MAX_THUMB_BYTES = 256 * 1024;
    private static final int MAX_HERO_BYTES = 1024 * 1024;
    private static final long MAX_PAYLOAD_BYTES = 2L * 1024 * 1024;
    private static final long MAX_FILE_BYTES = 4L * 1024 * 1024;
    private static final String CACHE_DIR = "watchface-cache";
    private static final String CACHE_FILE = "snapshot-v2.bin";
    private static final String LEGACY_CACHE_FILE = "snapshot-v1.bin";

    private WatchFaceCache() {
    }

    static final class Snapshot {
        final List<WatchFaceCardBridge.Item> items;
        final Bitmap hero;
        final byte[] heroBytes;
        final long savedAt;

        Snapshot(List<WatchFaceCardBridge.Item> items, Bitmap hero, byte[] heroBytes, long savedAt) {
            this.items = Collections.unmodifiableList(items);
            this.hero = hero;
            this.heroBytes = heroBytes;
            this.savedAt = savedAt;
        }
    }

    private static File cacheDir(Context context) {
        Context app = context.getApplicationContext();
        return new File((app == null ? context : app).getFilesDir(), CACHE_DIR);
    }

    private static boolean valid(String value) {
        return value != null && !value.isEmpty() && value.length() <= 8192;
    }

    static boolean save(Context context, List<WatchFaceCardBridge.Item> items, byte[] heroBytes) {
        if (context == null || items == null || items.isEmpty() || items.size() > MAX_ITEMS) return false;
        Path tmp = null;
        try {
            List<WatchFaceCardBridge.Item> snapshot = new ArrayList<>(items);
            long payload = 0L;
            for (WatchFaceCardBridge.Item item : snapshot) {
                if (item == null || !valid(item.id) || !valid(item.name) || item.thumbnailBytes == null
                        || item.thumbnailBytes.length == 0
                        || item.thumbnailBytes.length > MAX_THUMB_BYTES) return false;
                payload += item.thumbnailBytes.length;
            }
            if (heroBytes != null && heroBytes.length > MAX_HERO_BYTES) return false;
            if (heroBytes != null) payload += heroBytes.length;
            if (payload > MAX_PAYLOAD_BYTES) return false;

            File dir = cacheDir(context);
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            // 同一应用包的主进程与 :cards 可能同时处理卡片；临时文件名按 PID 隔离，各自写完
            // 后都以原子 rename 替换同一快照，不会互相截断或把对方的临时文件删掉。
            tmp = new File(dir, CACHE_FILE + ".tmp-" + android.os.Process.myPid()).toPath();
            Path target = new File(dir, CACHE_FILE).toPath();
            try (FileOutputStream fos = new FileOutputStream(tmp.toFile());
                 BufferedOutputStream bos = new BufferedOutputStream(fos);
                 DataOutputStream out = new DataOutputStream(bos)) {
                out.writeInt(MAGIC);
                out.writeInt(FORMAT_VERSION);
                out.writeLong(System.currentTimeMillis());
                out.writeInt(snapshot.size());
                for (WatchFaceCardBridge.Item item : snapshot) {
                    out.writeUTF(item.id);
                    out.writeUTF(item.name);
                    out.writeInt(item.styleIndex);
                    out.writeBoolean(item.current);
                    out.writeInt(item.thumbnailBytes.length);
                    out.write(item.thumbnailBytes);
                }
                out.writeInt(heroBytes == null ? 0 : heroBytes.length);
                if (heroBytes != null) out.write(heroBytes);
                out.flush();
                fos.getFD().sync();
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
            // 新格式原子落盘后再清理旧版白底快照，避免升级后离线仍读到白块。
            try { new File(dir, LEGACY_CACHE_FILE).delete(); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable error) {
            return false;
        } finally {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (Throwable ignored) {}
            }
        }
    }

    static Snapshot load(Context context) {
        if (context == null) return null;
        File source = new File(cacheDir(context), CACHE_FILE);
        if (!source.isFile()) return null;
        long fileLength = source.length();
        if (fileLength < 24L || fileLength > MAX_FILE_BYTES) return null;
        ArrayList<WatchFaceCardBridge.Item> items = new ArrayList<>();
        try (FileInputStream fis = new FileInputStream(source);
             BufferedInputStream bis = new BufferedInputStream(fis);
             DataInputStream in = new DataInputStream(bis)) {
            if (in.readInt() != MAGIC || in.readInt() != FORMAT_VERSION) return null;
            long savedAt = in.readLong();
            int count = in.readInt();
            if (count <= 0 || count > MAX_ITEMS) return null;
            long payload = 0L;
            for (int i = 0; i < count; i++) {
                String id = in.readUTF();
                String name = in.readUTF();
                int style = in.readInt();
                boolean current = in.readBoolean();
                int thumbLength = in.readInt();
                if (!valid(id) || !valid(name) || thumbLength <= 0 || thumbLength > MAX_THUMB_BYTES) {
                    return null;
                }
                payload += thumbLength;
                if (payload > MAX_PAYLOAD_BYTES) return null;
                byte[] thumb = new byte[thumbLength];
                in.readFully(thumb);
                Bitmap bitmap = BitmapFactory.decodeByteArray(thumb, 0, thumbLength);
                if (bitmap == null) return null;
                items.add(new WatchFaceCardBridge.Item(id, name, style, current, bitmap, thumb));
            }
            int heroLength = in.readInt();
            if (heroLength < 0 || heroLength > MAX_HERO_BYTES) return null;
            byte[] heroBytes = null;
            Bitmap hero = null;
            if (heroLength > 0) {
                payload += heroLength;
                if (payload > MAX_PAYLOAD_BYTES) return null;
                heroBytes = new byte[heroLength];
                in.readFully(heroBytes);
                hero = BitmapFactory.decodeByteArray(heroBytes, 0, heroLength);
                if (hero == null) heroBytes = null;
            }
            if (in.read() != -1) return null;
            return new Snapshot(items, hero, heroBytes, savedAt);
        } catch (Throwable error) {
            return null;
        }
    }
}
