package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 本机号码一键登录页 (GatewayLoginFragment) 专属页面组装器：
 * - 居中展示掩码手机号 (+86 138****8888) 与运营商认证提示（保留潜在服务条款链接）
 * - 真控件无损搬运隐私勾选行、一键登录主按钮 (S) 与底部操作栏 (T)
 * - 卡片内提供「使用其他手机号」胶囊入口，透传触发原版跳转流程
 */
final class GatewayLoginRenderer extends LoginShellBase {

    private static final int ID_BACK_BTN = 0x7f0a0943;
    private static final int ID_TOP_RIGHT_TV = 0x7f0a41a8;
    private static final int ID_TITLE_TV = 0x7f0a41a7;
    private static final int ID_SUBTITLE_TV = 0x7f0a41b2;
    private static final int ID_COUNTRY_TV = 0x7f0a7ad5;
    private static final int ID_PHONE_TV = 0x7f0a7b2d;
    private static final int ID_SERVER_HINT_TV = 0x7f0a7af1;
    private static final int ID_QUICK_LOGIN_BTN = 0x7f0a0ddc;
    private static final int ID_OTHER_PHONE_BTN = 0x7f0a0dc6;
    private static final int ID_PRIVACY_ROW = 0x7f0a41ab;
    private static final int ID_BOTTOM_ACTIONS = 0x7f0a47c8;

    private TextView mCardTitleTv;
    private TextView mCardSubTitleTv;
    private View mTitleHairline;
    private LinearLayout mPhoneDisplayBox;
    private TextView mCountryDisplayTv;
    private TextView mPhoneDisplayTv;
    private TextView mOtherPhonePillBtn;

    private View mNativeBackBtn;
    private TextView mNativeTopRightTv;
    private TextView mNativeTitleTv;
    private TextView mNativeSubTitleTv;
    private TextView mNativeCountryTv;
    private TextView mNativePhoneTv;
    private TextView mNativeServerHintTv;
    private View mNativeQuickLoginBtn;
    private View mNativeOtherPhoneBtn;
    private View mNativePrivacyRow;
    private View mNativeBottomActions;

    GatewayLoginRenderer() {
        super("zzz_custom_gateway_login_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null) return false;

        mNativeBackBtn = root.findViewById(ID_BACK_BTN);
        mNativeQuickLoginBtn = root.findViewById(ID_QUICK_LOGIN_BTN);
        mNativeOtherPhoneBtn = root.findViewById(ID_OTHER_PHONE_BTN);
        mNativePrivacyRow = root.findViewById(ID_PRIVACY_ROW);
        mNativeBottomActions = root.findViewById(ID_BOTTOM_ACTIONS);

        View v;
        if ((v = root.findViewById(ID_TOP_RIGHT_TV)) instanceof TextView) mNativeTopRightTv = (TextView) v;
        if ((v = root.findViewById(ID_TITLE_TV)) instanceof TextView) mNativeTitleTv = (TextView) v;
        if ((v = root.findViewById(ID_SUBTITLE_TV)) instanceof TextView) mNativeSubTitleTv = (TextView) v;
        if ((v = root.findViewById(ID_COUNTRY_TV)) instanceof TextView) mNativeCountryTv = (TextView) v;
        if ((v = root.findViewById(ID_PHONE_TV)) instanceof TextView) mNativePhoneTv = (TextView) v;
        if ((v = root.findViewById(ID_SERVER_HINT_TV)) instanceof TextView) mNativeServerHintTv = (TextView) v;

        // 字段反射兜底，兼容跨版本资源 ID 变动
        View privacyCheckBox = null;
        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    String typeName = f.getType().getName();
                    if (mNativeQuickLoginBtn == null && typeName.endsWith("QUIButton")) {
                        mNativeQuickLoginBtn = (View) val;
                    } else if (mNativeBottomActions == null && typeName.endsWith("LoginPageBottomMoreActionsView")) {
                        mNativeBottomActions = (View) val;
                    } else if (privacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                        privacyCheckBox = (View) val;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativePrivacyRow == null && privacyCheckBox != null && privacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) privacyCheckBox.getParent();
            if (p != root && !isDescendant(p, mNativeQuickLoginBtn)) {
                mNativePrivacyRow = p;
            }
        }
        return mNativeQuickLoginBtn != null;
    }

    @Override protected View getNativeLoginButton() { return mNativeQuickLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }
    @Override protected TextView getNativeTopRightAction() { return mNativeTopRightTv; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        // 1. 顶部居中标题 + 可选副标题 + 无色极细发丝分割线
        String titleText = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        String subTitleText = LoginViewFinder.extractVisibleText(mNativeSubTitleTv);
        if (titleText.isEmpty()) titleText = "本机号码一键登录";

        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText(titleText);
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.06f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        mCardTitleTv.setSingleLine(true);
        mCardTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                2f, subTitleText.isEmpty() ? 12f : 4f));

        if (!subTitleText.isEmpty()) {
            mCardSubTitleTv = new TextView(ctx);
            mCardSubTitleTv.setText(subTitleText);
            mCardSubTitleTv.setTextSize(12.5f);
            mCardSubTitleTv.setGravity(Gravity.CENTER);
            card.addView(mCardSubTitleTv, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 10f));
        }

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 16f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        card.addView(mTitleHairline, lineLp);

        // 2. 掩码手机号展示胶囊
        String countryCode = extractTextAnyVisibility(mNativeCountryTv);
        if (countryCode.isEmpty()) countryCode = "+86";
        String maskPhone = extractTextAnyVisibility(mNativePhoneTv);

        mPhoneDisplayBox = new LinearLayout(ctx);
        mPhoneDisplayBox.setOrientation(LinearLayout.HORIZONTAL);
        mPhoneDisplayBox.setGravity(Gravity.CENTER);
        mPhoneDisplayBox.setPadding(UiDsl.dp(ctx, 14f), 0, UiDsl.dp(ctx, 14f), 0);

        mCountryDisplayTv = new TextView(ctx);
        mCountryDisplayTv.setText(countryCode);
        mCountryDisplayTv.setTextSize(15.5f);
        mCountryDisplayTv.setPadding(0, 0, UiDsl.dp(ctx, 8f), 0);
        mPhoneDisplayBox.addView(mCountryDisplayTv);

        mPhoneDisplayTv = new TextView(ctx);
        mPhoneDisplayTv.setText(maskPhone.isEmpty() ? "本机号码" : maskPhone);
        mPhoneDisplayTv.setTextSize(20f);
        mPhoneDisplayTv.setLetterSpacing(0.04f);
        mPhoneDisplayTv.getPaint().setFakeBoldText(true);
        mPhoneDisplayBox.addView(mPhoneDisplayTv);

        card.addView(mPhoneDisplayBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 54f), 0f, 10f));

        // 3. 运营商认证服务提示（搬运真控件，保留潜在服务条款链接）
        if (mNativeServerHintTv != null && mNativeServerHintTv.getVisibility() == View.VISIBLE
                && !extractTextAnyVisibility(mNativeServerHintTv).isEmpty()) {
            mSnapshot.moveTo(mNativeServerHintTv, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8f));
            mNativeServerHintTv.setGravity(Gravity.CENTER);
            mNativeServerHintTv.setTextSize(12f);
            mNativeServerHintTv.setVisibility(View.VISIBLE);
        }

        // 4. 原版隐私协议行（Zc()==16 时原版设为 INVISIBLE，仅在 VISIBLE 时展示）
        if (mNativePrivacyRow != null && mNativePrivacyRow.getVisibility() == View.VISIBLE) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 6f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }

        // 5. 「使用其他手机号」胶囊入口
        if (mNativeOtherPhoneBtn != null && mNativeOtherPhoneBtn.getVisibility() == View.VISIBLE) {
            String otherLabel = resolveOtherPhoneLabel();
            mOtherPhonePillBtn = UiDsl.createPillButton(ctx, otherLabel, Color.WHITE, Color.TRANSPARENT, 0);
            mOtherPhonePillBtn.setOnClickListener(v -> {
                try { mNativeOtherPhoneBtn.performClick(); } catch (Throwable ignored) {}
            });
            LinearLayout.LayoutParams pillLp = UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f);
            pillLp.gravity = Gravity.CENTER_HORIZONTAL;
            card.addView(mOtherPhonePillBtn, pillLp);
        }
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mCardSubTitleTv != null) mCardSubTitleTv.setTextColor(theme.textSecondary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));
        if (mPhoneDisplayBox != null) {
            mPhoneDisplayBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mCountryDisplayTv != null) mCountryDisplayTv.setTextColor(theme.textSecondary);
        if (mPhoneDisplayTv != null) mPhoneDisplayTv.setTextColor(theme.textPrimary);
        if (mNativeServerHintTv != null) {
            mNativeServerHintTv.setTextColor(theme.textSecondary);
            mNativeServerHintTv.setLinkTextColor(theme.accentTextColor);
            mNativeServerHintTv.setHighlightColor(Color.TRANSPARENT);
        }
        if (mOtherPhonePillBtn != null) {
            mOtherPhonePillBtn.setTextColor(theme.accentTextColor);
            mOtherPhonePillBtn.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 999f, theme.inputStrokeColor, 1f));
        }
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);
        if (mRoundBtn != null) mRoundBtn.setActive(true);
    }

    private String resolveOtherPhoneLabel() {
        if (mNativeOtherPhoneBtn instanceof TextView) {
            String s = extractTextAnyVisibility((TextView) mNativeOtherPhoneBtn);
            if (!s.isEmpty()) return s;
        } else if (mNativeOtherPhoneBtn instanceof ViewGroup) {
            TextView tv = LoginViewFinder.findFirstChildOfType((ViewGroup) mNativeOtherPhoneBtn, TextView.class);
            String s = extractTextAnyVisibility(tv);
            if (!s.isEmpty()) return s;
        }
        return "使用其他手机号";
    }

    private static String extractTextAnyVisibility(TextView tv) {
        if (tv == null || tv.getText() == null) return "";
        return tv.getText().toString().trim();
    }
}