package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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
 * 短信验证确认前置页 (SmsVerifyFirstPageFragment) 专属页面组装器（兼容新旧版本，不强依赖固定资源 ID）。
 */
final class SmsVerifyFirstPageRenderer extends LoginShellBase {

    private static final int[] FALLBACK_TITLE = new int[]{0x7f0a85b6};
    private static final int[] FALLBACK_HINT = new int[]{0x7f0a8efb, 0x7f0a85af};
    private static final int[] FALLBACK_CODE = new int[]{0x7f0a8b6a, 0x7f0a8254};
    private static final int[] FALLBACK_PHONE = new int[]{0x7f0a8d8a, 0x7f0a8459};
    private static final int[] FALLBACK_CONFIRM_BTN = new int[]{0x7f0a175e, 0x7f0a150d};
    private static final int[] FALLBACK_OTHER_BTN = new int[]{0x7f0a0e14, 0x7f0a0dc7};
    private static final int[] FALLBACK_BACK_BTN = new int[]{0x7f0a096c, 0x7f0a0943};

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

        List<TextView> plainTexts = new ArrayList<>();
        List<TextView> clickTexts = new ArrayList<>();

        if (fragment != null) {
            for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(fragment);
                        if (!(val instanceof View)) continue;
                        View v = (View) val;
                        if (mNativeConfirmBtn == null && (v instanceof Button || f.getType().getName().endsWith("QUIButton"))) {
                            mNativeConfirmBtn = v;
                        } else if (v instanceof TextView && !(v instanceof Button)) {
                            TextView tv = (TextView) v;
                            if (tv.hasOnClickListeners()) clickTexts.add(tv);
                            else plainTexts.add(tv);
                        } else if (mNativeBackBtn == null && v != root && v.hasOnClickListeners()
                                && !(v instanceof Button)) {
                            mNativeBackBtn = v;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (mNativeConfirmBtn == null) mNativeConfirmBtn = findFirstByIds(root, FALLBACK_CONFIRM_BTN, View.class);
        if (mNativeConfirmBtn == null) mNativeConfirmBtn = LoginViewFinder.findViewByTypeSuffix(root, "QUIButton");
        if (mNativeConfirmBtn == null) return false;

        for (TextView tv : clickTexts) {
            String txt = LoginViewFinder.extractTextAnyVisibility(tv);
            if (mNativeOtherBtn == null && (txt.contains("其他") || txt.contains("验证方式") || tv.hasOnClickListeners())) {
                mNativeOtherBtn = tv;
            }
        }
        if (mNativeOtherBtn == null) mNativeOtherBtn = findFirstByIds(root, FALLBACK_OTHER_BTN, TextView.class);

        for (TextView tv : plainTexts) {
            String txt = LoginViewFinder.extractTextAnyVisibility(tv);
            if (mNativeCodeTv == null && txt.startsWith("+")) {
                mNativeCodeTv = tv;
            }
        }
        if (mNativeCodeTv == null) mNativeCodeTv = findFirstByIds(root, FALLBACK_CODE, TextView.class);

        ViewGroup phoneParent = (mNativeCodeTv != null && mNativeCodeTv.getParent() instanceof ViewGroup)
                ? (ViewGroup) mNativeCodeTv.getParent() : null;
        for (TextView tv : plainTexts) {
            if (tv == mNativeCodeTv) continue;
            if (phoneParent != null && tv.getParent() == phoneParent) {
                mNativePhoneTv = tv;
                break;
            }
        }
        if (mNativePhoneTv == null) mNativePhoneTv = findFirstByIds(root, FALLBACK_PHONE, TextView.class);

        for (TextView tv : plainTexts) {
            if (tv == mNativeCodeTv || tv == mNativePhoneTv) continue;
            if (phoneParent == null || tv.getParent() != phoneParent) {
                mNativeHintTv = tv;
                break;
            }
        }
        if (mNativeHintTv == null) mNativeHintTv = findFirstByIds(root, FALLBACK_HINT, TextView.class);

        if (mNativeBackBtn == null) {
            for (int id : FALLBACK_BACK_BTN) {
                View v = root.findViewById(id);
                if (v != null && v != mNativeConfirmBtn && v != mNativeOtherBtn && v.hasOnClickListeners()) {
                    mNativeBackBtn = v;
                    break;
                }
            }
        }
        if (mNativeBackBtn == null) {
            mNativeBackBtn = LoginViewFinder.findBackButton(root, 0, mNativeConfirmBtn, mNativeOtherBtn);
        }

        mNativeTitleTv = findTitleTextView(root, phoneParent);
        if (mNativeTitleTv == null) {
            TextView cand = findFirstByIds(root, FALLBACK_TITLE, TextView.class);
            if (cand != null && cand != mNativeCodeTv && cand != mNativePhoneTv
                    && cand != mNativeHintTv && cand != mNativeOtherBtn && !cand.hasOnClickListeners()) {
                mNativeTitleTv = cand;
            }
        }
        return true;
    }

    private TextView findTitleTextView(View v, View phoneParent) {
        if (v == null || v == phoneParent || v == mNativeConfirmBtn || v == mNativeOtherBtn
                || v == mNativeHintTv || v == mNativeCodeTv || v == mNativePhoneTv || v == mNativeBackBtn) {
            return null;
        }
        if (v instanceof TextView && !(v instanceof Button)) {
            TextView tv = (TextView) v;
            if (!tv.hasOnClickListeners() && !LoginViewFinder.extractTextAnyVisibility(tv).isEmpty()) {
                return tv;
            }
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findTitleTextView(vg.getChildAt(i), phoneParent);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends View> T findFirstByIds(View root, int[] ids, Class<T> type) {
        for (int id : ids) {
            View v = root.findViewById(id);
            if (type.isInstance(v)) return (T) v;
        }
        return null;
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

        if (mNativeHintTv != null) {
            mSnapshot.moveTo(mNativeHintTv, card, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 4f));
            mNativeHintTv.setGravity(Gravity.CENTER);
            mNativeHintTv.setTextSize(12.5f);
            syncHintVisibility();
            // 9.3.85 中 Q 提示文案会在 onCreateView 约 1s 后异步回调写入
            mSnapshot.addTextWatcher(mNativeHintTv, new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    syncHintVisibility();
                }
            });
        }
    }

    private void syncHintVisibility() {
        if (mNativeHintTv == null) return;
        boolean hasText = !LoginViewFinder.extractTextAnyVisibility(mNativeHintTv).isEmpty();
        mNativeHintTv.setVisibility(hasText ? View.VISIBLE : View.GONE);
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