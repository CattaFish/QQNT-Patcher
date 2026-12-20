package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

/**
 * 登录页响应式布局与底部锚定计算器：
 * 固定底部栏上方到主圆按钮之间的基准锚点，由 mTopSpacer 吸收卡片与头像高度差，
 * 保证常规屏幕下互切时主圆按钮与底部栏坐标严格一致、原地静止。
 */
final class LoginShellLayoutHelper {

    private boolean mLastLandscape = false;
    private int mLastLayoutW = 0;
    private int mLastLayoutH = 0;
    private int mLastMeasuredCardW = 0;
    private int mLastMeasuredCardH = 0;

    void reset(boolean initLandscape) {
        mLastLandscape = initLandscape;
        mLastLayoutW = 0;
        mLastLayoutH = 0;
        mLastMeasuredCardW = 0;
        mLastMeasuredCardH = 0;
    }

    int getLastMeasuredCardW() {
        return mLastMeasuredCardW;
    }

    int getLastMeasuredCardH() {
        return mLastMeasuredCardH;
    }

    void update(
            Context ctx,
            int w,
            int h,
            int statusH,
            int navH,
            boolean transitionRunning,
            boolean centerVerticallyInLandscape,
            UiTheme theme,
            LinearLayout pageColumn,
            View topSpacer,
            View headerView,
            View cardContainer,
            View roundBtn,
            View bottomSpacer,
            View bottomBar,
            View customBottomView
    ) {
        if (pageColumn == null || cardContainer == null || w <= 0 || h <= 0) return;

        boolean sizeChanged = (w != mLastLayoutW || h != mLastLayoutH);
        if (transitionRunning && !sizeChanged) {
            return;
        }
        mLastLayoutW = w;
        mLastLayoutH = h;

        boolean landscape = w > h;
        int sidePad = UiDsl.dp(ctx, 20f);
        int cardW = landscape
                ? Math.min((int) (w * 0.44f), UiDsl.dp(ctx, 370f))
                : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));

        ViewGroup.LayoutParams cardLp = cardContainer.getLayoutParams();
        if (cardLp != null && cardLp.width != cardW) {
            cardLp.width = cardW;
            cardContainer.setLayoutParams(cardLp);
        }

        if (bottomBar != null && bottomBar.getLayoutParams() != null) {
            ViewGroup.LayoutParams blp = bottomBar.getLayoutParams();
            int targetBarW = landscape ? cardW : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));
            if (blp.width != targetBarW) {
                blp.width = targetBarW;
                bottomBar.setLayoutParams(blp);
            }
        }

        if (customBottomView != null && customBottomView.getLayoutParams() != null) {
            ViewGroup.LayoutParams clp = customBottomView.getLayoutParams();
            int targetBarW = landscape ? cardW : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));
            if (clp.width != targetBarW) {
                clp.width = targetBarW;
                customBottomView.setLayoutParams(clp);
            }
        }

        int padTop = statusH + UiDsl.dp(ctx, landscape ? 44f : 56f);
        int padBot = navH + UiDsl.dp(ctx, 18f);
        if (landscape != mLastLandscape || pageColumn.getPaddingTop() != padTop || pageColumn.getPaddingBottom() != padBot) {
            mLastLandscape = landscape;
            if (landscape) {
                int leftPad = Math.max(UiDsl.dp(ctx, 36f), (int) (w * 0.06f));
                pageColumn.setGravity(Gravity.START);
                pageColumn.setPadding(leftPad, padTop, sidePad, padBot);
                alignToCardCenter(headerView, cardW);
                alignToCardCenter(roundBtn, cardW);
            } else {
                pageColumn.setGravity(Gravity.CENTER_HORIZONTAL);
                pageColumn.setPadding(sidePad, padTop, sidePad, padBot);
                resetCenter(headerView);
                resetCenter(roundBtn);
            }
        }

        if (!transitionRunning) {
            updateAnchoredSpacers(
                    ctx, h, padTop, padBot, cardW, landscape, centerVerticallyInLandscape, theme,
                    topSpacer, headerView, cardContainer, roundBtn, bottomSpacer, bottomBar, customBottomView
            );
        }
    }

    private void updateAnchoredSpacers(
            Context ctx,
            int totalH,
            int padTop,
            int padBot,
            int cardW,
            boolean landscape,
            boolean centerVerticallyInLandscape,
            UiTheme theme,
            View topSpacer,
            View headerView,
            View cardContainer,
            View roundBtn,
            View bottomSpacer,
            View bottomBar,
            View customBottomView
    ) {
        if (topSpacer == null || bottomSpacer == null || theme == null) return;
        int availH = Math.max(0, totalH - padTop - padBot);
        if (availH <= 0) return;

        LinearLayout.LayoutParams topLp = (LinearLayout.LayoutParams) topSpacer.getLayoutParams();
        LinearLayout.LayoutParams botLp = (LinearLayout.LayoutParams) bottomSpacer.getLayoutParams();
        if (topLp == null || botLp == null) return;

        if (landscape && centerVerticallyInLandscape) {
            boolean changed = false;
            if (topLp.height != 0 || topLp.weight != 1.0f) {
                topLp.height = 0;
                topLp.weight = 1.0f;
                changed = true;
            }
            if (botLp.height != 0 || botLp.weight != 1.0f) {
                botLp.height = 0;
                botLp.weight = 1.0f;
                changed = true;
            }
            if (changed) {
                topSpacer.setLayoutParams(topLp);
                bottomSpacer.setLayoutParams(botLp);
            }
            return;
        }

        int bottomViewH = measureBottomViewTotalHeight(ctx, cardW, bottomBar, customBottomView);
        int headerH = measureHeaderTotalHeight(headerView, cardW);
        int cardH = measureViewHeightForWidth(cardContainer, cardW);
        mLastMeasuredCardW = cardW;
        mLastMeasuredCardH = cardH;

        boolean hasRoundBtn = (roundBtn != null && roundBtn.getVisibility() != View.GONE);
        int fullBtnZoneH = UiDsl.dp(ctx, theme.actionBtnSizeDp) + UiDsl.dp(ctx, 34f);
        int btnZoneH = hasRoundBtn ? fullBtnZoneH : 0;

        int coreH = headerH + cardH + btnZoneH;
        int targetAnchorZone = landscape
                ? Math.max(UiDsl.dp(ctx, 84f), Math.round(availH * 0.24f))
                : Math.max(UiDsl.dp(ctx, 146f), Math.round(availH * 0.26f));
        if (!hasRoundBtn) {
            targetAnchorZone += fullBtnZoneH;
        }
        int idealBotSpacerH = Math.max(UiDsl.dp(ctx, 14f), targetAnchorZone - bottomViewH);
        int minTopGap = UiDsl.dp(ctx, landscape ? 8f : 14f);
        int remaining = availH - coreH - bottomViewH;

        boolean changed = false;
        if (remaining >= idealBotSpacerH + minTopGap) {
            if (topLp.height != 0 || topLp.weight != 1.0f) {
                topLp.height = 0;
                topLp.weight = 1.0f;
                changed = true;
            }
            if (botLp.height != idealBotSpacerH || botLp.weight != 0f) {
                botLp.height = idealBotSpacerH;
                botLp.weight = 0f;
                changed = true;
            }
        } else {
            int compactBotH = Math.max(UiDsl.dp(ctx, 10f), Math.min(idealBotSpacerH, remaining - minTopGap));
            int compactTopH = Math.max(minTopGap, remaining - compactBotH);
            if (topLp.height != compactTopH || topLp.weight != 0f) {
                topLp.height = compactTopH;
                topLp.weight = 0f;
                changed = true;
            }
            if (botLp.height != compactBotH || botLp.weight != 0f) {
                botLp.height = compactBotH;
                botLp.weight = 0f;
                changed = true;
            }
        }
        if (changed) {
            topSpacer.setLayoutParams(topLp);
            bottomSpacer.setLayoutParams(botLp);
        }
    }

    static int measureViewHeightForWidth(View v, int widthPx) {
        if (v == null || v.getVisibility() == View.GONE) return 0;
        int h = v.getMeasuredHeight();
        if (h > 0 && v.getMeasuredWidth() == widthPx) return h;
        int wSpec = View.MeasureSpec.makeMeasureSpec(Math.max(1, widthPx), View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        v.measure(wSpec, hSpec);
        return v.getMeasuredHeight();
    }

    private static int measureBottomViewTotalHeight(Context ctx, int widthPx, View bottomBar, View customBottomView) {
        View bot = (bottomBar != null && bottomBar.getVisibility() == View.VISIBLE)
                ? bottomBar
                : ((customBottomView != null && customBottomView.getVisibility() == View.VISIBLE) ? customBottomView : null);
        if (bot == null) return 0;
        return measureViewHeightForWidth(bot, widthPx) + UiDsl.dp(ctx, 8f);
    }

    private static int measureHeaderTotalHeight(View headerView, int cardW) {
        if (headerView == null || headerView.getVisibility() == View.GONE) return 0;
        ViewGroup.LayoutParams lp = headerView.getLayoutParams();
        int h = (lp != null && lp.height > 0) ? lp.height : measureViewHeightForWidth(headerView, cardW);
        int margins = 0;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            margins = mlp.topMargin + mlp.bottomMargin;
        }
        return h + margins;
    }

    private static void alignToCardCenter(View v, int cardW) {
        if (v == null || !(v.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.gravity = Gravity.START;
        int vw = lp.width;
        if (vw <= 0) {
            vw = v.getMeasuredWidth();
            if (vw <= 0) {
                int wSpec = View.MeasureSpec.makeMeasureSpec(Math.max(1, cardW), View.MeasureSpec.AT_MOST);
                int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
                v.measure(wSpec, hSpec);
                vw = v.getMeasuredWidth();
            }
        }
        lp.leftMargin = (vw > 0) ? Math.max(0, (cardW - vw) / 2) : 0;
        v.setLayoutParams(lp);
    }

    private static void resetCenter(View v) {
        if (v == null || !(v.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.leftMargin = 0;
        v.setLayoutParams(lp);
    }
}