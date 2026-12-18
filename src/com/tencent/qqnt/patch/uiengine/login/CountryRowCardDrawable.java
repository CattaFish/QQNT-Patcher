package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

/**
 * 国家/区号列表行分组圆角玻璃背景 Drawable：
 * 支持 ALONE / TOP / MIDDLE / BOTTOM 四种分组位置圆角裁切、按压反馈与渐隐发丝分割线。
 */
final class CountryRowCardDrawable extends Drawable {

    static final int POS_ALONE = 0;
    static final int POS_TOP = 1;
    static final int POS_MIDDLE = 2;
    static final int POS_BOTTOM = 3;

    private final int mPosType;
    private final float mRadiusPx;
    private final float mStrokePx;
    private final float mHairlinePx;

    private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mDividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path mFillPath = new Path();
    private final Path mStrokePath = new Path();
    private final RectF mRectF = new RectF();
    private final float[] mRadii = new float[8];

    private boolean mPressed = false;
    private boolean mIsNight = false;
    private int mDividerWidth = -1;

    CountryRowCardDrawable(Context ctx, UiTheme theme, int posType) {
        this.mPosType = posType;
        this.mRadiusPx = UiDsl.dp(ctx, 16f);
        this.mStrokePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.85f);
        this.mHairlinePx = UiDsl.hairlinePx(ctx);

        mFillPaint.setStyle(Paint.Style.FILL);
        mPressPaint.setStyle(Paint.Style.FILL);
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setStrokeWidth(mStrokePx);
        mDividerPaint.setStyle(Paint.Style.FILL);

        applyTheme(theme);
    }

    void applyTheme(UiTheme theme) {
        if (theme == null) return;
        mIsNight = theme.isNight;
        mFillPaint.setColor(theme.inputBgColor);
        mStrokePaint.setColor(theme.inputStrokeColor);
        mPressPaint.setColor(theme.isNight ? Color.argb(36, 255, 255, 255) : Color.argb(24, 0, 0, 0));
        mDividerWidth = -1;
        invalidateSelf();
    }

    @Override
    public boolean isStateful() {
        return true;
    }

    @Override
    protected boolean onStateChange(int[] state) {
        boolean pressed = false;
        if (state != null) {
            for (int s : state) {
                if (s == android.R.attr.state_pressed) {
                    pressed = true;
                    break;
                }
            }
        }
        if (mPressed != pressed) {
            mPressed = pressed;
            invalidateSelf();
            return true;
        }
        return false;
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        rebuildPaths(bounds);
        updateDividerShader(bounds);
    }

    private void rebuildPaths(Rect b) {
        mFillPath.reset();
        mStrokePath.reset();
        if (b == null || b.width() <= 0 || b.height() <= 0) return;

        float rTop = (mPosType == POS_ALONE || mPosType == POS_TOP) ? mRadiusPx : 0f;
        float rBot = (mPosType == POS_ALONE || mPosType == POS_BOTTOM) ? mRadiusPx : 0f;

        mRadii[0] = rTop; mRadii[1] = rTop;
        mRadii[2] = rTop; mRadii[3] = rTop;
        mRadii[4] = rBot; mRadii[5] = rBot;
        mRadii[6] = rBot; mRadii[7] = rBot;

        mRectF.set(b);
        mFillPath.addRoundRect(mRectF, mRadii, Path.Direction.CW);

        float half = mStrokePx * 0.5f;
        float top = (mPosType == POS_ALONE || mPosType == POS_TOP) ? (b.top + half) : (b.top - mStrokePx);
        float bottom = (mPosType == POS_ALONE || mPosType == POS_BOTTOM) ? (b.bottom - half) : (b.bottom + mStrokePx);
        mRectF.set(b.left + half, top, b.right - half, bottom);
        mStrokePath.addRoundRect(mRectF, mRadii, Path.Direction.CW);
    }

    private void updateDividerShader(Rect b) {
        if (b == null || b.width() <= 0) return;
        if (mDividerWidth == b.width() && mDividerPaint.getShader() != null) return;
        mDividerWidth = b.width();

        int edge = mIsNight ? 0x00FFFFFF : 0x00182234;
        int mid = mIsNight ? Color.argb(56, 255, 255, 255) : Color.argb(38, 24, 34, 52);
        mDividerPaint.setShader(new LinearGradient(
                b.left, 0f, b.right, 0f,
                new int[]{ edge, mid, mid, edge },
                new float[]{ 0f, 0.08f, 0.92f, 1f },
                Shader.TileMode.CLAMP
        ));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;

        canvas.drawPath(mFillPath, mFillPaint);
        if (mPressed) {
            canvas.drawPath(mFillPath, mPressPaint);
        }
        canvas.drawPath(mStrokePath, mStrokePaint);

        if (mPosType == POS_TOP || mPosType == POS_MIDDLE) {
            if (mDividerPaint.getShader() == null) {
                updateDividerShader(b);
            }
            float inset = mRadiusPx * 0.85f;
            canvas.drawRect(b.left + inset, b.bottom - mHairlinePx, b.right - inset, b.bottom, mDividerPaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        mFillPaint.setAlpha(alpha);
        mStrokePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        mFillPaint.setColorFilter(colorFilter);
        mStrokePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}