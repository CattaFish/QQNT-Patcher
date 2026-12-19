package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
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
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LogoImageHelper;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 账密登录页 (AccountLoginFragment) 专属绑定与内容组装。
 */
final class AccountLoginRenderer extends LoginShellBase {

    private static final long AVATAR_DEBOUNCE_MS = 280L;
    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;
    private static final int FALLBACK_TOP_RIGHT_TV = 0x7f0a41a8;

    private FrameLayout mAvatarRing;
    private ImageView mAvatarIv;
    private FrameLayout mAccountBox;
    private FrameLayout mPwdBox;
    private TextView mForgotBtn;

    private View mNativeDropdownView;
    private View mNativeDropdownAvatarBox;
    private AutoCompleteTextView mNativeAccountEt;
    private EditText mNativePwdEt;
    private ViewGroup mNativePwdRow;
    private View mNativeLoginBtn;
    private View mNativePrivacyCheckBox;
    private View mNativePrivacyRow;
    private View mNativeBottomActions;
    private View mNativeForgotTv;
    private View mNativeBackBtn;
    private TextView mNativeTopRightTv;

    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger mAvatarReqSeq = new AtomicInteger(0);
    private UiTheme mTheme;
    private String mDisplayedUin = "";
    private Runnable mPendingAvatarTask = null;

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
                        TextView tv = (TextView) val;
                        if (tv.hasOnClickListeners() || LoginViewFinder.extractTextAnyVisibility(tv).contains("密码")) {
                            mNativeForgotTv = tv;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativeDropdownView == null || mNativeAccountEt == null || mNativePwdEt == null || mNativeLoginBtn == null) {
            return false;
        }

        mNativeDropdownAvatarBox = findDropdownAvatarContainer(mNativeDropdownView);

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

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN,
                mNativeDropdownView, mNativePwdRow, mNativePrivacyRow, mNativeLoginBtn, mNativeBottomActions);
        mNativeTopRightTv = LoginViewFinder.findTopRightAction(
                root, mNativeBackBtn, FALLBACK_TOP_RIGHT_TV,
                mNativeDropdownView, mNativePwdRow, mNativePrivacyRow, mNativeLoginBtn, mNativeBottomActions, mNativeForgotTv);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }
    @Override protected TextView getNativeTopRightAction() { return mNativeTopRightTv; }

    @Override
    protected View buildHeaderView(Context ctx, UiTheme theme) {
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

        suppressDropdownAvatar();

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
            normalizePwdActionIcons(ctx, mNativePwdRow);
        } else {
            mSnapshot.moveTo(mNativePwdEt, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        mNativePwdEt.setBackground(null);
        mNativePwdEt.setVisibility(View.VISIBLE);
        normalizeEditTextVerticalCenter(mNativePwdEt);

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

        if (mNativePrivacyRow != null) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }

        TextWatcher accountWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateRoundBtnActive();
                keepDropdownAvatarHidden();
                scheduleAvatarSync(s != null ? s.toString().trim() : "");
            }
        };
        TextWatcher pwdWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateRoundBtnActive();
            }
        };
        mSnapshot.addTextWatcher(mNativeAccountEt, accountWatcher);
        mSnapshot.addTextWatcher(mNativePwdEt, pwdWatcher);
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        mTheme = theme;
        if (mAvatarRing != null) {
            mAvatarRing.setBackground(UiDsl.roundedRect(ctx, Color.TRANSPARENT, 999f, theme.primaryStrokeColor, 1.5f));
        }
        if (mAccountBox != null) {
            mAccountBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mPwdBox != null) {
            mPwdBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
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

        String initText = (mNativeAccountEt != null && mNativeAccountEt.getText() != null)
                ? mNativeAccountEt.getText().toString().trim() : "";
        if (LogoImageHelper.isValidQqNumber(initText)) {
            scheduleAvatarSync(initText);
        } else {
            showDefaultPenguin(ctx);
        }
    }

    @Override
    protected void onDetachChild() {
        mAvatarReqSeq.incrementAndGet();
        if (mPendingAvatarTask != null) {
            mUiHandler.removeCallbacks(mPendingAvatarTask);
            mPendingAvatarTask = null;
        }
        mDisplayedUin = "";
        mTheme = null;
    }

    private void scheduleAvatarSync(final String rawInput) {
        if (mPendingAvatarTask != null) {
            mUiHandler.removeCallbacks(mPendingAvatarTask);
            mPendingAvatarTask = null;
        }
        if (mAvatarIv == null || mShellRoot == null) return;
        final Context ctx = mShellRoot.getContext();

        if (!LogoImageHelper.isValidQqNumber(rawInput)) {
            mAvatarReqSeq.incrementAndGet();
            if (!mDisplayedUin.isEmpty() || mAvatarIv.getDrawable() == null) {
                mDisplayedUin = "";
                showDefaultPenguin(ctx);
            }
            return;
        }

        if (rawInput.equals(mDisplayedUin)) {
            return;
        }

        Bitmap cached = LogoImageHelper.getCachedQqAvatar(rawInput);
        if (cached != null) {
            mAvatarReqSeq.incrementAndGet();
            mDisplayedUin = rawInput;
            setAvatarWithFade(cached);
            return;
        }

        final int seq = mAvatarReqSeq.incrementAndGet();
        mPendingAvatarTask = () -> {
            if (!mAttached || seq != mAvatarReqSeq.get()) return;
            LogoImageHelper.loadQqAvatarAsync(rawInput, (uin, bmp) -> {
                if (!mAttached || seq != mAvatarReqSeq.get() || mAvatarIv == null) return;
                if (bmp != null) {
                    mDisplayedUin = uin;
                    setAvatarWithFade(bmp);
                } else {
                    mDisplayedUin = "";
                    showDefaultPenguin(ctx);
                }
            });
        };
        mUiHandler.postDelayed(mPendingAvatarTask, AVATAR_DEBOUNCE_MS);
    }

    private void showDefaultPenguin(Context ctx) {
        if (mAvatarIv == null || ctx == null) return;
        Bitmap logo = LogoImageHelper.loadDefaultLogoAvatar(ctx, mTheme);
        if (logo != null) {
            setAvatarWithFade(logo);
        }
    }

    private void setAvatarWithFade(Bitmap bmp) {
        if (mAvatarIv == null || bmp == null) return;
        mAvatarIv.animate().cancel();
        mAvatarIv.setAlpha(0.65f);
        mAvatarIv.setImageBitmap(bmp);
        mAvatarIv.animate().alpha(1.0f).setDuration(160L).start();
    }

    private void suppressDropdownAvatar() {
        View box = mNativeDropdownAvatarBox;
        if (box == null) return;
        mSnapshot.recordStyleOnly(box);
        final ViewGroup.LayoutParams origLp = box.getLayoutParams();
        final int origW = origLp != null ? origLp.width : ViewGroup.LayoutParams.WRAP_CONTENT;
        final int origH = origLp != null ? origLp.height : ViewGroup.LayoutParams.WRAP_CONTENT;
        mSnapshot.addCleanup(() -> {
            try {
                ViewGroup.LayoutParams lp = box.getLayoutParams();
                if (lp != null) {
                    lp.width = origW;
                    lp.height = origH;
                    box.setLayoutParams(lp);
                }
            } catch (Throwable ignored) {}
        });

        box.setAlpha(0f);
        box.setVisibility(View.GONE);
        if (origLp != null) {
            origLp.width = 0;
            origLp.height = 0;
            box.setLayoutParams(origLp);
        }
    }

    private void keepDropdownAvatarHidden() {
        final View box = mNativeDropdownAvatarBox;
        if (box == null) return;
        box.setVisibility(View.GONE);
        box.post(() -> {
            if (mAttached && box.getVisibility() != View.GONE) {
                box.setVisibility(View.GONE);
            }
        });
    }

    private static View findDropdownAvatarContainer(View dropdownView) {
        if (dropdownView == null) return null;
        for (Class<?> cur = dropdownView.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (FrameLayout.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(dropdownView);
                        if (val instanceof FrameLayout && containsTypeSuffix((ViewGroup) val, "QQProAvatarView")) {
                            return (View) val;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static boolean containsTypeSuffix(ViewGroup vg, String suffix) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null) continue;
            if (c.getClass().getName().endsWith(suffix)) return true;
            if (c instanceof ViewGroup && containsTypeSuffix((ViewGroup) c, suffix)) return true;
        }
        return false;
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null || mNativeAccountEt == null || mNativePwdEt == null) return;
        boolean ready = !TextUtils.isEmpty(mNativeAccountEt.getText()) && !TextUtils.isEmpty(mNativePwdEt.getText());
        mRoundBtn.setActive(ready);
    }
}