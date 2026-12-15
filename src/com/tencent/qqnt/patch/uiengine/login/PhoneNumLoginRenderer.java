package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LogoImageHelper;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 手机号登录页 (PhoneNumLoginFragment) 专属页面组装器：
 * - 完整支持一态（手机号+区号+协议）与二态（锁定手机号+密码+短信验证码登录）
 * - 手机号输入行几何规范与原生回调守护委托给 PhoneInputRowBinder
 * - 卡片顶部使用 21sp 居中大标题 + 无色极细渐隐发丝分割线
 */
final class PhoneNumLoginRenderer extends LoginShellBase {

    private static final int ID_BACK_BTN = 0x7f0a0943;
    private static final int ID_TOP_RIGHT_TV = 0x7f0a41a8;
    private static final int ID_TITLE_TV = 0x7f0a41a7;
    private static final int ID_SUBTITLE_TV = 0x7f0a41b2;
    private static final int ID_PHONE_ROW = 0x7f0a4f73;
    private static final int ID_COUNTRY_BOX = 0x7f0a111e;
    private static final int ID_COUNTRY_CODE_TV = 0x7f0a16aa;
    private static final int ID_COUNTRY_ARROW_IV = 0x7f0a16a9;
    private static final int ID_PHONE_CLEAR_IV = 0x7f0a4f70;
    private static final int ID_SMS_LOGIN_TV = 0x7f0a74a0;

    private static final float PWD_TEXT_SP = 16.0f;

    private FrameLayout mAvatarRing;
    private ImageView mAvatarIv;
    private TextView mCardTitleTv;
    private TextView mCardSubTitleTv;
    private View mTitleHairline;
    private FrameLayout mPhoneBox;
    private FrameLayout mPwdBox;
    private TextView mSmsLoginBtn;

    private PhoneInputRowBinder mPhoneRowBinder;

    private ViewGroup mNativePhoneRow;
    private LinearLayout mNativeCountryBox;
    private TextView mNativeCountryCodeTv;
    private ImageView mNativeCountryArrowIv;
    private EditText mNativePhoneEt;
    private ImageView mNativePhoneClearIv;

    private ViewGroup mNativePwdRow;
    private EditText mNativePwdEt;
    private View mNativeLoginBtn;
    private View mNativePrivacyCheckBox;
    private ViewGroup mNativePrivacyRow;
    private TextView mNativeSmsLoginTv;
    private View mNativeBottomActions;
    private View mNativeBackBtn;
    private TextView mNativeTopRightTv;
    private TextView mNativeTitleTv;
    private TextView mNativeSubTitleTv;

    private boolean mIsFirstState = true;
    private String mPresetUin = "";
    private final AtomicInteger mAvatarReqSeq = new AtomicInteger(0);

    PhoneNumLoginRenderer() {
        super("zzz_custom_phone_login_shell");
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
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    String typeName = f.getType().getName();
                    if (mNativePhoneEt == null && typeName.endsWith("ConfigClearableEditText")
                            && !typeName.endsWith("PastablePwdEditText") && val instanceof EditText) {
                        mNativePhoneEt = (EditText) val;
                    } else if (mNativePwdEt == null && typeName.endsWith("PastablePwdEditText") && val instanceof EditText) {
                        mNativePwdEt = (EditText) val;
                    } else if (mNativeLoginBtn == null && typeName.endsWith("QUIButton")) {
                        mNativeLoginBtn = v;
                    } else if (mNativePrivacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                        mNativePrivacyCheckBox = v;
                    } else if (mNativeBottomActions == null && typeName.endsWith("LoginPageBottomMoreActionsView")) {
                        mNativeBottomActions = v;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativePhoneEt == null || mNativeLoginBtn == null) return false;

        mNativePhoneRow = resolveContainer(mNativePhoneEt, root, 8, mNativeLoginBtn, null, null);
        if (mNativePhoneRow == null) {
            View byId = root.findViewById(ID_PHONE_ROW);
            if (byId instanceof ViewGroup) mNativePhoneRow = (ViewGroup) byId;
        }
        if (mNativePhoneRow == null) return false;

        View countryV = mNativePhoneRow.findViewById(ID_COUNTRY_BOX);
        mNativeCountryBox = (countryV instanceof LinearLayout)
                ? (LinearLayout) countryV : LoginViewFinder.findFirstLinearWithText(mNativePhoneRow);
        if (mNativeCountryBox != null) {
            View codeV = mNativeCountryBox.findViewById(ID_COUNTRY_CODE_TV);
            mNativeCountryCodeTv = (codeV instanceof TextView)
                    ? (TextView) codeV : LoginViewFinder.findFirstChildOfType(mNativeCountryBox, TextView.class);
            View arrowV = mNativeCountryBox.findViewById(ID_COUNTRY_ARROW_IV);
            mNativeCountryArrowIv = (arrowV instanceof ImageView)
                    ? (ImageView) arrowV : LoginViewFinder.findFirstChildOfType(mNativeCountryBox, ImageView.class);
        }

        View clearV = mNativePhoneRow.findViewById(ID_PHONE_CLEAR_IV);
        mNativePhoneClearIv = (clearV instanceof ImageView)
                ? (ImageView) clearV : LoginViewFinder.findDirectChildImageView(mNativePhoneRow);

        mNativePwdRow = resolveContainer(mNativePwdEt, root, 6, mNativePhoneRow, mNativeLoginBtn, null);
        mNativePrivacyRow = resolveContainer(mNativePrivacyCheckBox, root, 5, mNativePhoneRow, mNativePwdEt, mNativeLoginBtn);

        mNativeBackBtn = root.findViewById(ID_BACK_BTN);
        View topRightV = root.findViewById(ID_TOP_RIGHT_TV);
        if (topRightV instanceof TextView) mNativeTopRightTv = (TextView) topRightV;
        View titleV = root.findViewById(ID_TITLE_TV);
        if (titleV instanceof TextView) mNativeTitleTv = (TextView) titleV;
        View subTitleV = root.findViewById(ID_SUBTITLE_TV);
        if (subTitleV instanceof TextView) mNativeSubTitleTv = (TextView) subTitleV;

        View smsV = root.findViewById(ID_SMS_LOGIN_TV);
        mNativeSmsLoginTv = (smsV instanceof TextView) ? (TextView) smsV : findFallbackSmsLoginTextView(fragment);

        mIsFirstState = resolveIsFirstState(fragment);
        mPresetUin = resolvePresetUin(fragment);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }
    @Override protected TextView getNativeTopRightAction() { return mNativeTopRightTv; }

    @Override
    protected View buildHeaderView(Context ctx, UiTheme theme) {
        if (mIsFirstState || !LogoImageHelper.isValidQqNumber(mPresetUin)) {
            mAvatarRing = null;
            mAvatarIv = null;
            return null;
        }
        int size = UiDsl.dp(ctx, 88f);
        mAvatarRing = new FrameLayout(ctx);
        int pad = UiDsl.dp(ctx, 2.5f);
        mAvatarRing.setPadding(pad, pad, pad, pad);

        mAvatarIv = new ImageView(ctx);
        mAvatarIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mAvatarRing.addView(mAvatarIv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mAvatarRing.setClickable(true);
        PressMotion.attach(mAvatarRing, PressMotion.SCALE_BOTTOM_BTN);

        LinearLayout.LayoutParams lp = UiDsl.linearLp(ctx, size, size, 0f, 18f);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        mAvatarRing.setLayoutParams(lp);
        return mAvatarRing;
    }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        // 1. 卡片顶部标题与无色极细渐隐分割线
        String titleText = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        String subTitleText = LoginViewFinder.extractVisibleText(mNativeSubTitleTv);
        if (titleText.isEmpty()) {
            titleText = mIsFirstState ? "手机号登录" : "输入密码登录";
        }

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

        // 2. 手机号输入行
        mPhoneBox = new FrameLayout(ctx);
        mPhoneBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mPhoneBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f),
                0f, mIsFirstState ? 10f : 12f));

        mSnapshot.moveTo(mNativePhoneRow, mPhoneBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativePhoneRow.setBackground(null);
        mNativePhoneRow.setPadding(0, 0, 0, 0);
        mNativePhoneRow.setVisibility(View.VISIBLE);

        mPhoneRowBinder = new PhoneInputRowBinder(
                mSnapshot, mNativePhoneRow, mNativeCountryBox,
                mNativeCountryCodeTv, mNativeCountryArrowIv, mNativePhoneEt, mNativePhoneClearIv);
        mPhoneRowBinder.bind(ctx, this::updateRoundBtnActive);

        // 3. 二态密码输入行
        if (!mIsFirstState && mNativePwdEt != null) {
            mPwdBox = new FrameLayout(ctx);
            mPwdBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
            card.addView(mPwdBox, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 8f));

            if (mNativePwdRow != null) {
                mSnapshot.moveTo(mNativePwdRow, mPwdBox, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                mNativePwdRow.setBackground(null);
                mNativePwdRow.setPadding(mNativePwdRow.getPaddingLeft(), 0, mNativePwdRow.getPaddingRight(), 0);
                mNativePwdRow.setVisibility(View.VISIBLE);
                normalizePwdActionIcons(ctx, mNativePwdRow);
            } else {
                mSnapshot.moveTo(mNativePwdEt, mPwdBox, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            mNativePwdEt.setBackground(null);
            mNativePwdEt.setVisibility(View.VISIBLE);
            normalizeEditTextVerticalCenter(mNativePwdEt);
            LoginViewFinder.setTextSizeSpIfNeeded(mNativePwdEt, PWD_TEXT_SP);

            mSnapshot.addTextWatcher(mNativePwdEt, new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    LoginViewFinder.setTextSizeSpIfNeeded(mNativePwdEt, PWD_TEXT_SP);
                    updateRoundBtnActive();
                }
            });
        }

        // 4. 二态短信验证码登录入口
        if (mNativeSmsLoginTv != null && mNativeSmsLoginTv.getVisibility() == View.VISIBLE) {
            LinearLayout smsRow = new LinearLayout(ctx);
            smsRow.setOrientation(LinearLayout.HORIZONTAL);
            smsRow.setGravity(Gravity.END);

            mSmsLoginBtn = new TextView(ctx);
            String smsLabel = LoginViewFinder.extractVisibleText(mNativeSmsLoginTv);
            mSmsLoginBtn.setText(smsLabel.isEmpty() ? "短信验证码登录" : smsLabel);
            mSmsLoginBtn.setTextSize(12.5f);
            mSmsLoginBtn.setPadding(UiDsl.dp(ctx, 6f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f));
            mSmsLoginBtn.setOnClickListener(v -> {
                try { mNativeSmsLoginTv.performClick(); } catch (Throwable ignored) {}
            });
            smsRow.addView(mSmsLoginBtn);
            card.addView(smsRow, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 2f));
        }

        // 5. 一态隐私协议行
        if (mNativePrivacyRow != null && mNativePrivacyRow.getVisibility() == View.VISIBLE) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mAvatarRing != null) {
            mAvatarRing.setBackground(UiDsl.roundedRect(ctx, Color.TRANSPARENT, 999f, theme.primaryStrokeColor, 1.5f));
        }
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mCardSubTitleTv != null) mCardSubTitleTv.setTextColor(theme.textSecondary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        if (mPhoneBox != null) {
            mPhoneBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mPwdBox != null) {
            mPwdBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mPhoneRowBinder != null) mPhoneRowBinder.applyTheme(theme);

        if (mNativePwdEt != null) {
            mNativePwdEt.setTextColor(theme.textPrimary);
            mNativePwdEt.setHintTextColor(theme.textHint);
        }
        if (mSmsLoginBtn != null) mSmsLoginBtn.setTextColor(theme.accentTextColor);

        tintChildImageViews(mNativePwdRow, theme.textSecondary);
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);

        updateRoundBtnActive();
        loadHeaderAvatar(ctx);
    }

    @Override
    protected void onResumeChild() {
        if (mPhoneRowBinder != null) mPhoneRowBinder.refreshGeometry();
        updateRoundBtnActive();
    }

    @Override
    protected void onDetachChild() {
        mAvatarReqSeq.incrementAndGet();
        if (mPhoneRowBinder != null) {
            mPhoneRowBinder.detach();
            mPhoneRowBinder = null;
        }
    }

    private void loadHeaderAvatar(Context ctx) {
        if (mAvatarIv == null || ctx == null || mIsFirstState || !LogoImageHelper.isValidQqNumber(mPresetUin)) return;
        Bitmap cached = LogoImageHelper.getCachedQqAvatar(mPresetUin);
        if (cached != null) {
            mAvatarIv.setImageBitmap(cached);
            return;
        }
        Bitmap penguin = LogoImageHelper.loadDefaultPenguinAvatar(ctx);
        if (penguin != null) mAvatarIv.setImageBitmap(penguin);

        final int seq = mAvatarReqSeq.incrementAndGet();
        LogoImageHelper.loadQqAvatarAsync(mPresetUin, (uin, bmp) -> {
            if (!mAttached || seq != mAvatarReqSeq.get() || mAvatarIv == null || bmp == null) return;
            mAvatarIv.animate().cancel();
            mAvatarIv.setAlpha(0.65f);
            mAvatarIv.setImageBitmap(bmp);
            mAvatarIv.animate().alpha(1.0f).setDuration(160L).start();
        });
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null) return;
        boolean phoneOk = mPhoneRowBinder != null && mPhoneRowBinder.hasEnoughDigits();
        boolean pwdOk = mIsFirstState
                || (mNativePwdEt != null && mNativePwdEt.getText() != null && mNativePwdEt.getText().length() > 0);
        mRoundBtn.syncActiveFromNativeButton(phoneOk && pwdOk);
    }

    private static ViewGroup resolveContainer(
            View child, ViewGroup root, int maxChildren, View excl1, View excl2, View excl3) {
        if (child == null || !(child.getParent() instanceof ViewGroup)) return null;
        ViewGroup p = (ViewGroup) child.getParent();
        if (p == root || p.getChildCount() > maxChildren) return null;
        if (p == excl1 || isDescendant(p, excl1) || isDescendant(p, excl2) || isDescendant(p, excl3)) return null;
        return p;
    }

    private boolean resolveIsFirstState(Object fragment) {
        try {
            Method m = fragment.getClass().getMethod("Od");
            if (m.getReturnType() == boolean.class) {
                Object res = m.invoke(fragment);
                if (res instanceof Boolean) return (Boolean) res;
            }
        } catch (Throwable ignored) {}
        return mNativePwdRow == null || mNativePwdRow.getVisibility() != View.VISIBLE;
    }

    private String resolvePresetUin(Object fragment) {
        if (mActivity != null) {
            try {
                Intent intent = mActivity.getIntent();
                if (intent != null) {
                    String uin = intent.getStringExtra("uin");
                    if (LogoImageHelper.isValidQqNumber(uin)) return uin.trim();
                }
            } catch (Throwable ignored) {}
        }
        try {
            for (String fieldName : new String[]{"g0", "k0"}) {
                Field f = fragment.getClass().getDeclaredField(fieldName);
                if (f.getType() == String.class) {
                    f.setAccessible(true);
                    Object v = f.get(fragment);
                    if (v instanceof String && LogoImageHelper.isValidQqNumber(((String) v).trim())) {
                        return ((String) v).trim();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private TextView findFallbackSmsLoginTextView(Object fragment) {
        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof TextView) || val instanceof EditText || val instanceof android.widget.Button) continue;
                    TextView tv = (TextView) val;
                    if (tv == mNativeCountryCodeTv || tv == mNativeTopRightTv
                            || tv == mNativeTitleTv || tv == mNativeSubTitleTv) continue;
                    if (isDescendant(mNativePhoneRow, tv) || isDescendant(mNativePwdRow, tv)
                            || isDescendant(mNativePrivacyRow, tv)) continue;
                    return tv;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }
}