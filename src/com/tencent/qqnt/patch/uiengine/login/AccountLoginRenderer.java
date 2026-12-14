package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Bitmap;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AutoCompleteTextView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LogoImageHelper;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 账密登录页 (AccountLoginFragment) 专属绑定与内容组装
 */
final class AccountLoginRenderer extends LoginShellBase {

    private ImageView mLogoIv;
    private Bitmap mLogoBitmap;
    private FrameLayout mAccountBox;
    private FrameLayout mPwdBox;
    private TextView mForgotBtn;

    private View mNativeDropdownView;
    private AutoCompleteTextView mNativeAccountEt;
    private EditText mNativePwdEt;
    private ViewGroup mNativePwdRow;
    private View mNativeLoginBtn;
    private View mNativePrivacyCheckBox;
    private View mNativePrivacyRow;
    private View mNativeBottomActions;
    private View mNativeForgotTv;
    private View mNativeBackBtn;

    AccountLoginRenderer() {
        super("zzz_custom_account_login_shell");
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
                    if (mNativeDropdownView == null && typeName.endsWith("NewStyleDropdownView")) {
                        mNativeDropdownView = v;
                    } else if (mNativeAccountEt == null && val instanceof AutoCompleteTextView) {
                        mNativeAccountEt = (AutoCompleteTextView) val;
                    } else if (mNativePwdEt == null && typeName.endsWith("PastablePwdEditText") && val instanceof EditText) {
                        mNativePwdEt = (EditText) val;
                    } else if (mNativeLoginBtn == null && typeName.endsWith("QUIButton")) {
                        mNativeLoginBtn = v;
                    } else if (mNativePrivacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                        mNativePrivacyCheckBox = v;
                    } else if (mNativeBottomActions == null && typeName.endsWith("LoginPageBottomMoreActionsView")) {
                        mNativeBottomActions = v;
                    } else if (mNativeForgotTv == null && val instanceof TextView
                            && !(val instanceof EditText) && !(val instanceof android.widget.Button)) {
                        mNativeForgotTv = v;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativeDropdownView == null || mNativeAccountEt == null || mNativePwdEt == null || mNativeLoginBtn == null) {
            return false;
        }
        if (mNativePwdEt.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) mNativePwdEt.getParent();
            if (p != root && p.getChildCount() <= 6
                    && !isDescendant(p, mNativeDropdownView) && !isDescendant(p, mNativeLoginBtn)) {
                mNativePwdRow = p;
            }
        }
        if (mNativePrivacyCheckBox != null && mNativePrivacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) mNativePrivacyCheckBox.getParent();
            if (p != root && p.getChildCount() <= 5
                    && !isDescendant(p, mNativeDropdownView) && !isDescendant(p, mNativePwdEt) && !isDescendant(p, mNativeLoginBtn)) {
                mNativePrivacyRow = p;
            }
        }
        mNativeBackBtn = root.findViewById(0x7f0a0943);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected View buildHeaderView(Context ctx, UiTheme theme) {
        int size = UiDsl.dp(ctx, 68f);
        mLogoIv = new ImageView(ctx);
        mLogoIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mLogoIv.setClickable(true);
        PressMotion.attach(mLogoIv, PressMotion.SCALE_BOTTOM_BTN);
        LinearLayout.LayoutParams lp = UiDsl.linearLp(ctx, size, size, 0f, 16f);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        mLogoIv.setLayoutParams(lp);
        return mLogoIv;
    }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        // 账号输入框
        mAccountBox = new FrameLayout(ctx);
        mAccountBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mAccountBox, UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 12f));

        mSnapshot.recordStyleOnly(mNativeAccountEt);
        mSnapshot.moveTo(mNativeDropdownView, mAccountBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativeDropdownView.setBackground(null);
        mNativeDropdownView.setPadding(mNativeDropdownView.getPaddingLeft(), 0, mNativeDropdownView.getPaddingRight(), 0);
        mNativeDropdownView.setVisibility(View.VISIBLE);
        mNativeAccountEt.setBackground(null);
        normalizeEditTextVerticalCenter(mNativeAccountEt);

        // 密码输入框
        mPwdBox = new FrameLayout(ctx);
        mPwdBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mPwdBox, UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 8f));

        mSnapshot.recordStyleOnly(mNativePwdEt);
        if (mNativePwdRow != null) {
            mSnapshot.moveTo(mNativePwdRow, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mNativePwdRow.setBackground(null);
            mNativePwdRow.setPadding(mNativePwdRow.getPaddingLeft(), 0, mNativePwdRow.getPaddingRight(), 0);
            mNativePwdRow.setVisibility(View.VISIBLE);
        } else {
            mSnapshot.moveTo(mNativePwdEt, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        mNativePwdEt.setBackground(null);
        mNativePwdEt.setVisibility(View.VISIBLE);
        normalizeEditTextVerticalCenter(mNativePwdEt);

        // 忘记密码
        if (mNativeForgotTv != null && mNativeForgotTv.getVisibility() == View.VISIBLE) {
            LinearLayout forgotRow = new LinearLayout(ctx);
            forgotRow.setOrientation(LinearLayout.HORIZONTAL);
            forgotRow.setGravity(Gravity.END);
            mForgotBtn = new TextView(ctx);
            mForgotBtn.setText("忘记密码");
            mForgotBtn.setTextSize(12.5f);
            mForgotBtn.setPadding(UiDsl.dp(ctx, 6f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f));
            mForgotBtn.setOnClickListener(v -> {
                try { mNativeForgotTv.performClick(); } catch (Throwable ignored) {}
            });
            forgotRow.addView(mForgotBtn);
            card.addView(forgotRow, UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 2f));
        }

        // 隐私协议行
        if (mNativePrivacyRow != null) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }

        TextWatcher syncWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateRoundBtnActive(); }
        };
        mSnapshot.addTextWatcher(mNativeAccountEt, syncWatcher);
        mSnapshot.addTextWatcher(mNativePwdEt, syncWatcher);
    }

    /**
     * 消除原版 EditText 上下不等边距/顶部对齐导致的文字偏上，确保文字与光标在 50dp 框内严格垂直居中
     */
    private void normalizeEditTextVerticalCenter(EditText et) {
        if (et == null) return;
        final int origGravity = et.getGravity();
        final ViewGroup.LayoutParams origLp = et.getLayoutParams();
        final int origTopMargin = (origLp instanceof ViewGroup.MarginLayoutParams)
                ? ((ViewGroup.MarginLayoutParams) origLp).topMargin : 0;
        final int origBottomMargin = (origLp instanceof ViewGroup.MarginLayoutParams)
                ? ((ViewGroup.MarginLayoutParams) origLp).bottomMargin : 0;
        final int origHeight = origLp != null ? origLp.height : ViewGroup.LayoutParams.WRAP_CONTENT;

        mSnapshot.addCleanup(() -> {
            try {
                et.setGravity(origGravity);
                ViewGroup.LayoutParams lp = et.getLayoutParams();
                if (lp != null) {
                    lp.height = origHeight;
                    if (lp instanceof ViewGroup.MarginLayoutParams) {
                        ((ViewGroup.MarginLayoutParams) lp).topMargin = origTopMargin;
                        ((ViewGroup.MarginLayoutParams) lp).bottomMargin = origBottomMargin;
                    }
                    et.setLayoutParams(lp);
                }
            } catch (Throwable ignored) {}
        });

        et.setPadding(et.getPaddingLeft(), 0, et.getPaddingRight(), 0);
        et.setGravity(Gravity.CENTER);
        if (origLp != null) {
            origLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (origLp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) origLp).topMargin = 0;
                ((ViewGroup.MarginLayoutParams) origLp).bottomMargin = 0;
            }
            if (origLp instanceof RelativeLayout.LayoutParams) {
                ((RelativeLayout.LayoutParams) origLp).addRule(RelativeLayout.CENTER_VERTICAL);
            } else if (origLp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) origLp).gravity = Gravity.CENTER;
            } else if (origLp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) origLp).gravity = Gravity.CENTER_VERTICAL;
            }
            et.setLayoutParams(origLp);
        }
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mLogoIv != null) {
            Bitmap bmp = LogoImageHelper.loadLoginLogo(ctx, theme);
            if (bmp != null) {
                Bitmap old = mLogoBitmap;
                mLogoBitmap = bmp;
                mLogoIv.setImageBitmap(bmp);
                if (old != null && old != bmp && !old.isRecycled()) old.recycle();
            }
        }
        if (mAccountBox != null) {
            mAccountBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
        }
        if (mPwdBox != null) {
            mPwdBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
        }
        if (mNativeAccountEt != null) {
            mNativeAccountEt.setTextColor(theme.textPrimary);
            mNativeAccountEt.setHintTextColor(theme.textHint);
        }
        if (mNativePwdEt != null) {
            mNativePwdEt.setTextColor(theme.textPrimary);
            mNativePwdEt.setHintTextColor(theme.textHint);
        }
        if (mForgotBtn != null) mForgotBtn.setTextColor(theme.accentTextColor);

        tintChildImageViews(mNativePwdRow, theme.textSecondary);
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);
        updateRoundBtnActive();
    }

    @Override
    protected void onDetachChild() {
        if (mLogoBitmap != null && !mLogoBitmap.isRecycled()) {
            mLogoBitmap.recycle();
            mLogoBitmap = null;
        }
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null || mNativeAccountEt == null || mNativePwdEt == null) return;
        boolean ready = !TextUtils.isEmpty(mNativeAccountEt.getText()) && !TextUtils.isEmpty(mNativePwdEt.getText());
        mRoundBtn.setActive(ready);
    }

    private void tintChildImageViews(View root, int color) {
        if (!(root instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ImageView) {
                mSnapshot.recordStyleOnly(c);
                ((ImageView) c).setColorFilter(color);
            } else if (c instanceof ViewGroup) {
                tintChildImageViews(c, color);
            }
        }
    }
}