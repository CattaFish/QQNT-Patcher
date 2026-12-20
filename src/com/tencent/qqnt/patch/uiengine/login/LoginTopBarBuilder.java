package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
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
import com.tencent.qqnt.patch.uiengine.widget.GlassIcons;
import com.tencent.qqnt.patch.uiengine.widget.GlassSupport;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

/**
 * 登录与注册页共享顶部栏构建器：
 * 左侧 40dp 液态玻璃返回圆键（支持原位栈深强制展示） + 右侧可选辅助胶囊按钮（兼容旧 TextView 与新版 LoginNavHelpButton 及红点）。
 */
final class LoginTopBarBuilder {

    private static final String TAG = "LoginTopBar";

    private FrameLayout mBackCircleBtn;
    private ImageView mBackCustomIv;
    private GlassIcons.BackChevronView mBackIconView;

    private FrameLayout mTopRightHost;
    private TextView mTopRightGlassBtn;
    private View mTopRightRedDot;
    private View mNativeRightBadge;

    View build(
            Context ctx,
            Activity activity,
            int statusH,
            final View nativeBack,
            final boolean nativeBackVisible,
            final View nativeRight,
            final boolean nativeRightVisible,
            boolean forceShowBack
    ) {
        boolean showBack = nativeBackVisible || forceShowBack;
        String rightLabel = nativeRightVisible
                ? LoginViewFinder.extractActionLabelAnyVisibility(nativeRight)
                : "";
        if (rightLabel.isEmpty() && nativeRightVisible && nativeRight != null
                && nativeRight.getClass().getName().endsWith("LoginNavHelpButton")) {
            rightLabel = "帮助";
        }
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

            mBackIconView = new GlassIcons.BackChevronView(ctx, Color.WHITE);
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
            mTopRightHost = new FrameLayout(ctx);
            UiDsl.disableClipping(mTopRightHost);

            mTopRightGlassBtn = new TextView(ctx);
            mTopRightGlassBtn.setText(rightLabel);
            mTopRightGlassBtn.setTextSize(12.5f);
            mTopRightGlassBtn.setSingleLine(true);
            mTopRightGlassBtn.setEllipsize(TextUtils.TruncateAt.END);
            mTopRightGlassBtn.setGravity(Gravity.CENTER);
            int ph = UiDsl.dp(ctx, 14f);
            mTopRightGlassBtn.setPadding(ph, 0, ph, 0);
            mTopRightHost.addView(mTopRightGlassBtn, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

            mNativeRightBadge = LoginViewFinder.findViewByTypeSuffix(nativeRight, "QUIBadge");
            if (mNativeRightBadge != null) {
                int dotSize = UiDsl.dp(ctx, 7f);
                mTopRightRedDot = new View(ctx);
                FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dotSize, dotSize);
                dotLp.gravity = Gravity.TOP | Gravity.END;
                dotLp.topMargin = UiDsl.dp(ctx, 1f);
                dotLp.rightMargin = UiDsl.dp(ctx, 1f);
                mTopRightHost.addView(mTopRightRedDot, dotLp);
                syncRedDotVisibility();
            }

            PressMotion.attach(mTopRightHost, PressMotion.SCALE_PILL);
            mTopRightHost.setOnClickListener(v -> {
                try {
                    nativeRight.performClick();
                    if (mTopRightRedDot != null) {
                        mTopRightHost.post(this::syncRedDotVisibility);
                    }
                } catch (Throwable t) {
                    PLog.e(TAG, "顶部右侧辅助按钮透传异常", t);
                    if (t instanceof Error) throw (Error) t;
                }
            });

            FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 36f));
            rlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            bar.addView(mTopRightHost, rlp);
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
        if (mTopRightHost == null || mTopRightHost.getVisibility() != View.VISIBLE
                || mTopRightGlassBtn == null) {
            return "";
        }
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
        if (mTopRightHost != null) {
            String curLabel = getTopRightLabel();
            if (!TextUtils.equals(prevRightLabel, curLabel)) {
                mTopRightHost.setAlpha(0f);
                mTopRightHost.animate()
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
        if (mTopRightHost != null) {
            mTopRightHost.animate().cancel();
            mTopRightHost.setAlpha(1f);
        }
    }

    void applyTheme(Context ctx, BackdropStageView backdrop, UiTheme theme) {
        if (mBackCircleBtn != null) {
            mBackCircleBtn.setBackground(new LiquidGlassDrawable(ctx, backdrop, mBackCircleBtn, theme, 0f, true));
            GlassSupport.refreshBackButtonIcon(ctx, theme, mBackCircleBtn, mBackCustomIv, mBackIconView);
        }
        if (mTopRightGlassBtn != null) {
            mTopRightGlassBtn.setBackground(new LiquidGlassDrawable(ctx, backdrop, mTopRightGlassBtn, theme, 999f, false));
            mTopRightGlassBtn.setTextColor(theme.textPrimary);
        }
        if (mTopRightRedDot != null) {
            mTopRightRedDot.setBackground(UiDsl.roundedRect(ctx, theme.dangerColor, 999f, 0, 0f));
            syncRedDotVisibility();
        }
    }

    void invalidate() {
        if (mBackCircleBtn != null) mBackCircleBtn.invalidate();
        syncRedDotVisibility();
        if (mTopRightGlassBtn != null) mTopRightGlassBtn.invalidate();
    }

    void reset() {
        cancelTransitionAnim();
        mBackCircleBtn = null;
        mBackCustomIv = null;
        mBackIconView = null;
        mTopRightHost = null;
        mTopRightGlassBtn = null;
        mTopRightRedDot = null;
        mNativeRightBadge = null;
    }

    private void syncRedDotVisibility() {
        if (mTopRightRedDot == null || mNativeRightBadge == null) return;
        int targetVis = (mNativeRightBadge.getVisibility() == View.VISIBLE) ? View.VISIBLE : View.GONE;
        if (mTopRightRedDot.getVisibility() != targetVis) {
            mTopRightRedDot.setVisibility(targetVis);
        }
    }
}