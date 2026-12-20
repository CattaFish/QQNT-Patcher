package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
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
 * 短信验证码输入页 (SmsVerifySecondPageFragment) 专属页面组装器（兼容新旧版本，不强依赖固定资源 ID）。
 * 接管 6 位 VerifyCodeView 格子的磨砂焦点态与错误态，完整保留输入/粘贴/倒计时与底部入口逻辑。
 */
final class SmsVerifySecondPageRenderer extends LoginShellBase {

    private static final int[] FALLBACK_TITLE = new int[]{0x7f0a85b6};
    private static final int[] FALLBACK_HINT = new int[]{0x7f0a8efb, 0x7f0a85af};
    private static final int[] FALLBACK_VERIFY_CODE = new int[]{0x7f0a925c, 0x7f0a88f9};
    private static final int[] FALLBACK_RESEND_BTN = new int[]{0x7f0a0e43, 0x7f0a0df2};
    private static final int[] FALLBACK_OTHER_LAYOUT = new int[]{0x7f0a4349, 0x7f0a3d88};
    private static final int[] FALLBACK_SMS_UP_BTN = new int[]{0x7f0a0e88, 0x7f0a0e32};
    private static final int[] FALLBACK_OTHER_BTN = new int[]{0x7f0a0e14, 0x7f0a0dc7};
    private static final int[] FALLBACK_BACK_BTN = new int[]{0x7f0a096c, 0x7f0a0943};

    private static final int DEFAULT_ERROR_COLOR = Color.parseColor("#FFFF453A");

    private TextView mCardTitleTv;
    private View mTitleHairline;
    private TextView mSmsUpGlassBtn;
    private TextView mOtherGlassBtn;

    private TextView mNativeTitleTv;
    private TextView mNativeHintTv;
    private ViewGroup mNativeVerifyCodeView;
    private TextView mNativeResendTv;
    private View mNativeSmsUpBtn;
    private View mNativeOtherBtn;
    private View mNativeBackBtn;

    private boolean mShowSmsUpBtn = false;
    private boolean mShowOtherBtn = false;

    private final List<ViewGroup> mVerifyCells = new ArrayList<>();
    private final List<TextView> mVerifyCellTvs = new ArrayList<>();
    private Field mFieldActiveIndex;

    private GradientDrawable mCellNormalBg;
    private GradientDrawable mCellActiveBg;
    private GradientDrawable mCellErrorBg;
    private int mErrorColor = DEFAULT_ERROR_COLOR;
    private UiTheme mTheme;

    SmsVerifySecondPageRenderer() {
        super("zzz_custom_sms_second_shell");
    }

    @Override
    protected boolean useRoundActionButton() {
        return false;
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (root == null) return false;

        List<View> fieldViews = new ArrayList<>();
        if (fragment != null) {
            for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(fragment);
                        if (!(val instanceof View)) continue;
                        View v = (View) val;
                        if (mNativeVerifyCodeView == null && v instanceof ViewGroup
                                && f.getType().getName().endsWith("VerifyCodeView")) {
                            mNativeVerifyCodeView = (ViewGroup) v;
                        } else if (v != root && !fieldViews.contains(v)) {
                            fieldViews.add(v);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (mNativeVerifyCodeView == null) {
            View vc = findFirstByIds(root, FALLBACK_VERIFY_CODE, View.class);
            if (vc == null) vc = LoginViewFinder.findViewByTypeSuffix(root, "VerifyCodeView");
            if (vc instanceof ViewGroup) mNativeVerifyCodeView = (ViewGroup) vc;
        }
        if (mNativeVerifyCodeView == null) return false;

        for (View v : fieldViews) {
            if (v instanceof TextView && !(v instanceof EditText)) {
                TextView tv = (TextView) v;
                CharSequence cs = tv.getText();
                String txt = LoginViewFinder.extractTextAnyVisibility(tv);
                boolean isHintLike = !tv.hasOnClickListeners() && (cs instanceof Spanned || txt.contains("+"));
                if (mNativeHintTv == null && isHintLike) {
                    mNativeHintTv = tv;
                    continue;
                }
            }
            String label = LoginViewFinder.extractActionLabelAnyVisibility(v);
            if (mNativeSmsUpBtn == null && (label.contains("收不到") || label.contains("上行"))) {
                mNativeSmsUpBtn = v;
            } else if (mNativeOtherBtn == null && (label.contains("其他") || label.contains("验证方式"))) {
                mNativeOtherBtn = v;
            } else if (mNativeResendTv == null && v instanceof TextView && !(v instanceof EditText)
                    && v != mNativeHintTv
                    && (label.contains("重新") || label.contains("重发") || label.contains("获取")
                    || (v.hasOnClickListeners() && !label.contains("+")))) {
                mNativeResendTv = (TextView) v;
            } else if (mNativeBackBtn == null && v.hasOnClickListeners() && !(v instanceof TextView)
                    && !(v instanceof ViewGroup)) {
                mNativeBackBtn = v;
            }
        }

        if (mNativeHintTv == null) mNativeHintTv = findFirstByIds(root, FALLBACK_HINT, TextView.class);
        if (mNativeResendTv == null) mNativeResendTv = findFirstByIds(root, FALLBACK_RESEND_BTN, TextView.class);
        if (mNativeSmsUpBtn == null) mNativeSmsUpBtn = findFirstByIds(root, FALLBACK_SMS_UP_BTN, View.class);
        if (mNativeOtherBtn == null) mNativeOtherBtn = findFirstByIds(root, FALLBACK_OTHER_BTN, View.class);

        mShowSmsUpBtn = isEffectivelyVisible(mNativeSmsUpBtn);
        View otherLayout = findFirstByIds(root, FALLBACK_OTHER_LAYOUT, View.class);
        mShowOtherBtn = isEffectivelyVisible(mNativeOtherBtn)
                && (otherLayout == null || otherLayout.getVisibility() == View.VISIBLE);

        if (mNativeBackBtn == null) {
            for (int id : FALLBACK_BACK_BTN) {
                View v = root.findViewById(id);
                if (v != null && v != mNativeVerifyCodeView && v != mNativeResendTv
                        && v != mNativeSmsUpBtn && v != mNativeOtherBtn && v.hasOnClickListeners()) {
                    mNativeBackBtn = v;
                    break;
                }
            }
        }
        if (mNativeBackBtn == null) {
            mNativeBackBtn = LoginViewFinder.findBackButton(
                    root, 0, mNativeVerifyCodeView, mNativeResendTv, mNativeSmsUpBtn, mNativeOtherBtn);
        }

        mNativeTitleTv = findTitleTextView(root);
        if (mNativeTitleTv == null) {
            TextView cand = findFirstByIds(root, FALLBACK_TITLE, TextView.class);
            if (cand != null && cand != mNativeHintTv && cand != mNativeResendTv
                    && cand != mNativeSmsUpBtn && cand != mNativeOtherBtn && !cand.hasOnClickListeners()) {
                mNativeTitleTv = cand;
            }
        }

        resolveVerifyCodeReflect();
        return true;
    }

    private TextView findTitleTextView(View v) {
        if (v == null || v == mNativeVerifyCodeView || v == mNativeHintTv || v == mNativeResendTv
                || v == mNativeSmsUpBtn || v == mNativeOtherBtn || v == mNativeBackBtn) {
            return null;
        }
        if (v instanceof TextView && !(v instanceof EditText)) {
            TextView tv = (TextView) v;
            if (!tv.hasOnClickListeners() && !LoginViewFinder.extractTextAnyVisibility(tv).isEmpty()) {
                return tv;
            }
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findTitleTextView(vg.getChildAt(i));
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

    private static boolean isEffectivelyVisible(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        ViewParent p = v.getParent();
        while (p instanceof View) {
            if (((View) p).getVisibility() != View.VISIBLE) return false;
            p = p.getParent();
        }
        return true;
    }

    private void resolveVerifyCodeReflect() {
        if (mNativeVerifyCodeView == null) return;
        try {
            Field fIdx = mNativeVerifyCodeView.getClass().getDeclaredField("f");
            if (fIdx.getType() == int.class) {
                fIdx.setAccessible(true);
                mFieldActiveIndex = fIdx;
            }
        } catch (Throwable ignored) {}

        mVerifyCells.clear();
        mVerifyCellTvs.clear();
        for (int i = 0; i < mNativeVerifyCodeView.getChildCount(); i++) {
            View child = mNativeVerifyCodeView.getChildAt(i);
            if (child instanceof RelativeLayout) {
                ViewGroup cell = (ViewGroup) child;
                mVerifyCells.add(cell);
                mVerifyCellTvs.add(findDirectDigitTextView(cell));
            }
        }
    }

    private static TextView findDirectDigitTextView(ViewGroup cell) {
        for (int i = 0; i < cell.getChildCount(); i++) {
            View c = cell.getChildAt(i);
            if (c instanceof TextView && !(c instanceof EditText)) {
                return (TextView) c;
            }
        }
        return null;
    }

    @Override protected View getNativeLoginButton() { return null; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        String title = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        if (title.isEmpty()) title = "输入短信验证码";

        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText(title);
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.05f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 10f));

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 14f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        card.addView(mTitleHairline, lineLp);

        if (mNativeHintTv != null && !LoginViewFinder.extractTextAnyVisibility(mNativeHintTv).isEmpty()) {
            mSnapshot.moveTo(mNativeHintTv, card, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 16f));
            mNativeHintTv.setGravity(Gravity.CENTER);
            mNativeHintTv.setTextSize(13f);
            mNativeHintTv.setVisibility(View.VISIBLE);
        }

        mSnapshot.moveTo(mNativeVerifyCodeView, card, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 14f));
        mNativeVerifyCodeView.setVisibility(View.VISIBLE);
        if (mNativeVerifyCodeView instanceof LinearLayout) {
            mSnapshot.recordStyleOnly(mNativeVerifyCodeView);
            ((LinearLayout) mNativeVerifyCodeView).setGravity(Gravity.CENTER);
        }
        setupVerifyCodeCells(ctx);

        if (mNativeResendTv != null) {
            LinearLayout resendRow = new LinearLayout(ctx);
            resendRow.setOrientation(LinearLayout.HORIZONTAL);
            resendRow.setGravity(Gravity.CENTER);
            mSnapshot.moveTo(mNativeResendTv, resendRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 36f)));
            mNativeResendTv.setGravity(Gravity.CENTER);
            mNativeResendTv.setTextSize(13f);
            mNativeResendTv.setPadding(UiDsl.dp(ctx, 16f), 0, UiDsl.dp(ctx, 16f), 0);
            mNativeResendTv.setVisibility(View.VISIBLE);
            card.addView(resendRow, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 2f));
            guardResendAppearance();
        }
    }

    private void setupVerifyCodeCells(Context ctx) {
        int cellH = UiDsl.dp(ctx, 50f);
        int gap = UiDsl.dp(ctx, 3.5f);
        int count = mVerifyCells.size();
        for (int i = 0; i < count; i++) {
            final int index = i;
            final ViewGroup cell = mVerifyCells.get(i);
            final TextView digitTv = mVerifyCellTvs.get(i);
            mSnapshot.recordStyleOnly(cell);
            if (digitTv != null) mSnapshot.recordStyleOnly(digitTv);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cellH, 1.0f);
            lp.leftMargin = (i == 0) ? 0 : gap;
            lp.rightMargin = (i == count - 1) ? 0 : gap;
            cell.setLayoutParams(lp);

            final ViewTreeObserver vto = cell.getViewTreeObserver();
            final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
                syncSingleCellAppearance(index, cell, digitTv);
                return true;
            };
            vto.addOnPreDrawListener(preDraw);
            mSnapshot.addCleanup(() -> {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else cell.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
            });
        }
    }

    private void syncSingleCellAppearance(int index, ViewGroup cell, TextView digitTv) {
        if (mCellNormalBg == null) return;
        if (digitTv != null && digitTv.getBackground() != null) {
            digitTv.setBackground(null);
        }
        boolean isError = (digitTv != null && (digitTv.getCurrentTextColor() == mErrorColor
                || digitTv.getCurrentTextColor() == DEFAULT_ERROR_COLOR));
        int activeIdx = readActiveIndex();
        GradientDrawable expected = isError ? mCellErrorBg : (index == activeIdx ? mCellActiveBg : mCellNormalBg);
        if (cell.getBackground() != expected) {
            cell.setBackground(expected);
        }
    }

    private int readActiveIndex() {
        if (mFieldActiveIndex != null && mNativeVerifyCodeView != null) {
            try {
                return mFieldActiveIndex.getInt(mNativeVerifyCodeView);
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private void guardResendAppearance() {
        if (mNativeResendTv == null) return;
        final ViewTreeObserver vto = mNativeResendTv.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            syncResendColor();
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        mSnapshot.addCleanup(() -> {
            try {
                if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                else mNativeResendTv.getViewTreeObserver().removeOnPreDrawListener(preDraw);
            } catch (Throwable ignored) {}
        });

        mSnapshot.addTextWatcher(mNativeResendTv, new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                syncResendColor();
            }
        });
    }

    private void syncResendColor() {
        if (mTheme == null || mNativeResendTv == null) return;
        int targetColor = mNativeResendTv.isEnabled() ? mTheme.accentTextColor : mTheme.textHint;
        if (mNativeResendTv.getCurrentTextColor() != targetColor) {
            mNativeResendTv.setTextColor(targetColor);
        }
    }

    @Override
    protected View buildCustomBottomView(Context ctx, UiTheme theme) {
        if (!mShowSmsUpBtn && !mShowOtherBtn) return null;

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        UiDsl.disableClipping(row);

        int btnH = UiDsl.dp(ctx, 38f);
        int ph = UiDsl.dp(ctx, 18f);

        if (mShowSmsUpBtn && mNativeSmsUpBtn != null) {
            mSmsUpGlassBtn = new TextView(ctx);
            String label = LoginViewFinder.extractActionLabelAnyVisibility(mNativeSmsUpBtn);
            mSmsUpGlassBtn.setText(label.isEmpty() ? "收不到短信验证码?" : label);
            mSmsUpGlassBtn.setTextSize(12.5f);
            mSmsUpGlassBtn.setSingleLine(true);
            mSmsUpGlassBtn.setGravity(Gravity.CENTER);
            mSmsUpGlassBtn.setPadding(ph, 0, ph, 0);
            PressMotion.attach(mSmsUpGlassBtn, PressMotion.SCALE_PILL);
            mSmsUpGlassBtn.setOnClickListener(v -> {
                try { mNativeSmsUpBtn.performClick(); } catch (Throwable ignored) {}
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, btnH);
            if (mShowOtherBtn) lp.rightMargin = UiDsl.dp(ctx, 12f);
            row.addView(mSmsUpGlassBtn, lp);
        }

        if (mShowOtherBtn && mNativeOtherBtn != null) {
            mOtherGlassBtn = new TextView(ctx);
            String label = LoginViewFinder.extractActionLabelAnyVisibility(mNativeOtherBtn);
            mOtherGlassBtn.setText(label.isEmpty() ? "其他验证方式" : label);
            mOtherGlassBtn.setTextSize(12.5f);
            mOtherGlassBtn.setSingleLine(true);
            mOtherGlassBtn.setGravity(Gravity.CENTER);
            mOtherGlassBtn.setPadding(ph, 0, ph, 0);
            PressMotion.attach(mOtherGlassBtn, PressMotion.SCALE_PILL);
            mOtherGlassBtn.setOnClickListener(v -> {
                try { mNativeOtherBtn.performClick(); } catch (Throwable ignored) {}
            });
            row.addView(mOtherGlassBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, btnH));
        }

        return row;
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        mTheme = theme;
        mErrorColor = theme.dangerColor;
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        restyleHintText(theme);

        mCellNormalBg = UiDsl.roundedRect(ctx, theme.inputBgColor, 12f, theme.inputStrokeColor, 1f);
        mCellActiveBg = UiDsl.roundedRect(ctx, theme.inputBgColor, 12f, theme.accentTextColor, 1.8f);
        mCellErrorBg = UiDsl.roundedRect(
                ctx,
                Color.argb(38, Color.red(mErrorColor), Color.green(mErrorColor), Color.blue(mErrorColor)),
                12f, mErrorColor, 1.8f);

        applyVerifyCodeColors(theme.textPrimary, mErrorColor);
        for (int i = 0; i < mVerifyCells.size(); i++) {
            syncSingleCellAppearance(i, mVerifyCells.get(i), mVerifyCellTvs.get(i));
        }

        if (mNativeResendTv != null) {
            mNativeResendTv.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 999f, theme.inputStrokeColor, 1f));
            syncResendColor();
        }
        if (mSmsUpGlassBtn != null) {
            mSmsUpGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mSmsUpGlassBtn, theme, 999f, false));
            mSmsUpGlassBtn.setTextColor(theme.textPrimary);
        }
        if (mOtherGlassBtn != null) {
            mOtherGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mOtherGlassBtn, theme, 999f, false));
            mOtherGlassBtn.setTextColor(theme.textPrimary);
        }
    }

    @Override
    protected void onResumeChild() {
        if (mTheme != null) restyleHintText(mTheme);
    }

    private void restyleHintText(UiTheme theme) {
        if (mNativeHintTv == null) return;
        mNativeHintTv.setTextColor(theme.textSecondary);
        CharSequence cs = mNativeHintTv.getText();
        if (cs instanceof Spanned) {
            Spanned sp = (Spanned) cs;
            ForegroundColorSpan[] spans = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
            if (spans != null && spans.length > 0) {
                int start = sp.getSpanStart(spans[0]);
                int end = sp.getSpanEnd(spans[0]);
                SpannableString clean = new SpannableString(cs.toString());
                if (start >= 0 && end > start && end <= clean.length()) {
                    clean.setSpan(new ForegroundColorSpan(theme.textPrimary), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                mNativeHintTv.setText(clean);
            }
        }
    }

    private void applyVerifyCodeColors(int normalColor, int wrongColor) {
        if (mNativeVerifyCodeView == null) return;
        try {
            mNativeVerifyCodeView.getClass().getMethod("setDigitTextColorNormal", int.class).invoke(mNativeVerifyCodeView, normalColor);
            mNativeVerifyCodeView.getClass().getMethod("setDigitTextColorWrong", int.class).invoke(mNativeVerifyCodeView, wrongColor);
        } catch (Throwable ignored) {}
    }
}