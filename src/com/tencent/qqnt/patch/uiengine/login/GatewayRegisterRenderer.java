package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 本机号码一键注册页 (GatewayRegisterFragment) 专属页面组装器。
 */
final class GatewayRegisterRenderer extends LoginShellBase {

    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;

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

        List<View> quiButtons = new ArrayList<>();
        List<LinearLayout> linearFields = new ArrayList<>();
        List<TextView> textFields = new ArrayList<>();
        View privacyCheckBox = null;

        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    String typeName = f.getType().getName();
                    if (typeName.endsWith("QUIButton")) {
                        quiButtons.add(v);
                    } else if (privacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                        privacyCheckBox = v;
                    } else if (val instanceof LinearLayout) {
                        linearFields.add((LinearLayout) val);
                    } else if (val instanceof TextView && !(val instanceof android.widget.EditText) && !(val instanceof Button)) {
                        textFields.add((TextView) val);
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (quiButtons.isEmpty()) return false;

        View prettyExp1Btn = null;
        for (View btn : quiButtons) {
            String txt = (btn instanceof TextView) ? LoginViewFinder.extractTextAnyVisibility((TextView) btn) : "";
            if (txt.contains("靓号")) {
                prettyExp1Btn = btn;
            } else if (txt.contains("其他") || (mNativeQuickRegBtn != null && mNativeOtherPhoneBtn == null)) {
                mNativeOtherPhoneBtn = btn;
            } else if (mNativeQuickRegBtn == null) {
                mNativeQuickRegBtn = btn;
            }
        }
        if (mNativeQuickRegBtn == null) {
            mNativeQuickRegBtn = quiButtons.get(0);
        }

        if (privacyCheckBox != null && privacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) privacyCheckBox.getParent();
            if (p != root && !isDescendant(p, mNativeQuickRegBtn)) {
                mNativePrivacyRow = p;
            }
        }

        LinearLayout bottomPrettyBox = null;
        LinearLayout bottomOtherBox = null;
        for (LinearLayout ll : linearFields) {
            if (ll == root || ll == mNativePrivacyRow || isDescendant(ll, mNativeQuickRegBtn)) continue;
            ImageView iv = LoginViewFinder.findDirectChildImageView(ll);
            TextView tv = LoginViewFinder.findFirstChildOfType(ll, TextView.class);
            if (iv != null && tv != null && !LoginViewFinder.isUnderAny(tv, mNativePrivacyRow)) {
                String txt = LoginViewFinder.extractTextAnyVisibility(tv);
                if (txt.contains("靓号")) {
                    bottomPrettyBox = ll;
                    mNativeBottomPrettyTv = tv;
                } else if (txt.contains("其他")) {
                    bottomOtherBox = ll;
                    mNativeBottomOtherTv = tv;
                }
            }
        }

        if (prettyExp1Btn != null && prettyExp1Btn.getVisibility() == View.VISIBLE) {
            mNativePrettyEntry = prettyExp1Btn;
        } else if (bottomPrettyBox != null && bottomPrettyBox.getVisibility() == View.VISIBLE) {
            ImageView icon = LoginViewFinder.findDirectChildImageView(bottomPrettyBox);
            mNativePrettyEntry = (icon != null) ? icon : bottomPrettyBox;
        }

        for (TextView tv : textFields) {
            if (LoginViewFinder.isUnderAny(tv, mNativePrivacyRow, bottomPrettyBox, bottomOtherBox)) continue;
            String s = LoginViewFinder.extractTextAnyVisibility(tv);
            if (mNativeCountryTv == null && s.startsWith("+")) {
                mNativeCountryTv = tv;
            } else if (mNativePhoneTv == null && s.contains("*")) {
                mNativePhoneTv = tv;
            } else if (mNativeServerHintTv == null && (tv.getMovementMethod() != null || s.contains("认证") || s.contains("服务"))) {
                mNativeServerHintTv = tv;
            } else if (mNativeTitleTv == null && !s.isEmpty() && !tv.hasOnClickListeners()) {
                mNativeTitleTv = tv;
            }
        }

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN,
                mNativeQuickRegBtn, mNativeOtherPhoneBtn, mNativePrivacyRow, bottomPrettyBox, bottomOtherBox);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeQuickRegBtn; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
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
        String s = LoginViewFinder.extractTextAnyVisibility(mNativeBottomOtherTv);
        if (!s.isEmpty()) return s;
        if (mNativeOtherPhoneBtn instanceof TextView) {
            s = LoginViewFinder.extractTextAnyVisibility((TextView) mNativeOtherPhoneBtn);
            if (!s.isEmpty()) return s;
        }
        return "其他手机号注册";
    }

    private String extractPrettyLabel() {
        String s = LoginViewFinder.extractTextAnyVisibility(mNativeBottomPrettyTv);
        if (!s.isEmpty()) return s;
        if (mNativePrettyEntry instanceof TextView) {
            s = LoginViewFinder.extractTextAnyVisibility((TextView) mNativePrettyEntry);
            if (!s.isEmpty()) return s;
        }
        return "靓号注册";
    }
}