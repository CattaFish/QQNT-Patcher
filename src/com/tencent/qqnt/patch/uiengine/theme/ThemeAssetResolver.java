package com.tencent.qqnt.patch.uiengine.theme;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import com.tencent.qqnt.patch.util.PatchAssetHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一主题资产寻址器：
 * - 背景图按 sceneKey (login / country / chat / ...) + 横竖屏 + 日夜模式自动级联回退
 * - 图标按 iconKey 自动查找外部主题 icons/ -> 内置 default/icons/，采用 2x 超采样抗锯齿解码保证高清晰度
 */
public final class ThemeAssetResolver {

    private static final String[] IMAGE_EXTS = new String[]{".webp", ".png", ".jpg", ".jpeg"};
    private static final String BUILTIN_THEME_ROOT = "themes/default/";
    private static final int MIN_ICON_SUPERSAMPLE_PX = 192;

    private static final Map<String, Boolean> sAssetExistCache = new ConcurrentHashMap<>();
    private static final LruCache<String, Bitmap> sIconCache = new LruCache<String, Bitmap>(48) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };

    public static final class BgSource {
        public final String cacheKey;
        public final File file;
        public final String assetPath;

        BgSource(String cacheKey, File file, String assetPath) {
            this.cacheKey = cacheKey;
            this.file = file;
            this.assetPath = assetPath;
        }

        public boolean isFile() {
            return file != null && file.isFile();
        }

        public boolean isAsset() {
            return !isFile() && assetPath != null && !assetPath.isEmpty();
        }
    }

    private final String mThemeId;
    private final File mExternalDir;
    private final boolean mIsNight;
    private final boolean mIsExternal;

    public static ThemeAssetResolver forBuiltin(String themeId, boolean isNight) {
        return new ThemeAssetResolver(themeId, null, isNight, false);
    }

    public static ThemeAssetResolver forExternal(String themeId, File externalDir, boolean isNight) {
        return new ThemeAssetResolver(themeId, externalDir, isNight, true);
    }

    public ThemeAssetResolver(String themeId, File externalDir, boolean isNight) {
        this(themeId, externalDir, isNight, externalDir != null);
    }

    public ThemeAssetResolver(String themeId, File externalDir, boolean isNight, boolean isExternal) {
        this.mThemeId = themeId != null ? themeId : "";
        this.mExternalDir = isExternal ? externalDir : null;
        this.mIsNight = isNight;
        this.mIsExternal = isExternal;
    }

    public static void clearIconCache() {
        sIconCache.evictAll();
    }

    public boolean hasSceneBackground(String sceneKey) {
        if (!mIsExternal || mExternalDir == null || !mExternalDir.isDirectory()
                || sceneKey == null || sceneKey.trim().isEmpty()) {
            return false;
        }
        String prefix = ("bg_" + sceneKey.trim()).toLowerCase(Locale.ROOT);
        File[] files = mExternalDir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f == null || !f.isFile() || f.length() <= 0) continue;
            String name = f.getName();
            if (!isSupportedImageName(name)) continue;
            int dot = name.lastIndexOf('.');
            String base = (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
            if (base.equals(prefix) || base.startsWith(prefix + "_")) {
                return true;
            }
        }
        return false;
    }

    public BgSource resolveBackground(Context ctx, String sceneKey, boolean isLandscape) {
        String scene = (sceneKey == null || sceneKey.trim().isEmpty()) ? "login" : sceneKey.trim();
        String orient = isLandscape ? "landscape" : "portrait";
        String otherOrient = isLandscape ? "portrait" : "landscape";

        String[] baseNames = buildBgSearchOrder(scene, orient, otherOrient, mIsNight);

        if (mIsExternal) {
            if (mExternalDir != null && mExternalDir.isDirectory()) {
                File hit = findFirstFileByBases(mExternalDir, baseNames);
                if (hit != null) {
                    String key = "file:" + hit.getAbsolutePath() + "@" + hit.lastModified() + "@" + hit.length();
                    return new BgSource(key, hit, null);
                }
            }
            return null;
        }

        if (ctx != null) {
            String hitAsset = findFirstAssetByBases(ctx, BUILTIN_THEME_ROOT, baseNames);
            if (hitAsset != null) {
                return new BgSource("asset:" + hitAsset, null, hitAsset);
            }
        }
        return null;
    }

    /**
     * 按图标 Key 高清加载自定义小图（2x 超采样 + 双线性过滤，彻底消除锯齿与糊图）
     * 自定义主题与内置主题严格隔离，未命中返回 null，由上层使用纯矢量图标。
     */
    public Bitmap resolveIcon(Context ctx, String iconKey, int displayPx) {
        if (ctx == null || iconKey == null || iconKey.trim().isEmpty()) return null;
        String keyName = iconKey.trim();
        int targetPx = Math.max(MIN_ICON_SUPERSAMPLE_PX, displayPx * 2);

        String[] bases = mIsNight
                ? new String[]{keyName + "_night", keyName}
                : new String[]{keyName, keyName + "_night"};

        if (mIsExternal) {
            if (mExternalDir != null && mExternalDir.isDirectory()) {
                File iconsDir = new File(mExternalDir, "icons");
                File hit = findFirstFileByBases(iconsDir, bases);
                if (hit != null) {
                    String cacheKey = mThemeId + "|file:" + hit.getAbsolutePath()
                            + "@" + hit.lastModified() + "@" + hit.length() + "@" + targetPx;
                    Bitmap cached = sIconCache.get(cacheKey);
                    if (cached != null && !cached.isRecycled()) return cached;

                    Bitmap decoded = decodeHighQualityFile(hit, targetPx);
                    if (decoded != null) {
                        sIconCache.put(cacheKey, decoded);
                        return decoded;
                    }
                }
            }
            return null;
        }

        String hitAsset = findFirstAssetByBases(ctx, BUILTIN_THEME_ROOT + "icons/", bases);
        if (hitAsset != null) {
            String cacheKey = "builtin|asset:" + hitAsset + "@" + targetPx;
            Bitmap cached = sIconCache.get(cacheKey);
            if (cached != null && !cached.isRecycled()) return cached;

            Bitmap decoded = decodeHighQualityAsset(ctx, hitAsset, targetPx);
            if (decoded != null) {
                sIconCache.put(cacheKey, decoded);
                return decoded;
            }
        }
        return null;
    }

    public boolean hasAnyCustomBackground() {
        if (!mIsExternal || mExternalDir == null || !mExternalDir.isDirectory()) return false;
        File[] files = mExternalDir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f == null || !f.isFile() || f.length() <= 0) continue;
            String name = f.getName();
            if (isSupportedImageName(name) && name.toLowerCase(Locale.ROOT).startsWith("bg_")) {
                return true;
            }
        }
        return false;
    }

    public boolean hasAnyCustomIcon() {
        if (!mIsExternal || mExternalDir == null || !mExternalDir.isDirectory()) return false;
        File iconsDir = new File(mExternalDir, "icons");
        if (!iconsDir.isDirectory()) return false;
        File[] files = iconsDir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f != null && f.isFile() && f.length() > 0 && isSupportedImageName(f.getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSupportedImageName(String name) {
        if (name == null || name.isEmpty() || name.startsWith(".")) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : IMAGE_EXTS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    private static String[] buildBgSearchOrder(String scene, String orient, String otherOrient, boolean isNight) {
        if (isNight) {
            return new String[]{
                    "bg_" + scene + "_" + orient + "_night",
                    "bg_" + scene + "_" + orient,
                    "bg_" + scene + "_night",
                    "bg_" + scene,
                    "bg_global_" + orient + "_night",
                    "bg_global_" + orient,
                    "bg_global_night",
                    "bg_global",
                    "bg_" + scene + "_" + otherOrient + "_night",
                    "bg_" + scene + "_" + otherOrient,
                    "bg_global_" + otherOrient + "_night",
                    "bg_global_" + otherOrient
            };
        }
        return new String[]{
                "bg_" + scene + "_" + orient,
                "bg_" + scene,
                "bg_global_" + orient,
                "bg_global",
                "bg_" + scene + "_" + otherOrient,
                "bg_global_" + otherOrient,
                "bg_" + scene + "_" + orient + "_night",
                "bg_global_" + orient + "_night"
        };
    }

    private static File findFirstFileByBases(File dir, String[] bases) {
        if (dir == null || !dir.isDirectory()) return null;
        for (String base : bases) {
            for (String ext : IMAGE_EXTS) {
                File f = new File(dir, base + ext);
                if (f.isFile() && f.length() > 0) return f;
            }
        }
        return null;
    }

    private static String findFirstAssetByBases(Context ctx, String prefix, String[] bases) {
        for (String base : bases) {
            for (String ext : IMAGE_EXTS) {
                String path = prefix + base + ext;
                if (assetExists(ctx, path)) return path;
            }
        }
        return null;
    }

    private static boolean assetExists(Context ctx, String path) {
        Boolean cached = sAssetExistCache.get(path);
        if (cached != null) return cached;
        boolean exists = false;
        try (InputStream is = PatchAssetHelper.openStream(ctx, path)) {
            exists = (is != null);
        } catch (Throwable ignored) {}
        sAssetExistCache.put(path, exists);
        return exists;
    }

    private static Bitmap decodeHighQualityFile(File file, int targetMaxSide) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calcSafePreSample(opts.outWidth, opts.outHeight, targetMaxSide);
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap raw = BitmapFactory.decodeFile(file.getAbsolutePath(), decodeOpts);
            return smoothDownscaleIfNeeded(raw, targetMaxSide);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeHighQualityAsset(Context ctx, String assetPath, int targetMaxSide) {
        try (InputStream is = PatchAssetHelper.openStream(ctx, assetPath)) {
            if (is == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] rawBytes = bos.toByteArray();

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calcSafePreSample(opts.outWidth, opts.outHeight, targetMaxSide);
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap raw = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, decodeOpts);
            return smoothDownscaleIfNeeded(raw, targetMaxSide);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int calcSafePreSample(int w, int h, int targetMaxSide) {
        int s = 1;
        int minAllowed = targetMaxSide * 2;
        while ((w / (s * 2)) >= minAllowed && (h / (s * 2)) >= minAllowed) {
            s *= 2;
        }
        return s;
    }

    private static Bitmap smoothDownscaleIfNeeded(Bitmap raw, int targetMaxSide) {
        if (raw == null) return null;
        int w = raw.getWidth();
        int h = raw.getHeight();
        int maxDim = Math.max(w, h);
        if (maxDim <= targetMaxSide) {
            return raw;
        }
        float ratio = targetMaxSide / (float) maxDim;
        int dstW = Math.max(1, Math.round(w * ratio));
        int dstH = Math.max(1, Math.round(h * ratio));
        Bitmap scaled = Bitmap.createScaledBitmap(raw, dstW, dstH, true);
        if (scaled != raw) {
            raw.recycle();
        }
        return scaled;
    }
}