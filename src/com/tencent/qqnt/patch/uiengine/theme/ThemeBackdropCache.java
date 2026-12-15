package com.tencent.qqnt.patch.uiengine.theme;

import android.graphics.Bitmap;
import android.util.LruCache;

/**
 * 全局背景原图与模糊底图缓存：
 * 多页面切换（如登录页 / 聊天页 / 主页）及横竖屏切回时 0ms 命中秒出，杜绝闪烁。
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

    // 最多缓存 3 组（例如：竖屏登录 + 横屏登录 + 聊天页），内存占用可控
    private static final LruCache<String, BackdropPair> sCache = new LruCache<String, BackdropPair>(3) {
        @Override
        protected int sizeOf(String key, BackdropPair value) {
            return 1;
        }
    };

    private ThemeBackdropCache() {}

    public static BackdropPair get(String key) {
        if (key == null || key.isEmpty()) return null;
        BackdropPair pair = sCache.get(key);
        return (pair != null && pair.isValid()) ? pair : null;
    }

    public static void put(String key, Bitmap fullBitmap, Bitmap blurredBitmap) {
        if (key == null || key.isEmpty() || blurredBitmap == null || blurredBitmap.isRecycled()) return;
        sCache.put(key, new BackdropPair(fullBitmap, blurredBitmap));
    }

    public static void clear() {
        sCache.evictAll();
    }
}