package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.BackdropStageView;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

/**
 * 登录与注册页共享顶部栏构建器：
 * 左侧 40dp 液态玻璃返回圆键（支持原位栈深强制展示） + 右侧可选辅助胶囊按钮。
 */
final class LoginTopBarBuilder {

    private static final String TAG = "LoginTopBar";

    private FrameLayout mBackCircleBtn;
    private ImageView mBackCustomIv;
    private BackChevronView mBackIconView;
    private TextView mTopRightGlassBtn;

    View build(
            Context ctx,
            Activity activity,
            int statusH,
            final View nativeBack,
            final TextView nativeRight,
            boolean forceShowBack
    ) {
        final boolean nativeBackVisible = (nativeBack != null && nativeBack.getVisibility() == View.VISIBLE);
        boolean showBack = nativeBackVisible || forceShowBack;
        String rightLabel = (nativeRight != null && nativeRight.getVisibility() == View.VISIBLE && nativeRight.getText() != null)
                ? nativeRight.getText().toString().trim()
                : "";
        boolean showRight = !rightLabel.isEmpty();

        if (!showBack && !showRight) {
            return null;
        }

        FrameLayout bar = new FrameLayout(ctx);
        UiDsl.disableClipping(bar);
        int padH = UiDsl.dp(ctx, 16f);
        bar.setPadding(padH, statusH + UiDsl.dp(ctx, 10f), padH, UiDsl.dp(ctx, 6f));

        if (showBack) {
            int btnSize = UiDsl.dp(ctx, 40f);
            mBackCircleBtn = new FrameLayout(ctx);
            int iconPad = UiDsl.dp(ctx, 9f);
            mBackCircleBtn.setPadding(iconPad, iconPad, iconPad, iconPad);

            mBackCustomIv = new ImageView(ctx);
            mBackCustomIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mBackCustomIv.setVisibility(View.GONE);
            mBackCircleBtn.addView(mBackCustomIv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            mBackIconView = new BackChevronView(ctx, Color.WHITE);
            mBackCircleBtn.addView(mBackIconView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            PressMotion.attach(mBackCircleBtn, PressMotion.SCALE_BOTTOM_BTN);
            mBackCircleBtn.setOnClickListener(v -> {
                try {
                    if (nativeBackVisible && nativeBack.hasOnClickListeners()) {
                        nativeBack.performClick();
                    } else {
                        activity.onBackPressed();
                    }
                } catch (Throwable t) {
                    PLog.e(TAG, "返回按钮透传异常", t);
                    if (t instanceof Error) throw (Error) t;
                    activity.onBackPressed();
                }
            });

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(btnSize, btnSize);
            lp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            bar.addView(mBackCircleBtn, lp);
        }

        if (showRight) {
            mTopRightGlassBtn = new TextView(ctx);
            mTopRightGlassBtn.setText(rightLabel);
            mTopRightGlassBtn.setTextSize(12.5f);
            mTopRightGlassBtn.setSingleLine(true);
            mTopRightGlassBtn.setEllipsize(TextUtils.TruncateAt.END);
            mTopRightGlassBtn.setGravity(Gravity.CENTER);
            int ph = UiDsl.dp(ctx, 14f);
            mTopRightGlassBtn.setPadding(ph, 0, ph, 0);
            PressMotion.attach(mTopRightGlassBtn, PressMotion.SCALE_PILL);
            mTopRightGlassBtn.setOnClickListener(v -> {
                try {
                    nativeRight.performClick();
                } catch (Throwable t) {
                    PLog.e(TAG, "顶部右侧辅助按钮透传异常", t);
                    if (t instanceof Error) throw (Error) t;
                }
            });

            FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 36f));
            rlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            bar.addView(mTopRightGlassBtn, rlp);
        }

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.TOP;
        bar.setLayoutParams(barLp);
        return bar;
    }

    boolean hasBackButton() {
        return mBackCircleBtn != null && mBackCircleBtn.getVisibility() == View.VISIBLE;
    }

    String getTopRightLabel() {
        if (mTopRightGlassBtn == null || mTopRightGlassBtn.getVisibility() != View.VISIBLE) return "";
        CharSequence cs = mTopRightGlassBtn.getText();
        return cs != null ? cs.toString().trim() : "";
    }

    void applyTransitionFrom(boolean prevHasBack, String prevRightLabel, long durationMs) {
        cancelTransitionAnim();
        PathInterpolator interp = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

        if (mBackCircleBtn != null && !prevHasBack) {
            mBackCircleBtn.setAlpha(0f);
            mBackCircleBtn.animate()
                    .alpha(1f)
                    .setDuration(durationMs)
                    .setInterpolator(interp)
                    .start();
        }
        if (mTopRightGlassBtn != null) {
            String curLabel = getTopRightLabel();
            if (!TextUtils.equals(prevRightLabel, curLabel)) {
                mTopRightGlassBtn.setAlpha(0f);
                mTopRightGlassBtn.animate()
                        .alpha(1f)
                        .setDuration(durationMs)
                        .setInterpolator(interp)
                        .start();
            }
        }
    }

    void cancelTransitionAnim() {
        if (mBackCircleBtn != null) {
            mBackCircleBtn.animate().cancel();
            mBackCircleBtn.setAlpha(1f);
        }
        if (mTopRightGlassBtn != null) {
            mTopRightGlassBtn.animate().cancel();
            mTopRightGlassBtn.setAlpha(1f);
        }
    }

    void applyTheme(Context ctx, BackdropStageView backdrop, UiTheme theme) {
        if (mBackCircleBtn != null) {
            mBackCircleBtn.setBackground(new LiquidGlassDrawable(ctx, backdrop, mBackCircleBtn, theme, 0f, true));
            refreshBackButtonIcon(ctx, theme);
        }
        if (mTopRightGlassBtn != null) {
            mTopRightGlassBtn.setBackground(new LiquidGlassDrawable(ctx, backdrop, mTopRightGlassBtn, theme, 999f, false));
            mTopRightGlassBtn.setTextColor(theme.textPrimary);
        }
    }

    void invalidate() {
        if (mBackCircleBtn != null) mBackCircleBtn.invalidate();
        if (mTopRightGlassBtn != null) mTopRightGlassBtn.invalidate();
    }

    void reset() {
        cancelTransitionAnim();
        mBackCircleBtn = null;
        mBackCustomIv = null;
        mBackIconView = null;
        mTopRightGlassBtn = null;
    }

    private void refreshBackButtonIcon(Context ctx, UiTheme theme) {
        if (mBackCircleBtn == null || mBackCustomIv == null || mBackIconView == null) return;
        Bitmap customBack = theme.resolveIcon(ctx, "ic_back", UiDsl.dp(ctx, 26f));
        if (customBack != null && !customBack.isRecycled()) {
            int pad = UiDsl.dp(ctx, 8f);
            mBackCircleBtn.setPadding(pad, pad, pad, pad);
            mBackCustomIv.setImageBitmap(customBack);
            if (theme.tintCustomIcons) {
                mBackCustomIv.setColorFilter(theme.textPrimary);
            } else {
                mBackCustomIv.clearColorFilter();
            }
            mBackCustomIv.setVisibility(View.VISIBLE);
            mBackIconView.setVisibility(View.GONE);
        } else {
            int pad = UiDsl.dp(ctx, 9f);
            mBackCircleBtn.setPadding(pad, pad, pad, pad);
            mBackCustomIv.setImageDrawable(null);
            mBackCustomIv.setVisibility(View.GONE);
            mBackIconView.setColor(theme.textPrimary);
            mBackIconView.setVisibility(View.VISIBLE);
        }
    }

    private static final class BackChevronView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        BackChevronView(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setColor(color);
        }

        void setColor(int color) {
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

            float xRight = ox + s * 0.62f;
            float xLeft = ox + s * 0.35f;
            float yTop = oy + s * 0.24f;
            float yMid = oy + s * 0.50f;
            float yBot = oy + s * 0.76f;

            mPath.reset();
            mPath.moveTo(xRight, yTop);
            mPath.lineTo(xLeft, yMid);
            mPath.lineTo(xRight, yBot);
            canvas.drawPath(mPath, mPaint);
        }
    }
}