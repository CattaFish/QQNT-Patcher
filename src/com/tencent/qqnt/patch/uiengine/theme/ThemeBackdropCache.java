package com.tencent.qqnt.patch.uiengine.theme;

import android.graphics.Bitmap;
import android.util.LruCache;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全局背景原图与模糊底图缓存：
 * 多页面切换（如登录页 / 注册页 / 聊天页 / 弹窗）及横竖屏切回时 0ms 命中秒出，杜绝闪烁。
 * 注意：缓存中的 Bitmap 由 LruCache 托管，调用方严禁手动 recycle()。
 */
public final class ThemeBackdropCache {

    public static final class BackdropPair {
        public final Bitmap fullBitmap;
        public final Bitmap blurredBitmap;

        public BackdropPair(Bitmap fullBitmap, Bitmap blurredBitmap) {
            this.fullBitmap = fullBitmap;
            this.blurredBitmap = blurredBitmap;
        }

        public boolean isValid() {
            boolean fullOk = (fullBitmap == null || !fullBitmap.isRecycled());
            boolean blurOk = (blurredBitmap != null && !blurredBitmap.isRecycled());
            return fullOk && blurOk;
        }
    }

    private static final LruCache<String, BackdropPair> sCache = new LruCache<String, BackdropPair>(3) {
        @Override
        protected int sizeOf(String key, BackdropPair value) {
            return 1;
        }
    };

    private static final Map<String, BackdropPair> sLatestBySceneOrient = new ConcurrentHashMap<>();

    private ThemeBackdropCache() {}

    public static BackdropPair get(String key) {
        if (key == null || key.isEmpty()) return null;
        BackdropPair pair = sCache.get(key);
        return (pair != null && pair.isValid()) ? pair : null;
    }

    public static void put(String key, Bitmap fullBitmap, Bitmap blurredBitmap) {
        put(key, null, false, fullBitmap, blurredBitmap);
    }

    public static void put(String key, String sceneKey, boolean isLandscape, Bitmap fullBitmap, Bitmap blurredBitmap) {
        if (key == null || key.isEmpty() || blurredBitmap == null || blurredBitmap.isRecycled()) return;
        BackdropPair pair = new BackdropPair(fullBitmap, blurredBitmap);
        sCache.put(key, pair);
        if (sceneKey != null && !sceneKey.isEmpty()) {
            sLatestBySceneOrient.put(sceneOrientKey(sceneKey, isLandscape), pair);
        }
    }

    public static BackdropPair getLatest(String sceneKey, boolean isLandscape) {
        if (sceneKey == null || sceneKey.isEmpty()) return null;
        BackdropPair hit = sLatestBySceneOrient.get(sceneOrientKey(sceneKey, isLandscape));
        if (hit != null && hit.isValid()) return hit;
        BackdropPair fallback = sLatestBySceneOrient.get(sceneOrientKey(sceneKey, !isLandscape));
        return (fallback != null && fallback.isValid()) ? fallback : null;
    }

    public static void clear() {
        sCache.evictAll();
        sLatestBySceneOrient.clear();
    }

    private static String sceneOrientKey(String sceneKey, boolean isLandscape) {
        return sceneKey + "|" + (isLandscape ? "L" : "P");
    }
}