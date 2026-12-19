package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

/**
 * 短信验证确认前置页 (SmsVerifyFirstPageFragment) 专属页面组装器。
 */
final class SmsVerifyFirstPageRenderer extends LoginShellBase {

    private static final int FALLBACK_TITLE = 0x7f0a85b6;
    private static final int FALLBACK_HINT = 0x7f0a85af;
    private static final int FALLBACK_CODE = 0x7f0a8254;
    private static final int FALLBACK_PHONE = 0x7f0a8459;
    private static final int FALLBACK_CONFIRM_BTN = 0x7f0a150d;
    private static final int FALLBACK_OTHER_BTN = 0x7f0a0dc7;
    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;

    private TextView mCardTitleTv;
    private View mTitleHairline;
    private LinearLayout mPhoneDisplayBox;
    private TextView mCountryDisplayTv;
    private TextView mPhoneDisplayTv;
    private TextView mOtherGlassBtn;

    private TextView mNativeTitleTv;
    private TextView mNativeHintTv;
    private TextView mNativeCodeTv;
    private TextView mNativePhoneTv;
    private View mNativeConfirmBtn;
    private TextView mNativeOtherBtn;
    private View mNativeBackBtn;

    SmsVerifyFirstPageRenderer() {
        super("zzz_custom_sms_first_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (root == null) return false;

        mNativeConfirmBtn = root.findViewById(FALLBACK_CONFIRM_BTN);
        if (mNativeConfirmBtn == null) {
            mNativeConfirmBtn = LoginViewFinder.findViewByTypeSuffix(root, "QUIButton");
        }
        if (mNativeConfirmBtn == null) return false;

        View t = root.findViewById(FALLBACK_TITLE);
        if (t instanceof TextView) mNativeTitleTv = (TextView) t;
        View h = root.findViewById(FALLBACK_HINT);
        if (h instanceof TextView) mNativeHintTv = (TextView) h;
        View c = root.findViewById(FALLBACK_CODE);
        if (c instanceof TextView) mNativeCodeTv = (TextView) c;
        View p = root.findViewById(FALLBACK_PHONE);
        if (p instanceof TextView) mNativePhoneTv = (TextView) p;
        View o = root.findViewById(FALLBACK_OTHER_BTN);
        if (o instanceof TextView) mNativeOtherBtn = (TextView) o;

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN, mNativeConfirmBtn, mNativeOtherBtn);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeConfirmBtn; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        String title = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        if (title.isEmpty()) title = "验证手机号";

        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText(title);
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.06f);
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

        String code = LoginViewFinder.extractTextAnyVisibility(mNativeCodeTv);
        if (code.isEmpty()) code = "+86";
        String phone = LoginViewFinder.extractTextAnyVisibility(mNativePhoneTv);

        mPhoneDisplayBox = new LinearLayout(ctx);
        mPhoneDisplayBox.setOrientation(LinearLayout.HORIZONTAL);
        mPhoneDisplayBox.setGravity(Gravity.CENTER);
        mPhoneDisplayBox.setPadding(UiDsl.dp(ctx, 14f), 0, UiDsl.dp(ctx, 14f), 0);

        mCountryDisplayTv = new TextView(ctx);
        mCountryDisplayTv.setText(code);
        mCountryDisplayTv.setTextSize(15.5f);
        mCountryDisplayTv.setPadding(0, 0, UiDsl.dp(ctx, 8f), 0);
        mPhoneDisplayBox.addView(mCountryDisplayTv);

        mPhoneDisplayTv = new TextView(ctx);
        mPhoneDisplayTv.setText(phone.isEmpty() ? "当前手机号" : phone);
        mPhoneDisplayTv.setTextSize(20f);
        mPhoneDisplayTv.setLetterSpacing(0.04f);
        mPhoneDisplayTv.getPaint().setFakeBoldText(true);
        mPhoneDisplayBox.addView(mPhoneDisplayTv);

        card.addView(mPhoneDisplayBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 54f), 0f, 12f));

        if (mNativeHintTv != null && !LoginViewFinder.extractTextAnyVisibility(mNativeHintTv).isEmpty()) {
            mSnapshot.moveTo(mNativeHintTv, card, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 4f));
            mNativeHintTv.setGravity(Gravity.CENTER);
            mNativeHintTv.setTextSize(12.5f);
            mNativeHintTv.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected View buildCustomBottomView(Context ctx, UiTheme theme) {
        if (mNativeOtherBtn == null || mNativeOtherBtn.getVisibility() != View.VISIBLE) return null;

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER);
        UiDsl.disableClipping(wrap);

        mOtherGlassBtn = new TextView(ctx);
        String label = LoginViewFinder.extractVisibleText(mNativeOtherBtn);
        mOtherGlassBtn.setText(label.isEmpty() ? "其他验证方式" : label);
        mOtherGlassBtn.setTextSize(13f);
        mOtherGlassBtn.setGravity(Gravity.CENTER);
        int ph = UiDsl.dp(ctx, 20f);
        mOtherGlassBtn.setPadding(ph, 0, ph, 0);
        PressMotion.attach(mOtherGlassBtn, PressMotion.SCALE_PILL);
        mOtherGlassBtn.setOnClickListener(v -> {
            try { mNativeOtherBtn.performClick(); } catch (Throwable ignored) {}
        });

        wrap.addView(mOtherGlassBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 38f)));
        return wrap;
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));
        if (mPhoneDisplayBox != null) {
            mPhoneDisplayBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mCountryDisplayTv != null) mCountryDisplayTv.setTextColor(theme.textSecondary);
        if (mPhoneDisplayTv != null) mPhoneDisplayTv.setTextColor(theme.textPrimary);
        if (mNativeHintTv != null) mNativeHintTv.setTextColor(theme.textSecondary);
        if (mOtherGlassBtn != null) {
            mOtherGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mOtherGlassBtn, theme, 999f, false));
            mOtherGlassBtn.setTextColor(theme.textPrimary);
        }
        if (mRoundBtn != null) mRoundBtn.setActive(true);
    }
}