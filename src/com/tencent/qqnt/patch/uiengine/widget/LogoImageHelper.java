package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.CustomIconHelper;

import java.io.File;

/**
 * 顶部图标加载器：优先读主题自定义 login_logo，否则同步 Zzz 当前桌面图标；
 * 若图标外圈为打包补出的纯白底，自动边缘泛洪去白，满铺彩色图标则裁圆角保留。
 */
public final class LogoImageHelper {

    private LogoImageHelper() {}

    public static Bitmap loadLoginLogo(Context ctx, UiTheme theme) {
        if (ctx == null) return null;
        Bitmap raw = null;
        boolean isCustomFile = false;

        File customFile = theme != null ? theme.loginLogoFile : null;
        if (customFile != null && customFile.isFile()) {
            try {
                raw = BitmapFactory.decodeFile(customFile.getAbsolutePath());
                isCustomFile = (raw != null);
            } catch (Throwable ignored) {}
        }
        if (raw == null) {
            raw = CustomIconHelper.getCurrentIconBitmap(ctx);
        }
        if (raw == null) {
            try {
                Drawable d = ctx.getPackageManager().getApplicationIcon(ctx.getApplicationInfo());
                raw = drawableToBitmap(d);
            } catch (Throwable ignored) {}
        }
        if (raw == null) return null;

        if (isCustomFile) {
            return raw;
        }
        Bitmap stripped = stripOuterWhiteBackground(raw);
        if (stripped != raw) {
            return stripped;
        }
        return makeRoundedBitmap(raw, UiDsl.dp(ctx, 18f));
    }

    private static Bitmap stripOuterWhiteBackground(Bitmap src) {
        if (src == null || src.getWidth() < 16 || src.getHeight() < 16) return src;
        try {
            int maxDim = 256;
            int w = src.getWidth();
            int h = src.getHeight();
            Bitmap work;
            if (w > maxDim || h > maxDim) {
                float scale = maxDim / (float) Math.max(w, h);
                work = Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
            } else {
                work = src.copy(Bitmap.Config.ARGB_8888, false);
            }
            if (work == null) return src;
            int ww = work.getWidth();
            int hh = work.getHeight();
            int[] px = new int[ww * hh];
            work.getPixels(px, 0, ww, 0, 0, ww, hh);
            if (work != src) work.recycle();

            int[] corners = new int[]{0, ww - 1, (hh - 1) * ww, hh * ww - 1};
            for (int idx : corners) {
                if (!isNearWhiteOpaque(px[idx], 240)) return src;
            }

            boolean[] visited = new boolean[ww * hh];
            int[] queue = new int[ww * hh];
            int head = 0, tail = 0;

            for (int x = 0; x < ww; x++) {
                int top = x;
                int bot = (hh - 1) * ww + x;
                if (isNearWhiteOpaque(px[top], 236)) { visited[top] = true; queue[tail++] = top; }
                if (!visited[bot] && isNearWhiteOpaque(px[bot], 236)) { visited[bot] = true; queue[tail++] = bot; }
            }
            for (int y = 1; y < hh - 1; y++) {
                int left = y * ww;
                int right = y * ww + (ww - 1);
                if (!visited[left] && isNearWhiteOpaque(px[left], 236)) { visited[left] = true; queue[tail++] = left; }
                if (!visited[right] && isNearWhiteOpaque(px[right], 236)) { visited[right] = true; queue[tail++] = right; }
            }

            int cleared = 0;
            while (head < tail) {
                int cur = queue[head++];
                px[cur] = 0;
                cleared++;
                int cx = cur % ww;
                int cy = cur / ww;
                if (cx > 0 && !visited[cur - 1] && isNearWhiteOpaque(px[cur - 1], 230)) { visited[cur - 1] = true; queue[tail++] = cur - 1; }
                if (cx + 1 < ww && !visited[cur + 1] && isNearWhiteOpaque(px[cur + 1], 230)) { visited[cur + 1] = true; queue[tail++] = cur + 1; }
                if (cy > 0 && !visited[cur - ww] && isNearWhiteOpaque(px[cur - ww], 230)) { visited[cur - ww] = true; queue[tail++] = cur - ww; }
                if (cy + 1 < hh && !visited[cur + ww] && isNearWhiteOpaque(px[cur + ww], 230)) { visited[cur + ww] = true; queue[tail++] = cur + ww; }
            }

            if (cleared < (ww * hh) / 20 || cleared > (ww * hh) * 95 / 100) {
                return src;
            }

            int minX = ww, minY = hh, maxX = -1, maxY = -1;
            for (int y = 0; y < hh; y++) {
                int row = y * ww;
                for (int x = 0; x < ww; x++) {
                    int idx = row + x;
                    int c = px[idx];
                    if ((c >>> 24) == 0) continue;
                    boolean nearCleared = (x > 0 && visited[idx - 1])
                            || (x + 1 < ww && visited[idx + 1])
                            || (y > 0 && visited[idx - ww])
                            || (y + 1 < hh && visited[idx + ww]);
                    if (nearCleared && isNearWhiteOpaque(c, 200)) {
                        int lum = (((c >> 16) & 0xFF) + ((c >> 8) & 0xFF) + (c & 0xFF)) / 3;
                        int newA = Math.max(0, Math.min(255, (245 - lum) * 5));
                        px[idx] = (newA << 24) | (c & 0x00FFFFFF);
                        if (newA < 16) continue;
                    }
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
            if (maxX <= minX || maxY <= minY) return src;

            Bitmap cleaned = Bitmap.createBitmap(px, ww, hh, Bitmap.Config.ARGB_8888);
            int bw = maxX - minX + 1;
            int bh = maxY - minY + 1;
            int size = Math.max(bw, bh);
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            int left = (size - bw) / 2;
            int top = (size - bh) / 2;
            canvas.drawBitmap(cleaned, new Rect(minX, minY, maxX + 1, maxY + 1),
                    new Rect(left, top, left + bw, top + bh), new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            cleaned.recycle();
            return out;
        } catch (Throwable ignored) {
            return src;
        }
    }

    private static boolean isNearWhiteOpaque(int argb, int threshold) {
        if (((argb >>> 24) & 0xFF) < 220) return false;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return r >= threshold && g >= threshold && b >= threshold;
    }

    private static Bitmap makeRoundedBitmap(Bitmap src, int radiusPx) {
        int size = Math.min(src.getWidth(), src.getHeight());
        Bitmap squared = Bitmap.createBitmap(src, (src.getWidth() - size) / 2, (src.getHeight() - size) / 2, size, size);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Rect rect = new Rect(0, 0, size, size);
        c.drawRoundRect(new RectF(rect), radiusPx, radiusPx, p);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        c.drawBitmap(squared, rect, rect, p);
        if (squared != src) squared.recycle();
        return out;
    }

    private static Bitmap drawableToBitmap(Drawable d) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
            return ((BitmapDrawable) d).getBitmap();
        }
        int w = Math.max(d.getIntrinsicWidth(), 160);
        int h = Math.max(d.getIntrinsicHeight(), 160);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return bmp;
    }
}