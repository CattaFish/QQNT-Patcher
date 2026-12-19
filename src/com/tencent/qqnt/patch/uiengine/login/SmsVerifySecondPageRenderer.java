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
import java.util.ArrayList;
import java.util.List;

/**
 * 短信验证码输入页 (SmsVerifySecondPageFragment) 专属页面组装器。
 * 接管 6 位 VerifyCodeView 格子的磨砂焦点态与错误态，同时完整保留输入/粘贴/倒计时原生逻辑。
 */
final class SmsVerifySecondPageRenderer extends LoginShellBase {

    private static final int FALLBACK_TITLE = 0x7f0a85b6;
    private static final int FALLBACK_HINT = 0x7f0a85af;
    private static final int FALLBACK_VERIFY_CODE = 0x7f0a88f9;
    private static final int FALLBACK_RESEND_BTN = 0x7f0a0df2;
    private static final int FALLBACK_OTHER_LAYOUT = 0x7f0a3d88;
    private static final int FALLBACK_SMS_UP_BTN = 0x7f0a0e32;
    private static final int FALLBACK_OTHER_BTN = 0x7f0a0dc7;
    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;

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

        View vc = root.findViewById(FALLBACK_VERIFY_CODE);
        if (vc == null) {
            vc = LoginViewFinder.findViewByTypeSuffix(root, "VerifyCodeView");
        }
        if (!(vc instanceof ViewGroup)) return false;
        mNativeVerifyCodeView = (ViewGroup) vc;

        View t = root.findViewById(FALLBACK_TITLE);
        if (t instanceof TextView) mNativeTitleTv = (TextView) t;
        View h = root.findViewById(FALLBACK_HINT);
        if (h instanceof TextView) mNativeHintTv = (TextView) h;
        View r = root.findViewById(FALLBACK_RESEND_BTN);
        if (r instanceof TextView) mNativeResendTv = (TextView) r;

        mNativeSmsUpBtn = root.findViewById(FALLBACK_SMS_UP_BTN);
        mShowSmsUpBtn = isEffectivelyVisible(mNativeSmsUpBtn);

        mNativeOtherBtn = root.findViewById(FALLBACK_OTHER_BTN);
        View otherLayout = root.findViewById(FALLBACK_OTHER_LAYOUT);
        mShowOtherBtn = isEffectivelyVisible(mNativeOtherBtn)
                && (otherLayout == null || otherLayout.getVisibility() == View.VISIBLE);

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN, mNativeVerifyCodeView, mNativeResendTv, mNativeSmsUpBtn, mNativeOtherBtn);

        resolveVerifyCodeReflect();
        return true;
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
            String label = (mNativeSmsUpBtn instanceof TextView)
                    ? LoginViewFinder.extractTextAnyVisibility((TextView) mNativeSmsUpBtn) : "";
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
            String label = (mNativeOtherBtn instanceof TextView)
                    ? LoginViewFinder.extractTextAnyVisibility((TextView) mNativeOtherBtn) : "";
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