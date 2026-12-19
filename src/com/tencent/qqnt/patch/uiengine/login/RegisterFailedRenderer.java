package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

/**
 * 注册失败页 (RegisterFailedFragment) 专属页面组装器。
 */
final class RegisterFailedRenderer extends LoginShellBase {

    private static final int FALLBACK_ERR_TV = 0x7f0a86a3;
    private static final int FALLBACK_KNOW_BTN = 0x7f0a0d84;
    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;

    private TextView mCardTitleTv;
    private View mTitleHairline;
    private LinearLayout mErrBox;

    private TextView mNativeErrTv;
    private View mNativeKnowBtn;
    private View mNativeBackBtn;

    RegisterFailedRenderer() {
        super("zzz_custom_reg_failed_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (root == null) return false;

        View knowV = root.findViewById(FALLBACK_KNOW_BTN);
        if (knowV == null) {
            knowV = LoginViewFinder.findViewByTypeSuffix(root, "QUIButton");
        }
        mNativeKnowBtn = knowV;
        if (mNativeKnowBtn == null) return false;

        View errV = root.findViewById(FALLBACK_ERR_TV);
        if (errV instanceof TextView) {
            mNativeErrTv = (TextView) errV;
        }
        if (mNativeErrTv == null) {
            mNativeErrTv = findVisibleMessageText(root, mNativeKnowBtn);
        }

        mNativeBackBtn = LoginViewFinder.findBackButton(root, FALLBACK_BACK_BTN, mNativeKnowBtn, mNativeErrTv);
        return true;
    }

    private static TextView findVisibleMessageText(View v, View excludedBtn) {
        if (v == null || v == excludedBtn) return null;
        if (v instanceof TextView && !(v instanceof android.widget.Button)) {
            TextView tv = (TextView) v;
            if (tv.getVisibility() == View.VISIBLE && !LoginViewFinder.extractTextAnyVisibility(tv).isEmpty()) {
                return tv;
            }
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findVisibleMessageText(vg.getChildAt(i), excludedBtn);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    @Override protected View getNativeLoginButton() { return mNativeKnowBtn; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText("无法完成注册");
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.05f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 12f));

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 16f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        card.addView(mTitleHairline, lineLp);

        mErrBox = new LinearLayout(ctx);
        mErrBox.setOrientation(LinearLayout.VERTICAL);
        mErrBox.setGravity(Gravity.CENTER);
        int padH = UiDsl.dp(ctx, 16f);
        int padV = UiDsl.dp(ctx, 18f);
        mErrBox.setPadding(padH, padV, padH, padV);

        if (mNativeErrTv != null) {
            mSnapshot.moveTo(mNativeErrTv, mErrBox, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            mNativeErrTv.setVisibility(View.VISIBLE);
            mNativeErrTv.setGravity(Gravity.CENTER);
            mNativeErrTv.setTextSize(14.5f);
            mNativeErrTv.setLineSpacing(0f, 1.25f);
        } else {
            TextView fallbackTv = new TextView(ctx);
            fallbackTv.setText("当前操作存在风险或暂不支持注册，请稍后再试。");
            fallbackTv.setTextSize(14.5f);
            fallbackTv.setGravity(Gravity.CENTER);
            mErrBox.addView(fallbackTv);
        }

        card.addView(mErrBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 6f));
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));
        if (mErrBox != null) {
            mErrBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mNativeErrTv != null) {
            mNativeErrTv.setTextColor(theme.textPrimary);
        } else if (mErrBox != null && mErrBox.getChildCount() > 0 && mErrBox.getChildAt(0) instanceof TextView) {
            ((TextView) mErrBox.getChildAt(0)).setTextColor(theme.textPrimary);
        }
        if (mRoundBtn != null) mRoundBtn.setActive(true);
    }
}