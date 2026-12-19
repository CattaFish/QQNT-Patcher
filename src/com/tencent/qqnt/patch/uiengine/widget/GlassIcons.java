package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

/**
 * 共享液态玻璃矢量图标与返回箭头（统一提供固有宽高，防止 wrap_content 下塌缩为 1x1）。
 */
public final class GlassIcons {

    private GlassIcons() {}

    public static final class CheckMarkDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final int mSizePx;

        public CheckMarkDrawable(int color, int sizePx) {
            this.mSizePx = Math.max(1, sizePx);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setColor(color);
        }

        @Override public int getIntrinsicWidth() { return mSizePx; }
        @Override public int getIntrinsicHeight() { return mSizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float ox = b.left + (w - s) * 0.5f;
            float oy = b.top + (h - s) * 0.5f;
            mPaint.setStrokeWidth(Math.max(2.4f, s * 0.135f));
            mPath.reset();
            mPath.moveTo(ox + s * 0.16f, oy + s * 0.52f);
            mPath.lineTo(ox + s * 0.40f, oy + s * 0.76f);
            mPath.lineTo(ox + s * 0.86f, oy + s * 0.26f);
            canvas.drawPath(mPath, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    public static final class MinusCircleDrawable extends Drawable {
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mSizePx;

        public MinusCircleDrawable(Context ctx, UiTheme theme, int sizePx) {
            this.mSizePx = Math.max(1, sizePx);
            float edgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
            int dc = theme.dangerColor;
            int r = Color.red(dc);
            int g = Color.green(dc);
            int b = Color.blue(dc);
            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(Color.argb(theme.isNight ? 92 : 36, r, g, b));
            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeWidth(edgePx);
            mStrokePaint.setColor(Color.argb(theme.isNight ? 150 : 140,
                    Math.min(255, r + 24), Math.min(255, g + 68), Math.min(255, b + 70)));
            mBarPaint.setStyle(Paint.Style.STROKE);
            mBarPaint.setStrokeCap(Paint.Cap.ROUND);
            mBarPaint.setColor(theme.isNight ? Color.argb(245, 255, 240, 238) : dc);
        }

        @Override public int getIntrinsicWidth() { return mSizePx; }
        @Override public int getIntrinsicHeight() { return mSizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float r = s * 0.45f;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, r, mFillPaint);
            canvas.drawCircle(cx, cy, r - mStrokePaint.getStrokeWidth() * 0.5f, mStrokePaint);
            mBarPaint.setStrokeWidth(Math.max(2f, r * 0.20f));
            float halfBar = r * 0.44f;
            canvas.drawLine(cx - halfBar, cy, cx + halfBar, cy, mBarPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mFillPaint.setAlpha(alpha);
            mStrokePaint.setAlpha(alpha);
            mBarPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            mFillPaint.setColorFilter(cf);
            mStrokePaint.setColorFilter(cf);
            mBarPaint.setColorFilter(cf);
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    public static final class PlusCircleDrawable extends Drawable {
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mPlusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mSizePx;

        public PlusCircleDrawable(Context ctx, UiTheme theme, int sizePx) {
            this.mSizePx = Math.max(1, sizePx);
            float edgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(theme.isNight ? Color.argb(38, 255, 255, 255) : Color.argb(22, 24, 34, 52));
            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeWidth(edgePx);
            mStrokePaint.setColor(theme.glassEdgeColor);
            mPlusPaint.setStyle(Paint.Style.STROKE);
            mPlusPaint.setStrokeCap(Paint.Cap.ROUND);
            mPlusPaint.setColor(theme.textPrimary);
        }

        @Override public int getIntrinsicWidth() { return mSizePx; }
        @Override public int getIntrinsicHeight() { return mSizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float r = s * 0.46f;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, r, mFillPaint);
            canvas.drawCircle(cx, cy, r - mStrokePaint.getStrokeWidth() * 0.5f, mStrokePaint);
            mPlusPaint.setStrokeWidth(Math.max(2f, r * 0.12f));
            float half = r * 0.40f;
            canvas.drawLine(cx - half, cy, cx + half, cy, mPlusPaint);
            canvas.drawLine(cx, cy - half, cx, cy + half, mPlusPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mFillPaint.setAlpha(alpha);
            mStrokePaint.setAlpha(alpha);
            mPlusPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            mFillPaint.setColorFilter(cf);
            mStrokePaint.setColorFilter(cf);
            mPlusPaint.setColorFilter(cf);
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    public static final class BackChevronView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        public BackChevronView(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setColor(color);
        }

        public void setColor(int color) {
            if (mPaint.getColor() != color) {
                mPaint.setColor(color);
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float ox = (w - s) * 0.5f;
            float oy = (h - s) * 0.5f;
            mPaint.setStrokeWidth(Math.max(2.2f, s * 0.105f));
            mPath.reset();
            mPath.moveTo(ox + s * 0.62f, oy + s * 0.24f);
            mPath.lineTo(ox + s * 0.35f, oy + s * 0.50f);
            mPath.lineTo(ox + s * 0.62f, oy + s * 0.76f);
            canvas.drawPath(mPath, mPaint);
        }
    }
}