package com.tencent.qqnt.patch.uiengine.login;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 融合手机号登录页 (FusionPhoneLoginFragment, type=8) 专属页面组装器：
 * - 单 Fragment 页内支持密码登录与短信验证码登录双态平滑过渡切换
 * - 兼容 LinearLayout 密码行左右子控件宽度不对称，动态补偿 padding 严格居中对齐
 * - 统一校准双隐私协议行勾选圆圈与文字垂直居中
 */
final class FusionPhoneLoginRenderer extends LoginShellBase {

    private static final int FALLBACK_BACK_BTN = 0x7f0a096c;
    private static final int FALLBACK_SWITCH_TO_SMS = 0x7f0a8139;
    private static final int FALLBACK_SWITCH_TO_PWD = 0x7f0a8138;
    private static final int FALLBACK_FORGOT_TV = 0x7f0a73d1;
    private static final int FALLBACK_PWD_PRIVACY_ROW = 0x7f0a5b2e;
    private static final int FALLBACK_SMS_PRIVACY_ROW = 0x7f0a7d2f;

    private static final float PWD_TEXT_SP = 16.0f;
    private static final long MODE_ANIM_DURATION_MS = 260L;

    private TextView mCardTitleTv;
    private TextView mCardSubTitleTv;
    private View mTitleHairline;
    private FrameLayout mPhoneBox;
    private FrameLayout mPwdBox;
    private LinearLayout mLinksRow;
    private TextView mSwitchModeBtn;
    private TextView mForgotBtn;

    private PhoneInputRowBinder mPhoneRowBinder;
    private final int[] mPwdRowPadLR = new int[2];

    private ViewGroup mNativePhoneRow;
    private LinearLayout mNativeCountryBox;
    private TextView mNativeCountryCodeTv;
    private ImageView mNativeCountryArrowIv;
    private EditText mNativePhoneEt;
    private ImageView mNativePhoneClearIv;

    private ViewGroup mNativePwdRow;
    private EditText mNativePwdEt;
    private View mNativeSwitchToSms;
    private View mNativeSwitchToPwd;
    private View mNativeForgotTv;
    private ViewGroup mNativePwdPrivacyRow;
    private ViewGroup mNativeSmsPrivacyRow;
    private View mNativeLoginBtn;
    private View mNativeBottomActions;
    private View mNativeBackBtn;
    private View mNativeTopRightView;
    private TextView mNativeTitleTv;
    private TextView mNativeSubTitleTv;

    private boolean mLastPwdMode = true;
    private boolean mModeSyncedOnce = false;
    private String mLastTitle = "";
    private String mLastSubTitle = "";

    private ValueAnimator mModeAnim;
    private final List<View> mModeFadingViews = new ArrayList<>();

    FusionPhoneLoginRenderer() {
        super("zzz_custom_fusion_phone_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null || root == null) return false;

        List<View> checkBoxes = new ArrayList<>();
        List<View> otherClickableViews = new ArrayList<>();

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
                    } else if (typeName.endsWith("QUICheckBox")) {
                        if (!checkBoxes.contains(v)) checkBoxes.add(v);
                    } else if (mNativeBottomActions == null && typeName.endsWith("LoginPageBottomMoreActionsView")) {
                        mNativeBottomActions = v;
                    } else if (mNativeTopRightView == null && typeName.endsWith("LoginNavHelpButton")) {
                        mNativeTopRightView = v;
                    } else if (v != root && v.hasOnClickListeners()) {
                        otherClickableViews.add(v);
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativePhoneEt == null || mNativeLoginBtn == null) return false;

        mNativePhoneRow = resolvePhoneContainer(mNativePhoneEt, root, mNativeLoginBtn);
        if (mNativePhoneRow == null) return false;

        mNativeCountryBox = LoginViewFinder.findFirstLinearWithText(mNativePhoneRow);
        if (mNativeCountryBox != null) {
            mNativeCountryCodeTv = findCountryCodeTextView(mNativeCountryBox);
            mNativeCountryArrowIv = LoginViewFinder.findFirstChildOfType(mNativeCountryBox, ImageView.class);
        }
        mNativePhoneClearIv = LoginViewFinder.findDirectChildImageView(mNativePhoneRow);
        if (mNativePhoneClearIv == null && mNativePhoneEt.getParent() instanceof ViewGroup) {
            mNativePhoneClearIv = LoginViewFinder.findDirectChildImageView((ViewGroup) mNativePhoneEt.getParent());
        }

        mNativePwdRow = resolveContainer(mNativePwdEt, root, 6, mNativePhoneRow, mNativeLoginBtn, null);

        resolvePrivacyRows(root, checkBoxes);

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN,
                mNativePhoneRow, mNativePwdRow, mNativePwdPrivacyRow, mNativeSmsPrivacyRow,
                mNativeLoginBtn, mNativeBottomActions, mNativeTopRightView);
        if (mNativeTopRightView == null) {
            mNativeTopRightView = LoginViewFinder.findTopRightAction(
                    root, mNativeBackBtn, 0,
                    mNativePhoneRow, mNativePwdRow, mNativePwdPrivacyRow, mNativeSmsPrivacyRow,
                    mNativeLoginBtn, mNativeBottomActions);
        }
        TextView[] titles = LoginViewFinder.findTitlePair(
                root, 0, 0,
                mNativePhoneRow, mNativePwdRow, mNativePwdPrivacyRow, mNativeSmsPrivacyRow,
                mNativeLoginBtn, mNativeBottomActions, mNativeTopRightView);
        mNativeTitleTv = titles[0];
        mNativeSubTitleTv = titles[1];

        resolveModeAndForgotViews(root, otherClickableViews);
        return true;
    }

    private void resolvePrivacyRows(ViewGroup root, List<View> checkBoxes) {
        List<ViewGroup> rows = new ArrayList<>();
        for (View cb : checkBoxes) {
            ViewGroup p = resolveContainer(cb, root, 5, mNativePhoneRow, mNativePwdRow, mNativeLoginBtn);
            if (p != null && !rows.contains(p)) {
                rows.add(p);
            }
        }
        for (ViewGroup r : rows) {
            String txt = LoginViewFinder.extractActionLabelAnyVisibility(r);
            if (mNativeSmsPrivacyRow == null && txt.contains("运营商")) {
                mNativeSmsPrivacyRow = r;
            } else if (mNativePwdPrivacyRow == null && !txt.contains("运营商")) {
                mNativePwdPrivacyRow = r;
            }
        }
        if (mNativePwdPrivacyRow == null) {
            View v = root.findViewById(FALLBACK_PWD_PRIVACY_ROW);
            if (v instanceof ViewGroup && v != mNativeSmsPrivacyRow) mNativePwdPrivacyRow = (ViewGroup) v;
        }
        if (mNativeSmsPrivacyRow == null) {
            View v = root.findViewById(FALLBACK_SMS_PRIVACY_ROW);
            if (v instanceof ViewGroup && v != mNativePwdPrivacyRow) mNativeSmsPrivacyRow = (ViewGroup) v;
        }
        for (ViewGroup r : rows) {
            if (r == mNativePwdPrivacyRow || r == mNativeSmsPrivacyRow) continue;
            if (mNativePwdPrivacyRow == null) mNativePwdPrivacyRow = r;
            else if (mNativeSmsPrivacyRow == null) mNativeSmsPrivacyRow = r;
        }
    }

    private void resolveModeAndForgotViews(ViewGroup root, List<View> clickableCandidates) {
        View bySms = root.findViewById(FALLBACK_SWITCH_TO_SMS);
        if (bySms != null && isSemanticMatch(bySms, "sms")) {
            mNativeSwitchToSms = bySms;
        }
        View byPwd = root.findViewById(FALLBACK_SWITCH_TO_PWD);
        if (byPwd != null && isSemanticMatch(byPwd, "pwd")) {
            mNativeSwitchToPwd = byPwd;
        }
        View byForgot = root.findViewById(FALLBACK_FORGOT_TV);
        if (byForgot != null && isSemanticMatch(byForgot, "forgot")) {
            mNativeForgotTv = byForgot;
        }

        for (View v : clickableCandidates) {
            if (v == mNativeLoginBtn || v == mNativeBackBtn || v == mNativeTopRightView
                    || v == mNativeSwitchToSms || v == mNativeSwitchToPwd || v == mNativeForgotTv) {
                continue;
            }
            if (LoginViewFinder.isUnderAny(v,
                    mNativePhoneRow, mNativePwdRow, mNativePwdPrivacyRow, mNativeSmsPrivacyRow,
                    mNativeLoginBtn, mNativeBottomActions, mNativeTopRightView)) {
                continue;
            }
            if (mNativeForgotTv == null && isSemanticMatch(v, "forgot")) {
                mNativeForgotTv = v;
            } else if (mNativeSwitchToSms == null && isSemanticMatch(v, "sms")) {
                mNativeSwitchToSms = v;
            } else if (mNativeSwitchToPwd == null && isSemanticMatch(v, "pwd")) {
                mNativeSwitchToPwd = v;
            }
        }
    }

    private static boolean isSemanticMatch(View v, String kind) {
        String txt = LoginViewFinder.extractActionLabelAnyVisibility(v);
        if ("forgot".equals(kind)) {
            return txt.contains("忘记") || txt.contains("找回");
        }
        if ("sms".equals(kind)) {
            return txt.contains("短信") || txt.contains("验证码");
        }
        if ("pwd".equals(kind)) {
            return txt.contains("密码") && !txt.contains("忘记") && !txt.contains("找回");
        }
        return false;
    }

    private static ViewGroup resolvePhoneContainer(View phoneEt, ViewGroup root, View loginBtn) {
        ViewGroup p = resolveContainer(phoneEt, root, 8, loginBtn, null, null);
        if (p == null) return null;
        if (LoginViewFinder.findFirstLinearWithText(p) == null && p.getParent() instanceof ViewGroup) {
            ViewGroup gp = (ViewGroup) p.getParent();
            if (gp != root && gp.getChildCount() <= 8
                    && gp != loginBtn && !isDescendant(gp, loginBtn)
                    && LoginViewFinder.findFirstLinearWithText(gp) != null) {
                return gp;
            }
        }
        return p;
    }

    private static ViewGroup resolveContainer(
            View child, ViewGroup root, int maxChildren, View excl1, View excl2, View excl3) {
        if (child == null || !(child.getParent() instanceof ViewGroup)) return null;
        ViewGroup p = (ViewGroup) child.getParent();
        if (p == root || p.getChildCount() > maxChildren) return null;
        if (p == excl1 || isDescendant(p, excl1) || isDescendant(p, excl2) || isDescendant(p, excl3)) return null;
        return p;
    }

    private static TextView findCountryCodeTextView(LinearLayout box) {
        TextView first = null;
        for (int i = 0; i < box.getChildCount(); i++) {
            View c = box.getChildAt(i);
            if (c instanceof TextView) {
                TextView tv = (TextView) c;
                if (first == null) first = tv;
                if (LoginViewFinder.extractTextAnyVisibility(tv).startsWith("+")) return tv;
            }
        }
        return first;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }
    @Override protected View getNativeTopRightAction() { return mNativeTopRightView; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.06f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        mCardTitleTv.setSingleLine(true);
        mCardTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 12f));

        mCardSubTitleTv = new TextView(ctx);
        mCardSubTitleTv.setTextSize(12.5f);
        mCardSubTitleTv.setGravity(Gravity.CENTER);
        mCardSubTitleTv.setVisibility(View.GONE);
        card.addView(mCardSubTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 10f));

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
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 12f));

        mSnapshot.moveTo(mNativePhoneRow, mPhoneBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativePhoneRow.setBackground(null);
        mNativePhoneRow.setPadding(0, 0, 0, 0);
        mNativePhoneRow.setVisibility(View.VISIBLE);

        mPhoneRowBinder = new PhoneInputRowBinder(
                mSnapshot, mNativePhoneRow, mNativeCountryBox,
                mNativeCountryCodeTv, mNativeCountryArrowIv, mNativePhoneEt, mNativePhoneClearIv);
        mPhoneRowBinder.bind(ctx, this::updateRoundBtnActive);

        if (mNativePwdEt != null) {
            mPwdBox = new FrameLayout(ctx);
            mPwdBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
            card.addView(mPwdBox, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 8f));

            if (mNativePwdRow != null) {
                mSnapshot.moveTo(mNativePwdRow, mPwdBox, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                mNativePwdRow.setBackground(null);
                mNativePwdRow.setPadding(0, 0, 0, 0);
                normalizePwdActionIcons(ctx, mNativePwdRow);
            } else {
                mSnapshot.moveTo(mNativePwdEt, mPwdBox, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            mNativePwdEt.setBackground(null);
            mNativePwdEt.setVisibility(View.VISIBLE);
            setupPwdRowCentering(ctx);

            mSnapshot.addTextWatcher(mNativePwdEt, new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    LoginViewFinder.setTextSizeSpIfNeeded(mNativePwdEt, PWD_TEXT_SP);
                    enforcePwdRowGeometry(ctx);
                    updateRoundBtnActive();
                }
            });
        }

        if (mNativeSwitchToSms != null || mNativeSwitchToPwd != null || mNativeForgotTv != null) {
            mLinksRow = new LinearLayout(ctx);
            mLinksRow.setOrientation(LinearLayout.HORIZONTAL);
            mLinksRow.setGravity(Gravity.CENTER_VERTICAL);

            mSwitchModeBtn = new TextView(ctx);
            mSwitchModeBtn.setTextSize(12.5f);
            mSwitchModeBtn.setPadding(UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 6f), UiDsl.dp(ctx, 2f));
            mSwitchModeBtn.setOnClickListener(v -> {
                View target = isPasswordMode() ? mNativeSwitchToSms : mNativeSwitchToPwd;
                if (target != null) {
                    cancelModeAnim();
                    int startCardH = (mCardContainer != null && mCardContainer.getHeight() > 0)
                            ? mCardContainer.getHeight() : -1;
                    int cardW = (mCardContainer != null) ? mCardContainer.getWidth() : 0;

                    try { target.performClick(); } catch (Throwable ignored) {}
                    syncModeUi(false);

                    if (startCardH > 0 && cardW > 0) {
                        playModeTransition(startCardH, cardW, isPasswordMode());
                    } else {
                        v.post(() -> {
                            if (mAttached) syncModeUi(false);
                        });
                    }
                }
            });
            mLinksRow.addView(mSwitchModeBtn);

            mLinksRow.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

            mForgotBtn = new TextView(ctx);
            mForgotBtn.setText(extractOrFallback(mNativeForgotTv, "找回密码"));
            mForgotBtn.setTextSize(12.5f);
            mForgotBtn.setPadding(UiDsl.dp(ctx, 6f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f));
            mForgotBtn.setOnClickListener(v -> {
                if (mNativeForgotTv != null) {
                    try { mNativeForgotTv.performClick(); } catch (Throwable ignored) {}
                }
            });
            mLinksRow.addView(mForgotBtn);

            card.addView(mLinksRow, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 2f));
        }

        if (mNativePwdPrivacyRow != null) {
            mSnapshot.moveTo(mNativePwdPrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f));
            normalizePrivacyRow(ctx, mNativePwdPrivacyRow);
        }
        if (mNativeSmsPrivacyRow != null) {
            mSnapshot.moveTo(mNativeSmsPrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 2f));
            normalizePrivacyRow(ctx, mNativeSmsPrivacyRow);
        }

        final ViewTreeObserver vto = card.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            if (mAttached && mModeAnim == null) syncModeUi(false);
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        mSnapshot.addCleanup(() -> {
            try {
                if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                else card.getViewTreeObserver().removeOnPreDrawListener(preDraw);
            } catch (Throwable ignored) {}
        });

        syncModeUi(true);
    }

    private void playModeTransition(final int startCardH, int cardW, boolean enteringPwd) {
        if (mCardContainer == null) return;
        cancelModeAnim();

        mCardContainer.setAnimatedHeight(-1);
        int wSpec = View.MeasureSpec.makeMeasureSpec(Math.max(1, cardW), View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        mCardContainer.measure(wSpec, hSpec);
        final int targetCardH = mCardContainer.getMeasuredHeight();
        if (targetCardH <= 0) return;

        final boolean animateHeight = Math.abs(targetCardH - startCardH) >= 2;
        mModeFadingViews.clear();
        addIfVisible(mCardTitleTv);
        addIfVisible(mSwitchModeBtn);
        addIfVisible(mForgotBtn);
        if (enteringPwd) {
            addIfVisible(mPwdBox);
            addIfVisible(mNativePwdPrivacyRow);
        } else {
            addIfVisible(mNativeSmsPrivacyRow);
        }

        for (View fv : mModeFadingViews) {
            fv.setAlpha(0f);
        }
        if (animateHeight) {
            mCardContainer.setClipChildren(true);
            mCardContainer.setClipToPadding(true);
            mCardContainer.setAnimatedHeight(startCardH);
        }

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(MODE_ANIM_DURATION_MS);
        anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        anim.addUpdateListener(a -> {
            if (!mAttached || mCardContainer == null) return;
            float t = (Float) a.getAnimatedValue();
            if (animateHeight) {
                int curH = Math.round(startCardH + (targetCardH - startCardH) * t);
                mCardContainer.setAnimatedHeight(curH);
            }
            float contentAlpha = animateHeight
                    ? Math.max(0f, Math.min(1f, (t - 0.14f) / 0.78f))
                    : t;
            for (View fv : mModeFadingViews) {
                fv.setAlpha(contentAlpha);
            }
            refreshGlassViews();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mModeAnim == animation) {
                    mModeAnim = null;
                    finishModeTransition();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (mModeAnim == animation) {
                    mModeAnim = null;
                    finishModeTransition();
                }
            }
        });
        mModeAnim = anim;
        anim.start();
    }

    private void addIfVisible(View v) {
        if (v != null && v.getVisibility() == View.VISIBLE && !mModeFadingViews.contains(v)) {
            mModeFadingViews.add(v);
        }
    }

    private void cancelModeAnim() {
        if (mModeAnim != null) {
            ValueAnimator a = mModeAnim;
            mModeAnim = null;
            a.cancel();
        }
        finishModeTransition();
    }

    private void finishModeTransition() {
        if (mCardContainer != null) {
            mCardContainer.setAnimatedHeight(-1);
            UiDsl.disableClipping(mCardContainer);
        }
        for (View fv : mModeFadingViews) {
            fv.setAlpha(1f);
        }
        mModeFadingViews.clear();
        refreshGlassViews();
    }

    private void refreshGlassViews() {
        if (mCardContainer != null) mCardContainer.invalidate();
        if (mRoundBtn != null) mRoundBtn.refreshGlass();
        if (mBottomBar != null) mBottomBar.refreshGlass();
    }

    private void setupPwdRowCentering(final Context ctx) {
        if (mNativePwdEt == null) return;
        if (!(mNativePwdRow instanceof LinearLayout)) {
            normalizeEditTextVerticalCenter(mNativePwdEt);
            LoginViewFinder.setTextSizeSpIfNeeded(mNativePwdEt, PWD_TEXT_SP);
            return;
        }
        mSnapshot.recordStyleOnly(mNativePwdRow);
        ((LinearLayout) mNativePwdRow).setGravity(Gravity.CENTER_VERTICAL);

        mSnapshot.recordStyleOnly(mNativePwdEt);
        enforcePwdRowGeometry(ctx);

        final View.OnLayoutChangeListener pwdGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (mAttached && needsPwdGeometryRepair(ctx)) {
                mNativePwdEt.post(() -> {
                    if (mAttached) enforcePwdRowGeometry(ctx);
                });
            }
        };
        mNativePwdEt.addOnLayoutChangeListener(pwdGuard);
        mSnapshot.addCleanup(() -> mNativePwdEt.removeOnLayoutChangeListener(pwdGuard));

        for (int i = 0; i < mNativePwdRow.getChildCount(); i++) {
            final View child = mNativePwdRow.getChildAt(i);
            if (child == null || child == mNativePwdEt) continue;
            final View.OnLayoutChangeListener sibGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (mAttached && (r - l) != (or - ol)) {
                    mNativePwdEt.post(() -> {
                        if (mAttached) enforcePwdRowGeometry(ctx);
                    });
                }
            };
            child.addOnLayoutChangeListener(sibGuard);
            mSnapshot.addCleanup(() -> child.removeOnLayoutChangeListener(sibGuard));
        }

        mNativePwdRow.post(() -> {
            if (mAttached) enforcePwdRowGeometry(ctx);
        });
    }

    private void computePwdRowPadding(Context ctx, int[] outLR) {
        if (!(mNativePwdRow instanceof LinearLayout)) {
            outLR[0] = 0;
            outLR[1] = 0;
            return;
        }
        int leftW = 0;
        int rightW = 0;
        boolean passedEt = false;
        for (int i = 0; i < mNativePwdRow.getChildCount(); i++) {
            View c = mNativePwdRow.getChildAt(i);
            if (c == null) continue;
            if (c == mNativePwdEt) {
                passedEt = true;
                continue;
            }
            if (c.getVisibility() == View.GONE) continue;
            int w = c.getWidth();
            if (w <= 0) w = c.getMeasuredWidth();
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            if (w <= 0 && lp != null && lp.width > 0) w = lp.width;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                w += mlp.leftMargin + mlp.rightMargin;
            }
            if (passedEt) rightW += Math.max(0, w);
            else leftW += Math.max(0, w);
        }
        int diff = leftW - rightW;
        int padL = diff < 0 ? -diff : 0;
        int padR = diff > 0 ? diff : 0;
        int etW = mNativePwdEt.getWidth();
        int minCenterTextW = UiDsl.dp(ctx, 110f);
        if (etW > 0) {
            int maxPad = Math.max(0, etW - minCenterTextW);
            if (padL > maxPad) padL = maxPad;
            if (padR > maxPad) padR = maxPad;
        }
        outLR[0] = padL;
        outLR[1] = padR;
    }

    private boolean needsPwdGeometryRepair(Context ctx) {
        if (!(mNativePwdRow instanceof LinearLayout) || mNativePwdEt == null) return false;
        computePwdRowPadding(ctx, mPwdRowPadLR);
        if (mNativePwdEt.getPaddingLeft() != mPwdRowPadLR[0]
                || mNativePwdEt.getPaddingRight() != mPwdRowPadLR[1]
                || mNativePwdEt.getPaddingTop() != 0
                || mNativePwdEt.getPaddingBottom() != 0
                || mNativePwdEt.getGravity() != Gravity.CENTER) {
            return true;
        }
        ViewGroup.LayoutParams lp = mNativePwdEt.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
            if (ll.width != 0 || ll.height != ViewGroup.LayoutParams.MATCH_PARENT
                    || Math.abs(ll.weight - 1f) > 0.01f
                    || ll.gravity != Gravity.CENTER_VERTICAL
                    || ll.leftMargin != 0 || ll.rightMargin != 0
                    || ll.topMargin != 0 || ll.bottomMargin != 0) {
                return true;
            }
        }
        return false;
    }

    private void enforcePwdRowGeometry(Context ctx) {
        if (!(mNativePwdRow instanceof LinearLayout) || mNativePwdEt == null) return;
        computePwdRowPadding(ctx, mPwdRowPadLR);
        if (mNativePwdEt.getPaddingLeft() != mPwdRowPadLR[0]
                || mNativePwdEt.getPaddingRight() != mPwdRowPadLR[1]
                || mNativePwdEt.getPaddingTop() != 0
                || mNativePwdEt.getPaddingBottom() != 0) {
            mNativePwdEt.setPadding(mPwdRowPadLR[0], 0, mPwdRowPadLR[1], 0);
        }
        if (mNativePwdEt.getGravity() != Gravity.CENTER) {
            mNativePwdEt.setGravity(Gravity.CENTER);
        }
        LoginViewFinder.setTextSizeSpIfNeeded(mNativePwdEt, PWD_TEXT_SP);

        ViewGroup.LayoutParams lp = mNativePwdEt.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
            boolean changed = false;
            if (ll.width != 0) { ll.width = 0; changed = true; }
            if (ll.height != ViewGroup.LayoutParams.MATCH_PARENT) { ll.height = ViewGroup.LayoutParams.MATCH_PARENT; changed = true; }
            if (Math.abs(ll.weight - 1f) > 0.01f) { ll.weight = 1f; changed = true; }
            if (ll.gravity != Gravity.CENTER_VERTICAL) { ll.gravity = Gravity.CENTER_VERTICAL; changed = true; }
            if (ll.leftMargin != 0 || ll.rightMargin != 0 || ll.topMargin != 0 || ll.bottomMargin != 0) {
                ll.setMargins(0, 0, 0, 0);
                changed = true;
            }
            if (changed) mNativePwdEt.setLayoutParams(ll);
        }
    }

    private void normalizePrivacyRow(Context ctx, ViewGroup row) {
        if (row == null) return;
        mSnapshot.recordStyleOnly(row);
        row.setPadding(row.getPaddingLeft(), 0, row.getPaddingRight(), 0);
        if (row instanceof LinearLayout) {
            ((LinearLayout) row).setGravity(Gravity.CENTER);
        }
        int maxCbH = UiDsl.dp(ctx, 26f);
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c == null) continue;
            mSnapshot.recordStyleOnly(c);
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
                llp.gravity = Gravity.CENTER_VERTICAL;
                llp.topMargin = 0;
                llp.bottomMargin = 0;
                c.setLayoutParams(llp);
            } else if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                mlp.topMargin = 0;
                mlp.bottomMargin = 0;
                c.setLayoutParams(mlp);
            }
            if (c instanceof CompoundButton) {
                CompoundButton cb = (CompoundButton) c;
                cb.setGravity(Gravity.CENTER);
                cb.setPadding(cb.getPaddingLeft(), 0, cb.getPaddingRight(), 0);
                if (lp != null && lp.height > maxCbH) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    cb.setLayoutParams(lp);
                }
            } else if (c instanceof TextView) {
                final TextView tv = (TextView) c;
                final boolean origInclude = tv.getIncludeFontPadding();
                mSnapshot.addCleanup(() -> tv.setIncludeFontPadding(origInclude));
                tv.setIncludeFontPadding(false);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(tv.getPaddingLeft(), 0, tv.getPaddingRight(), 0);
            }
        }
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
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
        if (mSwitchModeBtn != null) mSwitchModeBtn.setTextColor(theme.accentTextColor);
        if (mForgotBtn != null) mForgotBtn.setTextColor(theme.accentTextColor);

        tintChildImageViews(mNativePwdRow, theme.textSecondary);
        tintChildTextViews(mNativePwdPrivacyRow, theme.textSecondary);
        tintChildTextViews(mNativeSmsPrivacyRow, theme.textSecondary);

        syncModeUi(true);
        enforcePwdRowGeometry(ctx);
        updateRoundBtnActive();
    }

    @Override
    protected void onResumeChild() {
        if (mPhoneRowBinder != null) mPhoneRowBinder.refreshGeometry();
        if (mShellRoot != null) enforcePwdRowGeometry(mShellRoot.getContext());
        if (mModeAnim == null) syncModeUi(false);
        updateRoundBtnActive();
    }

    @Override
    protected void onDetachChild() {
        cancelModeAnim();
        mModeSyncedOnce = false;
        mLastTitle = "";
        mLastSubTitle = "";
        if (mPhoneRowBinder != null) {
            mPhoneRowBinder.detach();
            mPhoneRowBinder = null;
        }
    }

    private boolean isPasswordMode() {
        return mNativePwdRow != null && mNativePwdRow.getVisibility() == View.VISIBLE;
    }

    private void syncModeUi(boolean force) {
        if (mShellRoot == null) return;
        boolean pwdMode = isPasswordMode();
        String titleText = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        if (titleText.isEmpty()) {
            titleText = pwdMode ? "手机号密码登录" : "手机号验证码登录";
        }
        String subText = LoginViewFinder.extractVisibleText(mNativeSubTitleTv);

        boolean modeChanged = (!mModeSyncedOnce || pwdMode != mLastPwdMode);
        boolean titleChanged = (!mModeSyncedOnce || !TextUtils.equals(titleText, mLastTitle));
        boolean subChanged = (!mModeSyncedOnce || !TextUtils.equals(subText, mLastSubTitle));
        if (!force && !modeChanged && !titleChanged && !subChanged) {
            return;
        }

        mModeSyncedOnce = true;
        mLastPwdMode = pwdMode;
        mLastTitle = titleText;
        mLastSubTitle = subText;

        if (mCardTitleTv != null && (force || titleChanged)) {
            mCardTitleTv.setText(titleText);
        }
        if (mCardSubTitleTv != null && (force || subChanged)) {
            mCardSubTitleTv.setText(subText);
            mCardSubTitleTv.setVisibility(subText.isEmpty() ? View.GONE : View.VISIBLE);
            if (mCardTitleTv != null && mCardTitleTv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) mCardTitleTv.getLayoutParams();
                int targetBot = UiDsl.dp(mShellRoot.getContext(), subText.isEmpty() ? 12f : 4f);
                if (tlp.bottomMargin != targetBot) {
                    tlp.bottomMargin = targetBot;
                    mCardTitleTv.setLayoutParams(tlp);
                }
            }
        }

        if (force || modeChanged) {
            if (mPwdBox != null) {
                mPwdBox.setVisibility(pwdMode ? View.VISIBLE : View.GONE);
            }
            if (mNativePwdPrivacyRow != null) {
                mNativePwdPrivacyRow.setVisibility(pwdMode ? View.VISIBLE : View.GONE);
            }
            if (mNativeSmsPrivacyRow != null) {
                mNativeSmsPrivacyRow.setVisibility(pwdMode ? View.GONE : View.VISIBLE);
            }
            if (mPhoneBox != null && mPhoneBox.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) mPhoneBox.getLayoutParams();
                int targetBot = UiDsl.dp(mShellRoot.getContext(), pwdMode ? 12f : 10f);
                if (plp.bottomMargin != targetBot) {
                    plp.bottomMargin = targetBot;
                    mPhoneBox.setLayoutParams(plp);
                }
            }
            if (mLinksRow != null) {
                boolean showSwitch = pwdMode ? (mNativeSwitchToSms != null) : (mNativeSwitchToPwd != null);
                boolean showForgot = pwdMode && (mNativeForgotTv != null);
                if (mSwitchModeBtn != null) {
                    mSwitchModeBtn.setVisibility(showSwitch ? View.VISIBLE : View.GONE);
                    if (showSwitch) {
                        mSwitchModeBtn.setText(pwdMode
                                ? extractOrFallback(mNativeSwitchToSms, "短信验证码登录")
                                : extractOrFallback(mNativeSwitchToPwd, "密码登录"));
                    }
                }
                if (mForgotBtn != null) {
                    mForgotBtn.setVisibility(showForgot ? View.VISIBLE : View.GONE);
                }
                mLinksRow.setVisibility((showSwitch || showForgot) ? View.VISIBLE : View.GONE);
            }
            updateRoundBtnActive();
        }
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null) return;
        boolean phoneOk = mPhoneRowBinder != null && mPhoneRowBinder.hasEnoughDigits();
        boolean pwdOk = !isPasswordMode()
                || (mNativePwdEt != null && mNativePwdEt.getText() != null && mNativePwdEt.getText().length() > 0);
        mRoundBtn.syncActiveFromNativeButton(phoneOk && pwdOk);
    }

    private static String extractOrFallback(View v, String fallback) {
        String s = LoginViewFinder.extractActionLabelAnyVisibility(v);
        return s.isEmpty() ? fallback : s;
    }
}