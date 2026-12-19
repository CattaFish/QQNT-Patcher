package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.PLog;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 登录页顶部头像加载器：
 * - 支持通过主题包 icons/ic_logo.* 自定义默认头像（未提供时回退 QQ 原生企鹅圆形头像）
 * - 输入有效 QQ 号时异步拉取官方高清头像并内存缓存（LruCache），零主线程阻塞
 */
public final class LogoImageHelper {

    private static final String TAG = "LoginAvatar";
    private static final int AVATAR_OUTPUT_PX = 256;

    private static final LruCache<String, Bitmap> sAvatarCache = new LruCache<String, Bitmap>(16) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };

    private static final Map<Bitmap, Bitmap> sCustomLogoCircles =
            Collections.synchronizedMap(new WeakHashMap<Bitmap, Bitmap>());

    private static final ExecutorService sNetPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ZzzUi-Avatar");
        t.setDaemon(true);
        return t;
    });

    private static volatile Bitmap sDefaultPenguinCircle = null;

    public interface AvatarCallback {
        void onResult(String uin, Bitmap circleBitmap);
    }

    private LogoImageHelper() {}

    /**
     * 优先加载当前主题包 icons/ic_logo.*（裁为圆形并按源图弱引用缓存），未提供时回退默认 QQ 企鹅头像。
     */
    public static Bitmap loadDefaultLogoAvatar(Context ctx, UiTheme theme) {
        if (ctx != null && theme != null) {
            try {
                Bitmap rawIcon = theme.resolveIcon(ctx, "ic_logo", AVATAR_OUTPUT_PX);
                if (rawIcon != null && !rawIcon.isRecycled()) {
                    Bitmap cachedCircle = sCustomLogoCircles.get(rawIcon);
                    if (cachedCircle != null && !cachedCircle.isRecycled()) {
                        return cachedCircle;
                    }
                    Bitmap circle = makeCircleBitmap(rawIcon, AVATAR_OUTPUT_PX);
                    sCustomLogoCircles.put(rawIcon, circle);
                    return circle;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "加载自定义 ic_logo 异常: " + t.getMessage());
            }
        }
        return loadDefaultPenguinAvatar(ctx);
    }

    /**
     * 获取默认原生 QQ 企鹅圆形头像（直接读取 applicationInfo 原生图标，不受别名换图标影响）
     */
    public static Bitmap loadDefaultPenguinAvatar(Context ctx) {
        Bitmap cached = sDefaultPenguinCircle;
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        if (ctx == null) return null;
        try {
            Drawable d = ctx.getPackageManager().getApplicationIcon(ctx.getApplicationInfo());
            Bitmap raw = drawableToBitmap(d);
            if (raw != null) {
                Bitmap circle = makeCircleBitmap(raw, AVATAR_OUTPUT_PX);
                if (raw != circle && !(d instanceof BitmapDrawable)) {
                    raw.recycle();
                }
                sDefaultPenguinCircle = circle;
                return circle;
            }
        } catch (Throwable t) {
            PLog.w(TAG, "加载默认企鹅头像异常: " + t.getMessage());
        }
        return null;
    }

    public static boolean isValidQqNumber(String text) {
        if (text == null) return false;
        int len = text.length();
        if (len < 5 || len > 12) return false;
        if (text.charAt(0) == '0') return false;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public static Bitmap getCachedQqAvatar(String uin) {
        if (uin == null || uin.isEmpty()) return null;
        Bitmap bmp = sAvatarCache.get(uin);
        return (bmp != null && !bmp.isRecycled()) ? bmp : null;
    }

    public static void loadQqAvatarAsync(final String uin, final AvatarCallback callback) {
        if (callback == null || !isValidQqNumber(uin)) return;

        Bitmap cached = getCachedQqAvatar(uin);
        if (cached != null) {
            AppContext.runOnUIThread(() -> callback.onResult(uin, cached));
            return;
        }

        sNetPool.execute(() -> {
            Bitmap result = fetchQqAvatarCircle(uin);
            if (result != null) {
                sAvatarCache.put(uin, result);
            }
            final Bitmap finalBmp = result;
            AppContext.runOnUIThread(() -> callback.onResult(uin, finalBmp));
        });
    }

    private static Bitmap fetchQqAvatarCircle(String uin) {
        String[] urls = new String[]{
                "https://q1.qlogo.cn/g?b=qq&nk=" + uin + "&s=640",
                "https://q2.qlogo.cn/headimg_dl?dst_uin=" + uin + "&spec=640"
        };
        for (String endpoint : urls) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(endpoint);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(4500);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)");

                if (conn.getResponseCode() == 200) {
                    try (InputStream is = conn.getInputStream()) {
                        Bitmap raw = BitmapFactory.decodeStream(is);
                        if (raw != null && raw.getWidth() > 0 && raw.getHeight() > 0) {
                            Bitmap circle = makeCircleBitmap(raw, AVATAR_OUTPUT_PX);
                            if (raw != circle) raw.recycle();
                            return circle;
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    private static Bitmap makeCircleBitmap(Bitmap src, int targetSize) {
        int minSide = Math.min(src.getWidth(), src.getHeight());
        int srcLeft = (src.getWidth() - minSide) / 2;
        int srcTop = (src.getHeight() - minSide) / 2;
        int outSize = Math.min(minSide, targetSize);
        if (outSize < 64) outSize = targetSize;

        Bitmap out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        c.drawCircle(outSize * 0.5f, outSize * 0.5f, outSize * 0.5f, p);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        c.drawBitmap(src,
                new Rect(srcLeft, srcTop, srcLeft + minSide, srcTop + minSide),
                new Rect(0, 0, outSize, outSize),
                p);
        return out;
    }

    private static Bitmap drawableToBitmap(Drawable d) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
            return ((BitmapDrawable) d).getBitmap();
        }
        int w = Math.max(d.getIntrinsicWidth(), AVATAR_OUTPUT_PX);
        int h = Math.max(d.getIntrinsicHeight(), AVATAR_OUTPUT_PX);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return bmp;
    }
}