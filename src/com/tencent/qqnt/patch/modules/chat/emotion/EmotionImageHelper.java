package com.tencent.qqnt.patch.modules.chat.emotion;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.modules.chat.EmotionSaveModule;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 表情图片解码、解密、单帧静态 GIF 转 PNG、系统相册写入与临时缓存管理
 */
public final class EmotionImageHelper {

    private static final String TAG = EmotionSaveModule.TAG;
    private static final long MAX_SINGLE_FRAME_GIF_BYTES = 4L * 1024L * 1024L;

    private static final ExecutorService sSaveWorker = Executors.newSingleThreadExecutor();
    private static final Random sRandom = new Random();
    private static long sLastFileNameTs = 0L;

    private EmotionImageHelper() {}

    public static void runAsync(Runnable task) {
        if (task != null) {
            sSaveWorker.execute(task);
        }
    }

    public static boolean isNonEmptyFile(File f) {
        return f != null && f.exists() && f.isFile() && f.length() > 0;
    }

    public static boolean isHttpUrl(String value) {
        return value != null && (value.startsWith("http://") || value.startsWith("https://"));
    }

    public static boolean hasValidImageMagic(File f) {
        if (!isNonEmptyFile(f)) return false;
        byte[] head = readFileHeader(f, 12);
        if (head == null || head.length < 4) return false;
        if (detectImageExtension(head) != null) return true;
        return head[0] == 'B' && head[1] == 'M';
    }

    public static String detectImageExtension(byte[] header) {
        if (header == null || header.length < 12) {
            return null;
        }
        if (header[0] == 'G' && header[1] == 'I' && header[2] == 'F' && header[3] == '8') {
            return "gif";
        }
        if ((header[0] & 0xFF) == 0x89 && header[1] == 'P' && header[2] == 'N' && header[3] == 'G') {
            return "png";
        }
        if ((header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') {
            return "webp";
        }
        return null;
    }

    public static File resolveLocalOrDecryptFile(Context context, String path) {
        if (TextUtils.isEmpty(path)) return null;
        File f = new File(path);
        if (!isNonEmptyFile(f)) return null;
        if (hasValidImageMagic(f)) {
            return f;
        }
        File dec = decryptMarketFaceToTempFile(context, path);
        return isNonEmptyFile(dec) ? dec : null;
    }

    public static File decryptMarketFaceToTempFile(Context context, String encPath) {
        try {
            File encFile = new File(encPath);
            if (!isNonEmptyFile(encFile)) {
                return null;
            }
            byte[] rawBytes = invokeDecryptBytes(encPath);
            if (rawBytes == null || rawBytes.length < 12) {
                return null;
            }
            String ext = detectImageExtension(rawBytes);
            if (ext == null) {
                return null;
            }
            return writeTempCacheFile(context, rawBytes, ext);
        } catch (Throwable t) {
            PLog.w(TAG, "解密商城表情原图异常: " + t.getMessage());
            return null;
        }
    }

    public static File downloadUrlToTempFile(Context context, String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
            }
            byte[] data = baos.toByteArray();
            String ext = detectImageExtension(data);
            if (ext == null) {
                return null;
            }
            return writeTempCacheFile(context, data, ext);
        } catch (Throwable t) {
            PLog.w(TAG, "下载收藏表情失败: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public static void runAsyncSingleFileSave(
            final Activity activity,
            final String typeLabel,
            final Callable<File> fileExtractor,
            final String errLogPrefix) {
        sSaveWorker.execute(() -> {
            try {
                cleanupExpiredCache(activity);
                File srcFile = fileExtractor.call();
                if (!isNonEmptyFile(srcFile)) {
                    AppContext.runOnUIThread(() -> ToastHelper.show(activity, "表情文件尚未加载完成，请稍后重试"));
                    return;
                }
                srcFile = maybeConvertSingleFrameGifFile(activity, srcFile);
                byte[] header = readFileHeader(srcFile, 16);
                String ext = detectImageExtension(header);
                PLog.i(TAG, "保存表情: type=" + typeLabel
                        + ", magic=" + toHex(header, 4)
                        + ", ext=" + ext
                        + ", size=" + srcFile.length());
                final File finalFile = srcFile;
                final String finalExt = ext != null ? ext : "png";
                boolean ok = saveViaMediaStore(activity, finalFile);
                if (ok) {
                    AppContext.runOnUIThread(() -> ToastHelper.show(activity, "已保存到手机相册"));
                    return;
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    AppContext.runOnUIThread(() -> {
                        if (!tryInvokeNativeGallerySave(activity, finalFile, finalExt)) {
                            ToastHelper.show(activity, "保存表情失败");
                        }
                    });
                    return;
                }
                AppContext.runOnUIThread(() -> ToastHelper.show(activity, "保存表情失败"));
            } catch (Throwable t) {
                PLog.e(TAG, errLogPrefix, t);
                AppContext.runOnUIThread(() -> ToastHelper.show(activity, "保存表情失败"));
            }
        });
    }

    public static boolean convertAndSaveToGallery(Context ctx, File srcFile) {
        if (!isNonEmptyFile(srcFile)) return false;
        File processed = maybeConvertSingleFrameGifFile(ctx, srcFile);
        File target = isNonEmptyFile(processed) ? processed : srcFile;
        return saveViaMediaStore(ctx, target);
    }

    /**
     * 对已有本地文件检测：若为单帧静态 GIF，则转为临时 PNG 文件返回，否则原样返回
     */
    public static File maybeConvertSingleFrameGifFile(Context context, File srcFile) {
        try {
            if (!isNonEmptyFile(srcFile) || srcFile.length() < 14
                    || srcFile.length() > MAX_SINGLE_FRAME_GIF_BYTES) {
                return srcFile;
            }
            byte[] head = readFileHeader(srcFile, 12);
            if (!"gif".equals(detectImageExtension(head))) {
                return srcFile;
            }
            byte[] allBytes = readAllBytes(srcFile);
            if (allBytes == null || countGifFrames(allBytes) != 1) {
                return srcFile;
            }
            byte[] pngBytes = convertGifBytesToPng(allBytes);
            if (pngBytes != null && pngBytes.length > 0) {
                PLog.i(TAG, "检测到单帧静态 GIF，已转为 PNG: " + allBytes.length + "B -> " + pngBytes.length + "B");
                return writeTempCacheFile(context, pngBytes, "png");
            }
        } catch (Throwable t) {
            PLog.w(TAG, "单帧 GIF 转 PNG 异常，保留原文件: " + t.getMessage());
        }
        return srcFile;
    }

    public static boolean saveViaMediaStore(Context context, File srcFile) {
        try {
            byte[] head = readFileHeader(srcFile, 16);
            String ext = detectImageExtension(head);
            if (ext == null) ext = "png";
            String mime = "gif".equals(ext) ? "image/gif"
                    : "jpg".equals(ext) ? "image/jpeg"
                    : "webp".equals(ext) ? "image/webp" : "image/png";
            String displayName = buildQqImageFileName(ext);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
                values.put(MediaStore.Images.Media.MIME_TYPE, mime);
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/QQ");
                ContentResolver resolver = context.getContentResolver();
                Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return false;
                try (InputStream in = new FileInputStream(srcFile);
                     OutputStream out = resolver.openOutputStream(uri)) {
                    if (out == null) return false;
                    copyStream(in, out);
                }
                return true;
            } else {
                File picDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "QQ");
                if (!picDir.exists()) picDir.mkdirs();
                File dst = new File(picDir, displayName);
                try (InputStream in = new FileInputStream(srcFile);
                     OutputStream out = new FileOutputStream(dst)) {
                    copyStream(in, out);
                }
                MediaScannerConnection.scanFile(context, new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
                return true;
            }
        } catch (Throwable t) {
            PLog.e(TAG, "MediaStore 写入相册失败", t);
            return false;
        }
    }

    public static void cleanupExpiredCache(Context context) {
        try {
            if (context == null || context.getCacheDir() == null) return;
            File cacheDir = new File(context.getCacheDir(), "zzz_emo_save");
            if (!cacheDir.exists() || !cacheDir.isDirectory()) return;
            File[] files = cacheDir.listFiles();
            if (files == null) return;
            long expireBefore = System.currentTimeMillis() - 10 * 60 * 1000L;
            for (File f : files) {
                if (f.isFile() && f.lastModified() < expireBefore) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean tryInvokeNativeGallerySave(Activity activity, File srcFile, String detectedExt) {
        try {
            Class<?> galleryUtilsCls = Class.forName("com.tencent.mobileqq.richmediabrowser.utils.AIOGalleryUtils");
            for (Method m : galleryUtilsCls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 4
                        && pts[0] == Activity.class
                        && pts[1] == File.class
                        && pts[2] == String.class
                        && pts[3].isInterface()) {
                    m.setAccessible(true);
                    String fileName = buildQqImageFileName(detectedExt);
                    m.invoke(null, activity, srcFile, fileName, null);
                    return true;
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "调用原生 AIOGalleryUtils 保存失败: " + t.getMessage());
        }
        return false;
    }

    private static byte[] invokeDecryptBytes(String filePath) {
        String[] helperClasses = new String[]{
                "com.tencent.qqnt.emotion.utils.a",
                "com.tencent.mobileqq.emosm.e"
        };
        for (String clsName : helperClasses) {
            try {
                Class<?> cls = Class.forName(clsName);
                for (Method m : cls.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() == byte[].class
                            && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0] == String.class) {
                        m.setAccessible(true);
                        byte[] data = (byte[]) m.invoke(null, filePath);
                        if (data != null && detectImageExtension(data) != null) {
                            return data;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /**
     * 按 GIF87a/GIF89a 规范统计图像帧数 (最多计数到 2 即提前返回；解析异常返回 -1)
     */
    private static int countGifFrames(byte[] data) {
        if (data == null || data.length < 14) return -1;
        if (data[0] != 'G' || data[1] != 'I' || data[2] != 'F' || data[3] != '8') return -1;
        int len = data.length;
        int packed = data[10] & 0xFF;
        int pos = 13;
        if ((packed & 0x80) != 0) {
            pos += 3 * (1 << ((packed & 0x07) + 1));
        }

        int frames = 0;
        while (pos < len) {
            int introducer = data[pos++] & 0xFF;
            if (introducer == 0x2C) {
                frames++;
                if (frames >= 2) return frames;
                if (pos + 9 > len) return -1;
                int imgPacked = data[pos + 8] & 0xFF;
                pos += 9;
                if ((imgPacked & 0x80) != 0) {
                    pos += 3 * (1 << ((imgPacked & 0x07) + 1));
                }
                if (pos >= len) return -1;
                pos++;
                pos = skipGifSubBlocks(data, pos);
                if (pos < 0) return -1;
            } else if (introducer == 0x21) {
                if (pos >= len) return -1;
                pos++;
                pos = skipGifSubBlocks(data, pos);
                if (pos < 0) return -1;
            } else if (introducer == 0x3B) {
                break;
            } else if (introducer == 0x00) {
                continue;
            } else {
                return -1;
            }
        }
        return frames;
    }

    private static int skipGifSubBlocks(byte[] data, int pos) {
        int len = data.length;
        while (pos < len) {
            int subLen = data[pos++] & 0xFF;
            if (subLen == 0) return pos;
            if (pos + subLen > len) return -1;
            pos += subLen;
        }
        return -1;
    }

    private static byte[] convertGifBytesToPng(byte[] gifBytes) {
        Bitmap bmp = null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bmp = BitmapFactory.decodeByteArray(gifBytes, 0, gifBytes.length, opts);
            if (bmp == null) return null;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)) return null;
            return baos.toByteArray();
        } catch (Throwable t) {
            PLog.w(TAG, "Bitmap 转 PNG 失败: " + t.getMessage());
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static synchronized String buildQqImageFileName(String ext) {
        long now = System.currentTimeMillis();
        if (now <= sLastFileNameTs) {
            now = sLastFileNameTs + 1;
        }
        sLastFileNameTs = now;
        int rand = 100 + sRandom.nextInt(900);
        String safeExt = TextUtils.isEmpty(ext) ? "png" : ext;
        return "Image_" + now + "_" + rand + "." + safeExt;
    }

    private static File writeTempCacheFile(Context context, byte[] data, String ext) throws Exception {
        File cacheDir = new File(context.getCacheDir(), "zzz_emo_save");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
        File outFile = new File(cacheDir, buildQqImageFileName(ext));
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(data);
        }
        return outFile;
    }

    private static byte[] readAllBytes(File file) {
        try (InputStream is = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream((int) file.length());
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readFileHeader(File file, int maxLen) {
        byte[] buf = new byte[maxLen];
        try (InputStream is = new FileInputStream(file)) {
            int n = is.read(buf);
            if (n <= 0) return null;
            return (n < maxLen) ? Arrays.copyOf(buf, n) : buf;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String toHex(byte[] data, int maxBytes) {
        if (data == null || data.length == 0) return "empty";
        int len = Math.min(data.length, maxBytes);
        StringBuilder sb = new StringBuilder(len * 2);
        for (int i = 0; i < len; i++) {
            int v = data[i] & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v).toUpperCase());
        }
        return sb.toString();
    }

    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[8192];
        int len;
        while ((len = in.read(buf)) != -1) {
            out.write(buf, 0, len);
        }
        out.flush();
    }
}