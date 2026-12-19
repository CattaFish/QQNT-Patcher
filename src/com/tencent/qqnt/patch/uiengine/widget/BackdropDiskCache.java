package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.tencent.qqnt.patch.uiengine.theme.ThemeBackdropCache;
import com.tencent.qqnt.patch.util.PLog;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;

/**
 * 背景图与模糊底图私有磁盘缓存（写临时文件后原子重命名，按时间自动淘汰）。
 */
public final class BackdropDiskCache {

    private static final String TAG = "BackdropCache";
    private static final String DISK_CACHE_DIR = "zzz_ui_backdrop";
    private static final int MAX_DISK_CACHE_FILES = 12;

    private BackdropDiskCache() {}

    public static ThemeBackdropCache.BackdropPair loadPair(Context ctx, String diskKey) {
        try {
            File dir = getCacheDir(ctx, false);
            if (dir == null || !dir.isDirectory()) return null;
            String hash = hashKey(diskKey);
            File fullFile = new File(dir, "f_" + hash + ".jpg");
            File blurFile = new File(dir, "b_" + hash + ".jpg");
            if (!fullFile.isFile() || fullFile.length() == 0 || !blurFile.isFile() || blurFile.length() == 0) {
                return null;
            }

            BitmapFactory.Options fullOpts = new BitmapFactory.Options();
            fullOpts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap fullBmp = BitmapFactory.decodeFile(fullFile.getAbsolutePath(), fullOpts);

            BitmapFactory.Options blurOpts = new BitmapFactory.Options();
            blurOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap blurBmp = BitmapFactory.decodeFile(blurFile.getAbsolutePath(), blurOpts);

            if (fullBmp != null && !fullBmp.isRecycled() && blurBmp != null && !blurBmp.isRecycled()) {
                return new ThemeBackdropCache.BackdropPair(fullBmp, blurBmp);
            }
            fullFile.delete();
            blurFile.delete();
        } catch (Throwable ignored) {}
        return null;
    }

    public static void savePair(Context ctx, String diskKey, Bitmap fullBmp, Bitmap blurBmp) {
        try {
            if (fullBmp == null || fullBmp.isRecycled() || blurBmp == null || blurBmp.isRecycled()) return;
            File dir = getCacheDir(ctx, true);
            if (dir == null || !dir.isDirectory()) return;
            String hash = hashKey(diskKey);
            writeJpegAtomic(fullBmp, new File(dir, "f_" + hash + ".jpg"), 92);
            writeJpegAtomic(blurBmp, new File(dir, "b_" + hash + ".jpg"), 90);
            prune(dir);
        } catch (Throwable t) {
            PLog.w(TAG, "写入背景磁盘缓存异常: " + t.getMessage());
        }
    }

    private static File getCacheDir(Context ctx, boolean create) {
        if (ctx == null) return null;
        File base = ctx.getCacheDir();
        if (base == null) return null;
        File dir = new File(base, DISK_CACHE_DIR);
        if (create && !dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static String hashKey(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(key.hashCode());
        }
    }

    private static void writeJpegAtomic(Bitmap bmp, File target, int quality) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        boolean ok = false;
        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
            ok = bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos);
            fos.flush();
        } catch (Throwable ignored) {
            ok = false;
        }
        if (ok && tmp.length() > 0) {
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) tmp.delete();
        } else {
            tmp.delete();
        }
    }

    private static void prune(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= MAX_DISK_CACHE_FILES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int toDelete = files.length - MAX_DISK_CACHE_FILES;
        for (int i = 0; i < files.length && toDelete > 0; i++) {
            File f = files[i];
            if (f != null && f.isFile() && !f.getName().endsWith(".tmp")) {
                if (f.delete()) toDelete--;
            }
        }
    }
}