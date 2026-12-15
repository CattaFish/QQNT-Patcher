package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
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

/**
 * 手机号注册页 (RegisterPhoneNumFragment) 专属页面组装器：
 * - 复用 PhoneInputRowBinder 实现与手机号登录页一致的居中对齐体验
 * - 100% 真控件无损搬运，保留 IQSecChannel 对输入框、复选框与主按钮的触摸风控采集
 */
final class RegisterPhoneNumRenderer extends LoginShellBase {

    private static final int ID_BACK_BTN = 0x7f0a0943;
    private static final int ID_PHONE_ROW = 0x7f0a4f73;
    private static final int ID_COUNTRY_BOX = 0x7f0a111e;
    private static final int ID_COUNTRY_CODE_TV = 0x7f0a16aa;
    private static final int ID_PHONE_CLEAR_IV = 0x7f0a4f70;
    private static final int ID_PRIVACY_ROW = 0x7f0a527f;
    private static final int ID_NEXT_BTN = 0x7f0a4a8c;
    private static final int ID_PRETTY_BTN = 0x7f0a0dd0;
    private static final int ID_PRETTY_BOTTOM = 0x7f0a47ca;

    private TextView mCardTitleTv;
    private View mTitleHairline;
    private FrameLayout mPhoneBox;
    private TextView mPrettyGlassBtn;

    private PhoneInputRowBinder mPhoneRowBinder;

    private ViewGroup mNativePhoneRow;
    private LinearLayout mNativeCountryBox;
    private TextView mNativeCountryCodeTv;
    private ImageView mNativeCountryArrowIv;
    private EditText mNativePhoneEt;
    private ImageView mNativePhoneClearIv;

    private View mNativeNextBtn;
    private CheckBox mNativePrivacyCheckBox;
    private ViewGroup mNativePrivacyRow;
    private View mNativeBackBtn;
    private View mNativePrettyEntry;
    private boolean mIsWechatBind = false;

    RegisterPhoneNumRenderer() {
        super("zzz_custom_reg_phone_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null) return false;

        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (val == null) continue;
                    String typeName = f.getType().getName();
                    if (typeName.endsWith("WechatInfo")) {
                        mIsWechatBind = true;
                        continue;
                    }
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    if (mNativePhoneEt == null && typeName.endsWith("ConfigClearableEditText") && val instanceof EditText) {
                        mNativePhoneEt = (EditText) val;
                    } else if (mNativePrivacyCheckBox == null && val instanceof CheckBox) {
                        mNativePrivacyCheckBox = (CheckBox) val;
                    } else if (mNativeNextBtn == null && typeName.endsWith("QUIButton") && v.getId() == ID_NEXT_BTN) {
                        mNativeNextBtn = v;
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (mNativeNextBtn == null) {
            mNativeNextBtn = root.findViewById(ID_NEXT_BTN);
        }
        if (mNativePhoneEt == null || mNativeNextBtn == null) return false;

        View phoneRowV = root.findViewById(ID_PHONE_ROW);
        if (phoneRowV instanceof ViewGroup) {
            mNativePhoneRow = (ViewGroup) phoneRowV;
        } else if (mNativePhoneEt.getParent() instanceof ViewGroup && mNativePhoneEt.getParent() != root) {
            mNativePhoneRow = (ViewGroup) mNativePhoneEt.getParent();
        }
        if (mNativePhoneRow == null) return false;

        View countryV = mNativePhoneRow.findViewById(ID_COUNTRY_BOX);
        mNativeCountryBox = (countryV instanceof LinearLayout)
                ? (LinearLayout) countryV : LoginViewFinder.findFirstLinearWithText(mNativePhoneRow);
        if (mNativeCountryBox != null) {
            View codeV = mNativeCountryBox.findViewById(ID_COUNTRY_CODE_TV);
            mNativeCountryCodeTv = (codeV instanceof TextView)
                    ? (TextView) codeV : LoginViewFinder.findFirstChildOfType(mNativeCountryBox, TextView.class);
            mNativeCountryArrowIv = LoginViewFinder.findFirstChildOfType(mNativeCountryBox, ImageView.class);
        }

        View clearV = mNativePhoneRow.findViewById(ID_PHONE_CLEAR_IV);
        mNativePhoneClearIv = (clearV instanceof ImageView)
                ? (ImageView) clearV : LoginViewFinder.findDirectChildImageView(mNativePhoneRow);

        View privRowV = root.findViewById(ID_PRIVACY_ROW);
        if (privRowV instanceof ViewGroup) {
            mNativePrivacyRow = (ViewGroup) privRowV;
        } else if (mNativePrivacyCheckBox != null && mNativePrivacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) mNativePrivacyCheckBox.getParent();
            if (p != root && !isDescendant(p, mNativePhoneRow) && !isDescendant(p, mNativeNextBtn)) {
                mNativePrivacyRow = p;
            }
        }

        mNativeBackBtn = root.findViewById(ID_BACK_BTN);

        View prettyBtn = root.findViewById(ID_PRETTY_BTN);
        View prettyBottom = root.findViewById(ID_PRETTY_BOTTOM);
        if (prettyBtn != null && prettyBtn.getVisibility() == View.VISIBLE) {
            mNativePrettyEntry = prettyBtn;
        } else if (prettyBottom != null && prettyBottom.getVisibility() == View.VISIBLE) {
            mNativePrettyEntry = prettyBottom;
        }
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeNextBtn; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText(mIsWechatBind ? "绑定手机号" : "注册账号");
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

        mPhoneBox = new FrameLayout(ctx);
        mPhoneBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mPhoneBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 10f));

        mSnapshot.moveTo(mNativePhoneRow, mPhoneBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativePhoneRow.setBackground(null);
        mNativePhoneRow.setPadding(0, 0, 0, 0);
        mNativePhoneRow.setVisibility(View.VISIBLE);

        mPhoneRowBinder = new PhoneInputRowBinder(
                mSnapshot, mNativePhoneRow, mNativeCountryBox,
                mNativeCountryCodeTv, mNativeCountryArrowIv, mNativePhoneEt, mNativePhoneClearIv);
        mPhoneRowBinder.bind(ctx, this::updateRoundBtnActive);

        if (mNativePrivacyRow != null && mNativePrivacyRow.getVisibility() == View.VISIBLE) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected View buildCustomBottomView(Context ctx, UiTheme theme) {
        if (mNativePrettyEntry == null) return null;

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER);
        UiDsl.disableClipping(wrap);

        mPrettyGlassBtn = new TextView(ctx);
        String label = "靓号注册";
        if (mNativePrettyEntry instanceof TextView) {
            String t = LoginViewFinder.extractVisibleText((TextView) mNativePrettyEntry);
            if (!t.isEmpty()) label = t;
        }
        mPrettyGlassBtn.setText(label);
        mPrettyGlassBtn.setTextSize(13f);
        mPrettyGlassBtn.setGravity(Gravity.CENTER);
        int ph = UiDsl.dp(ctx, 20f);
        mPrettyGlassBtn.setPadding(ph, 0, ph, 0);
        PressMotion.attach(mPrettyGlassBtn, PressMotion.SCALE_PILL);
        mPrettyGlassBtn.setOnClickListener(v -> {
            try { mNativePrettyEntry.performClick(); } catch (Throwable ignored) {}
        });

        wrap.addView(mPrettyGlassBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 38f)));
        return wrap;
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));
        if (mPhoneBox != null) {
            mPhoneBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mPhoneRowBinder != null) mPhoneRowBinder.applyTheme(theme);
        if (mPrettyGlassBtn != null) {
            mPrettyGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mPrettyGlassBtn, theme, 999f, false));
            mPrettyGlassBtn.setTextColor(theme.textPrimary);
        }
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);
        updateRoundBtnActive();
    }

    @Override
    protected void onResumeChild() {
        if (mPhoneRowBinder != null) mPhoneRowBinder.refreshGeometry();
        updateRoundBtnActive();
    }

    @Override
    protected void onDetachChild() {
        if (mPhoneRowBinder != null) {
            mPhoneRowBinder.detach();
            mPhoneRowBinder = null;
        }
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null) return;
        boolean phoneOk = mPhoneRowBinder != null && mPhoneRowBinder.hasEnoughDigits();
        if (!phoneOk) {
            mRoundBtn.setActive(false);
        } else {
            mRoundBtn.syncActiveFromNativeButton(true);
        }
    }
}