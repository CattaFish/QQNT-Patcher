package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 本机号码一键注册页 (GatewayRegisterFragment) 专属页面组装器：
 * - 居中展示掩码手机号 (+86 138****8888) 与运营商认证说明
 * - 100% 真控件无损搬运隐私勾选框、一键注册主按钮 (P) 与其他手机号按钮 (Q)，保留 IQSecChannel 触摸风控采集
 */
final class GatewayRegisterRenderer extends LoginShellBase {

    private static final int ID_BACK_BTN = 0x7f0a0943;
    private static final int ID_TITLE_TV = 0x7f0a2677;
    private static final int ID_COUNTRY_TV = 0x7f0a7ad5;
    private static final int ID_PHONE_TV = 0x7f0a7b2d;
    private static final int ID_SERVER_HINT_TV = 0x7f0a7af1;
    private static final int ID_QUICK_REG_BTN = 0x7f0a0ddd;
    private static final int ID_OTHER_PHONE_BTN = 0x7f0a0dc6;
    private static final int ID_PRETTY_BTN = 0x7f0a0dd0;
    private static final int ID_PRIVACY_ROW = 0x7f0a6ab4;
    private static final int ID_BOTTOM_PRETTY_BOX = 0x7f0a47ca;
    private static final int ID_BOTTOM_PRETTY_ICON = 0x7f0a47b9;
    private static final int ID_BOTTOM_PRETTY_TEXT = 0x7f0a47bb;
    private static final int ID_BOTTOM_OTHER_TEXT = 0x7f0a47ba;

    private TextView mCardTitleTv;
    private View mTitleHairline;
    private LinearLayout mPhoneDisplayBox;
    private TextView mCountryDisplayTv;
    private TextView mPhoneDisplayTv;
    private TextView mServerHintTv;

    private FrameLayout mOtherPhoneGlassHost;
    private TextView mOtherPhoneLabelTv;
    private TextView mPrettyGlassBtn;

    private View mNativeBackBtn;
    private TextView mNativeTitleTv;
    private TextView mNativeCountryTv;
    private TextView mNativePhoneTv;
    private TextView mNativeServerHintTv;
    private View mNativeQuickRegBtn;
    private View mNativeOtherPhoneBtn;
    private View mNativePrettyEntry;
    private View mNativePrivacyRow;
    private TextView mNativeBottomOtherTv;
    private TextView mNativeBottomPrettyTv;

    GatewayRegisterRenderer() {
        super("zzz_custom_gateway_reg_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null) return false;

        mNativeBackBtn = root.findViewById(ID_BACK_BTN);
        mNativeQuickRegBtn = root.findViewById(ID_QUICK_REG_BTN);
        mNativeOtherPhoneBtn = root.findViewById(ID_OTHER_PHONE_BTN);
        mNativePrivacyRow = root.findViewById(ID_PRIVACY_ROW);

        View v;
        if ((v = root.findViewById(ID_TITLE_TV)) instanceof TextView) mNativeTitleTv = (TextView) v;
        if ((v = root.findViewById(ID_COUNTRY_TV)) instanceof TextView) mNativeCountryTv = (TextView) v;
        if ((v = root.findViewById(ID_PHONE_TV)) instanceof TextView) mNativePhoneTv = (TextView) v;
        if ((v = root.findViewById(ID_SERVER_HINT_TV)) instanceof TextView) mNativeServerHintTv = (TextView) v;
        if ((v = root.findViewById(ID_BOTTOM_OTHER_TEXT)) instanceof TextView) mNativeBottomOtherTv = (TextView) v;
        if ((v = root.findViewById(ID_BOTTOM_PRETTY_TEXT)) instanceof TextView) mNativeBottomPrettyTv = (TextView) v;

        // 字段反射兜底，兼容跨版本资源 ID 变动
        if (mNativeQuickRegBtn == null) {
            for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType().getName().endsWith("QUIButton")) {
                        try {
                            f.setAccessible(true);
                            Object val = f.get(fragment);
                            if (val instanceof View) {
                                if (mNativeQuickRegBtn == null) mNativeQuickRegBtn = (View) val;
                                else if (mNativeOtherPhoneBtn == null) mNativeOtherPhoneBtn = (View) val;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        if (mNativeQuickRegBtn == null) return false;

        View prettyBtn = root.findViewById(ID_PRETTY_BTN);
        View prettyBox = root.findViewById(ID_BOTTOM_PRETTY_BOX);
        View prettyIcon = root.findViewById(ID_BOTTOM_PRETTY_ICON);
        if (prettyBtn != null && prettyBtn.getVisibility() == View.VISIBLE) {
            mNativePrettyEntry = prettyBtn;
        } else if (prettyBox != null && prettyBox.getVisibility() == View.VISIBLE) {
            mNativePrettyEntry = (prettyIcon != null) ? prettyIcon : prettyBox;
        }
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeQuickRegBtn; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        // 1. 顶部居中标题 + 极细无色发丝分割线
        String title = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        if (title.isEmpty()) title = "本机号码一键注册";

        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText(title);
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.06f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        mCardTitleTv.setSingleLine(true);
        mCardTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 12f));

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

        // 3. 运营商认证服务提示
        String serverHint = LoginViewFinder.extractVisibleText(mNativeServerHintTv);
        if (!serverHint.isEmpty()) {
            mServerHintTv = new TextView(ctx);
            mServerHintTv.setText(serverHint);
            mServerHintTv.setTextSize(12f);
            mServerHintTv.setGravity(Gravity.CENTER);
            mServerHintTv.setAlpha(0.84f);
            card.addView(mServerHintTv, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8f));
        }

        // 4. 原版隐私协议行（真控件搬入，保留 IQSecChannel 触摸监听与条款点击）
        if (mNativePrivacyRow != null && mNativePrivacyRow.getVisibility() == View.VISIBLE) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected View buildCustomBottomView(Context ctx, UiTheme theme) {
        if (mNativeOtherPhoneBtn == null && mNativePrettyEntry == null) return null;

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        UiDsl.disableClipping(row);

        int btnH = UiDsl.dp(ctx, 40f);
        int ph = UiDsl.dp(ctx, 18f);

        // 其他手机号注册：内部透明叠放真实 QUIButton (Q)，确保 IQSecChannel 完整采集触摸风控
        if (mNativeOtherPhoneBtn != null) {
            String otherLabel = extractOtherPhoneLabel();
            mOtherPhoneGlassHost = new FrameLayout(ctx) {
                @Override
                public boolean dispatchTouchEvent(MotionEvent ev) {
                    if (ev != null) {
                        int act = ev.getActionMasked();
                        if (act == MotionEvent.ACTION_DOWN) {
                            PressMotion.pressDown(this, PressMotion.SCALE_PILL);
                        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                            PressMotion.releaseUp(this);
                        }
                    }
                    return super.dispatchTouchEvent(ev);
                }
            };
            UiDsl.disableClipping(mOtherPhoneGlassHost);

            mOtherPhoneLabelTv = new TextView(ctx);
            mOtherPhoneLabelTv.setText(otherLabel);
            mOtherPhoneLabelTv.setTextSize(13f);
            mOtherPhoneLabelTv.setSingleLine(true);
            mOtherPhoneLabelTv.setGravity(Gravity.CENTER);
            mOtherPhoneLabelTv.setPadding(ph, 0, ph, 0);
            mOtherPhoneGlassHost.addView(mOtherPhoneLabelTv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

            mSnapshot.moveTo(mNativeOtherPhoneBtn, mOtherPhoneGlassHost, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mNativeOtherPhoneBtn.setVisibility(View.VISIBLE);
            mNativeOtherPhoneBtn.setAlpha(0f);

            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, btnH);
            if (mNativePrettyEntry != null) olp.rightMargin = UiDsl.dp(ctx, 12f);
            row.addView(mOtherPhoneGlassHost, olp);
        }

        // 靓号注册（仅在 AB 实验显示时出现）
        if (mNativePrettyEntry != null) {
            String prettyLabel = extractPrettyLabel();
            mPrettyGlassBtn = new TextView(ctx);
            mPrettyGlassBtn.setText(prettyLabel);
            mPrettyGlassBtn.setTextSize(13f);
            mPrettyGlassBtn.setSingleLine(true);
            mPrettyGlassBtn.setGravity(Gravity.CENTER);
            mPrettyGlassBtn.setPadding(ph, 0, ph, 0);
            PressMotion.attach(mPrettyGlassBtn, PressMotion.SCALE_PILL);
            mPrettyGlassBtn.setOnClickListener(v -> {
                try { mNativePrettyEntry.performClick(); } catch (Throwable ignored) {}
            });
            row.addView(mPrettyGlassBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, btnH));
        }

        return row;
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
        if (mServerHintTv != null) mServerHintTv.setTextColor(theme.textSecondary);

        if (mOtherPhoneGlassHost != null) {
            mOtherPhoneGlassHost.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mOtherPhoneGlassHost, theme, 999f, false));
        }
        if (mOtherPhoneLabelTv != null) mOtherPhoneLabelTv.setTextColor(theme.textPrimary);

        if (mPrettyGlassBtn != null) {
            mPrettyGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mPrettyGlassBtn, theme, 999f, false));
            mPrettyGlassBtn.setTextColor(theme.textPrimary);
        }

        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);
        if (mRoundBtn != null) mRoundBtn.setActive(true);
    }

    private String extractOtherPhoneLabel() {
        String s = extractTextAnyVisibility(mNativeBottomOtherTv);
        if (!s.isEmpty()) return s;
        if (mNativeOtherPhoneBtn instanceof TextView) {
            s = extractTextAnyVisibility((TextView) mNativeOtherPhoneBtn);
            if (!s.isEmpty()) return s;
        }
        return "其他手机号注册";
    }

    private String extractPrettyLabel() {
        String s = extractTextAnyVisibility(mNativeBottomPrettyTv);
        if (!s.isEmpty()) return s;
        if (mNativePrettyEntry instanceof TextView) {
            s = extractTextAnyVisibility((TextView) mNativePrettyEntry);
            if (!s.isEmpty()) return s;
        }
        return "靓号注册";
    }

    private static String extractTextAnyVisibility(TextView tv) {
        if (tv == null || tv.getText() == null) return "";
        return tv.getText().toString().trim();
    }
}