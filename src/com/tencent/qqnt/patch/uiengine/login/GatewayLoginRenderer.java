package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 本机号码一键登录页 (GatewayLoginFragment) 专属页面组装器（无硬编码 ID 强依赖）。
 */
final class GatewayLoginRenderer extends LoginShellBase {

    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;
    private static final int FALLBACK_TOP_RIGHT_TV = 0x7f0a41a8;
    private static final int FALLBACK_TITLE_TV = 0x7f0a41a7;
    private static final int FALLBACK_SUBTITLE_TV = 0x7f0a41b2;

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

        View privacyCheckBox = null;
        List<TextView> textCandidates = new ArrayList<>();
        List<View> clickableCandidates = new ArrayList<>();

        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    String typeName = f.getType().getName();
                    if (mNativeQuickLoginBtn == null && typeName.endsWith("QUIButton")) {
                        mNativeQuickLoginBtn = v;
                    } else if (mNativeBottomActions == null && typeName.endsWith("LoginPageBottomMoreActionsView")) {
                        mNativeBottomActions = v;
                    } else if (privacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                        privacyCheckBox = v;
                    } else if (val instanceof TextView && !(val instanceof android.widget.EditText) && !(val instanceof Button)) {
                        TextView tv = (TextView) val;
                        if (tv.hasOnClickListeners()) {
                            clickableCandidates.add(tv);
                        } else {
                            textCandidates.add(tv);
                        }
                    } else if (!(val instanceof ViewGroup) && v.hasOnClickListeners()) {
                        clickableCandidates.add(v);
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativeQuickLoginBtn == null) return false;

        if (privacyCheckBox != null && privacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) privacyCheckBox.getParent();
            if (p != root && !isDescendant(p, mNativeQuickLoginBtn)) {
                mNativePrivacyRow = p;
            }
        }

        for (TextView tv : textCandidates) {
            if (LoginViewFinder.isUnderAny(tv, mNativePrivacyRow, mNativeBottomActions)) continue;
            String s = LoginViewFinder.extractTextAnyVisibility(tv);
            if (mNativeCountryTv == null && s.startsWith("+")) {
                mNativeCountryTv = tv;
            } else if (mNativePhoneTv == null && s.contains("*")) {
                mNativePhoneTv = tv;
            } else if (mNativeServerHintTv == null && (!s.isEmpty() || tv.getMovementMethod() != null)) {
                mNativeServerHintTv = tv;
            }
        }

        for (View cv : clickableCandidates) {
            if (cv == mNativeQuickLoginBtn
                    || LoginViewFinder.isUnderAny(cv, mNativePrivacyRow, mNativeBottomActions)) {
                continue;
            }
            mNativeOtherPhoneBtn = cv;
            break;
        }

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN,
                mNativeQuickLoginBtn, mNativeOtherPhoneBtn, mNativePrivacyRow, mNativeBottomActions);
        mNativeTopRightTv = LoginViewFinder.findTopRightAction(
                root, mNativeBackBtn, FALLBACK_TOP_RIGHT_TV,
                mNativeQuickLoginBtn, mNativeOtherPhoneBtn, mNativePrivacyRow, mNativeBottomActions, mNativeServerHintTv);
        TextView[] titles = LoginViewFinder.findTitlePair(
                root, FALLBACK_TITLE_TV, FALLBACK_SUBTITLE_TV,
                mNativeQuickLoginBtn, mNativeOtherPhoneBtn, mNativePrivacyRow, mNativeBottomActions,
                mNativeCountryTv, mNativePhoneTv, mNativeServerHintTv);
        mNativeTitleTv = titles[0];
        mNativeSubTitleTv = titles[1];
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeQuickLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }
    @Override protected TextView getNativeTopRightAction() { return mNativeTopRightTv; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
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

        String countryCode = LoginViewFinder.extractTextAnyVisibility(mNativeCountryTv);
        if (countryCode.isEmpty()) countryCode = "+86";
        String maskPhone = LoginViewFinder.extractTextAnyVisibility(mNativePhoneTv);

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

        if (mNativeServerHintTv != null && mNativeServerHintTv.getVisibility() == View.VISIBLE
                && !LoginViewFinder.extractTextAnyVisibility(mNativeServerHintTv).isEmpty()) {
            mSnapshot.moveTo(mNativeServerHintTv, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8f));
            mNativeServerHintTv.setGravity(Gravity.CENTER);
            mNativeServerHintTv.setTextSize(12f);
            mNativeServerHintTv.setVisibility(View.VISIBLE);
        }

        if (mNativePrivacyRow != null && mNativePrivacyRow.getVisibility() == View.VISIBLE) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }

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
            String s = LoginViewFinder.extractTextAnyVisibility((TextView) mNativeOtherPhoneBtn);
            if (!s.isEmpty()) return s;
        } else if (mNativeOtherPhoneBtn instanceof ViewGroup) {
            TextView tv = LoginViewFinder.findFirstChildOfType((ViewGroup) mNativeOtherPhoneBtn, TextView.class);
            String s = LoginViewFinder.extractTextAnyVisibility(tv);
            if (!s.isEmpty()) return s;
        }
        return "使用其他手机号";
    }
}