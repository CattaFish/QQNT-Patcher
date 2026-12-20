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
import android.widget.Button;
import android.widget.CompoundButton;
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

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 9.5.0+ 新版账密登录页 (AccountLoginHintFragment, type=9) 专属绑定与组装器：
 * - 基于运行时控件类型与归属关系绑定，不依赖硬编码资源 ID
 * - 历史账号下拉面板悬浮层、动画与外部点击关闭均已解耦委托给 AccountDropdownController
 */
final class AccountLoginHintRenderer extends LoginShellBase {

    private static final long AVATAR_DEBOUNCE_MS = 280L;

    private FrameLayout mAvatarRing;
    private ImageView mAvatarIv;
    private FrameLayout mAccountBox;
    private FrameLayout mPwdBox;
    private LinearLayout mForgotRow;
    private TextView mForgotBtn;
    private AccountDropdownController mDropdownCtrl;

    private ViewGroup mNativeAccountRow;
    private EditText mNativeAccountEt;
    private View mNativeLeftPlaceholderIv;
    private View mNativeLeftAvatar;
    private View mNativeLeftAvatarWrap;

    private ViewGroup mNativePwdRow;
    private EditText mNativePwdEt;

    private ViewGroup mNativeDropdownPanel;
    private ViewGroup mNativeDropdownList;
    private View mNativeDropdownDivider;

    private View mNativeLoginBtn;
    private View mNativePrivacyCheckBox;
    private ViewGroup mNativePrivacyRow;
    private View mNativeBottomActions;
    private View mNativeForgotTv;
    private View mNativeBackBtn;
    private View mNativeTopRightView;

    private WeakReference<Object> mFragmentRef;
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger mAvatarReqSeq = new AtomicInteger(0);
    private final int[] mPadLR = new int[2];

    private UiTheme mTheme;
    private String mDisplayedUin = "";
    private Runnable mPendingAvatarTask = null;

    AccountLoginHintRenderer() {
        super("zzz_custom_account_login_hint_shell");
    }

    @Override
    protected boolean isManagedOverlayChild(View child) {
        return child != null && child == mNativeDropdownPanel;
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null || root == null) return false;
        mFragmentRef = new WeakReference<>(fragment);

        List<ViewGroup> viewGroupFields = new ArrayList<>();
        List<TextView> forgotCandidates = new ArrayList<>();
        ViewGroup rvField = null;

        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            String cn = cur.getName();
            if (cn.endsWith(".BaseLoginFragment")) break;
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    String typeName = v.getClass().getName();

                    if (mNativePwdEt == null && (f.getType().getName().endsWith("PastablePwdEditText")
                            || typeName.endsWith("PastablePwdEditText")) && v instanceof EditText) {
                        mNativePwdEt = (EditText) v;
                    } else if (mNativeAccountEt == null && v instanceof EditText
                            && !typeName.endsWith("PastablePwdEditText")) {
                        mNativeAccountEt = (EditText) v;
                    } else if (mNativeLoginBtn == null && (f.getType().getName().endsWith("QUIButton")
                            || typeName.endsWith("QUIButton"))) {
                        mNativeLoginBtn = v;
                    } else if (mNativePrivacyCheckBox == null && (f.getType().getName().endsWith("QUICheckBox")
                            || typeName.endsWith("QUICheckBox"))) {
                        mNativePrivacyCheckBox = v;
                    } else if (mNativeBottomActions == null && (f.getType().getName().endsWith("LoginPageBottomMoreActionsView")
                            || typeName.endsWith("LoginPageBottomMoreActionsView"))) {
                        mNativeBottomActions = v;
                    } else if (mNativeTopRightView == null && typeName.endsWith("LoginNavHelpButton")) {
                        mNativeTopRightView = v;
                    } else if (rvField == null && v instanceof ViewGroup && typeName.endsWith("RecyclerView")) {
                        rvField = (ViewGroup) v;
                    } else if (v instanceof TextView && !(v instanceof EditText) && !(v instanceof Button)) {
                        forgotCandidates.add((TextView) v);
                    } else if (v instanceof ViewGroup && v != root) {
                        viewGroupFields.add((ViewGroup) v);
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (mNativeAccountEt == null || mNativePwdEt == null || mNativeLoginBtn == null) {
            return false;
        }

        mNativeAccountRow = resolveDirectParent(mNativeAccountEt, root, 10, mNativeLoginBtn, mNativePwdEt);
        if (mNativeAccountRow == null) return false;

        mNativePwdRow = resolveDirectParent(mNativePwdEt, root, 8, mNativeLoginBtn, mNativeAccountRow);
        if (mNativePrivacyCheckBox != null) {
            mNativePrivacyRow = resolveDirectParent(mNativePrivacyCheckBox, root, 6, mNativeAccountRow, mNativePwdRow, mNativeLoginBtn);
        }

        mNativeLeftAvatar = LoginViewFinder.findViewByTypeSuffix(mNativeAccountRow, "QQProAvatarView");
        mNativeLeftPlaceholderIv = findLeftPlaceholderImageRecursive(mNativeAccountRow);
        if (mNativeLeftPlaceholderIv != null && mNativeLeftAvatar != null
                && mNativeLeftPlaceholderIv.getParent() == mNativeLeftAvatar.getParent()
                && mNativeLeftPlaceholderIv.getParent() instanceof ViewGroup) {
            ViewGroup wrap = (ViewGroup) mNativeLeftPlaceholderIv.getParent();
            if (wrap != mNativeAccountRow && !isDescendant(wrap, mNativeAccountEt)) {
                mNativeLeftAvatarWrap = wrap;
            }
        }

        for (ViewGroup vg : viewGroupFields) {
            if (vg == mNativeAccountRow || vg == mNativePwdRow || vg == mNativePrivacyRow
                    || vg == mNativeLoginBtn || vg == mNativeBottomActions || vg == mNativeTopRightView) {
                continue;
            }
            if (isDescendant(vg, mNativeAccountEt) || isDescendant(vg, mNativePwdEt) || isDescendant(vg, mNativeLoginBtn)) {
                continue;
            }
            if (rvField != null ? (vg != rvField && isDescendant(vg, rvField))
                    : (LoginViewFinder.findViewByTypeSuffix(vg, "RecyclerView") != null)) {
                mNativeDropdownPanel = vg;
                mNativeDropdownList = (rvField != null)
                        ? rvField
                        : (ViewGroup) LoginViewFinder.findViewByTypeSuffix(vg, "RecyclerView");
                break;
            }
        }
        if (mNativeDropdownPanel != null) {
            mNativeDropdownDivider = findDropdownDivider(mNativeDropdownPanel, mNativeDropdownList);
        }

        for (TextView tv : forgotCandidates) {
            if (LoginViewFinder.isUnderAny(tv,
                    mNativeAccountRow, mNativePwdRow, mNativePrivacyRow, mNativeLoginBtn,
                    mNativeBottomActions, mNativeTopRightView, mNativeDropdownPanel)) {
                continue;
            }
            if (tv.hasOnClickListeners() || LoginViewFinder.extractTextAnyVisibility(tv).contains("密码")) {
                mNativeForgotTv = tv;
                break;
            }
        }

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, 0,
                mNativeAccountRow, mNativePwdRow, mNativePrivacyRow, mNativeLoginBtn,
                mNativeBottomActions, mNativeTopRightView, mNativeDropdownPanel);
        if (mNativeTopRightView == null) {
            mNativeTopRightView = LoginViewFinder.findTopRightAction(
                    root, mNativeBackBtn, 0,
                    mNativeAccountRow, mNativePwdRow, mNativePrivacyRow, mNativeLoginBtn,
                    mNativeBottomActions, mNativeForgotTv, mNativeDropdownPanel);
        }
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }
    @Override protected View getNativeTopRightAction() { return mNativeTopRightView; }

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
        card.addView(mAccountBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 12f));

        mSnapshot.moveTo(mNativeAccountRow, mAccountBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativeAccountRow.setBackground(null);
        mNativeAccountRow.setPadding(0, 0, 0, 0);
        mNativeAccountRow.setVisibility(View.VISIBLE);
        normalizeRowActionIcons(ctx, mNativeAccountRow);

        suppressInlineAvatar(mNativeLeftPlaceholderIv);
        suppressInlineAvatar(mNativeLeftAvatar);
        suppressInlineAvatar(mNativeLeftAvatarWrap);
        setupCenteredEditTextRow(ctx, mNativeAccountRow, mNativeAccountEt);

        mPwdBox = new FrameLayout(ctx);
        mPwdBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mPwdBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 8f));

        if (mNativePwdRow != null) {
            mSnapshot.moveTo(mNativePwdRow, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mNativePwdRow.setBackground(null);
            mNativePwdRow.setPadding(0, 0, 0, 0);
            mNativePwdRow.setVisibility(View.VISIBLE);
            normalizePwdActionIcons(ctx, mNativePwdRow);
            setupCenteredEditTextRow(ctx, mNativePwdRow, mNativePwdEt);
        } else {
            mSnapshot.moveTo(mNativePwdEt, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            normalizeEditTextVerticalCenter(mNativePwdEt);
        }
        mNativePwdEt.setBackground(null);
        mNativePwdEt.setVisibility(View.VISIBLE);

        if (mNativeForgotTv != null && mNativeForgotTv.getVisibility() == View.VISIBLE) {
            mForgotRow = new LinearLayout(ctx);
            mForgotRow.setOrientation(LinearLayout.HORIZONTAL);
            mForgotRow.setGravity(Gravity.END);
            mForgotBtn = new TextView(ctx);
            String label = LoginViewFinder.extractActionLabelAnyVisibility(mNativeForgotTv);
            mForgotBtn.setText(label.isEmpty() ? "找回密码" : label);
            mForgotBtn.setTextSize(12.5f);
            mForgotBtn.setPadding(UiDsl.dp(ctx, 6f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f));
            mForgotBtn.setOnClickListener(v -> {
                try { mNativeForgotTv.performClick(); } catch (Throwable ignored) {}
            });
            mForgotRow.addView(mForgotBtn);
            card.addView(mForgotRow, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 2f));
        }

        if (mNativePrivacyRow != null) {
            mSnapshot.moveTo(mNativePrivacyRow, card, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
            normalizePrivacyRow(ctx, mNativePrivacyRow);
        }

        TextWatcher accountWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                updateRoundBtnActive();
                keepInlineAvatarsHidden();
                enforceRowGeometry(ctx, mNativeAccountRow, mNativeAccountEt);
                scheduleAvatarSync(s != null ? s.toString().trim() : "");
            }
        };
        TextWatcher pwdWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                enforceRowGeometry(ctx, mNativePwdRow, mNativePwdEt);
                updateRoundBtnActive();
            }
        };
        mSnapshot.addTextWatcher(mNativeAccountEt, accountWatcher);
        mSnapshot.addTextWatcher(mNativePwdEt, pwdWatcher);
    }

    @Override
    protected View buildOverlayView(Context ctx, UiTheme theme) {
        if (mNativeDropdownPanel == null) return null;
        Object frag = (mFragmentRef != null) ? mFragmentRef.get() : null;
        mDropdownCtrl = new AccountDropdownController(
                mActivity, frag, mNativeDropdownPanel, mNativeDropdownList, mNativeDropdownDivider, mBackdrop);
        mDropdownCtrl.bindTargets(
                mAccountBox, mNativeAccountEt, mPwdBox, mForgotRow, mForgotBtn, mNativePrivacyRow);
        return mDropdownCtrl.buildOverlay(ctx, mSnapshot);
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
        if (mForgotBtn != null) {
            mForgotBtn.setTextColor(theme.accentTextColor);
        }

        tintVisibleActionIcons(mNativeAccountRow, theme.textSecondary);
        tintChildImageViews(mNativePwdRow, theme.textSecondary);
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);

        if (mDropdownCtrl != null) {
            mDropdownCtrl.applyTheme(ctx, mBackdrop, theme);
        }

        enforceRowGeometry(ctx, mNativeAccountRow, mNativeAccountEt);
        enforceRowGeometry(ctx, mNativePwdRow, mNativePwdEt);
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
    protected void onResumeChild() {
        keepInlineAvatarsHidden();
        if (mShellRoot != null) {
            Context ctx = mShellRoot.getContext();
            enforceRowGeometry(ctx, mNativeAccountRow, mNativeAccountEt);
            enforceRowGeometry(ctx, mNativePwdRow, mNativePwdEt);
        }
        if (mDropdownCtrl != null) {
            mDropdownCtrl.onResume();
        }
        updateRoundBtnActive();
    }

    @Override
    protected void onDetachChild() {
        mAvatarReqSeq.incrementAndGet();
        if (mPendingAvatarTask != null) {
            mUiHandler.removeCallbacks(mPendingAvatarTask);
            mPendingAvatarTask = null;
        }
        if (mDropdownCtrl != null) {
            mDropdownCtrl.detach();
            mDropdownCtrl = null;
        }
        mFragmentRef = null;
        mDisplayedUin = "";
        mTheme = null;
    }

    private void normalizeRowActionIcons(Context ctx, ViewGroup row) {
        if (row == null) return;
        int boxSize = UiDsl.dp(ctx, 36f);
        int pad = UiDsl.dp(ctx, 8f);
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof ImageView) || isSuppressedAvatar(child)) continue;
            ImageView iv = (ImageView) child;
            mSnapshot.recordStyleOnly(iv);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setPadding(pad, pad, pad, pad);
            ViewGroup.LayoutParams lp = iv.getLayoutParams();
            if (lp != null) {
                lp.width = boxSize;
                lp.height = boxSize;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).topMargin = 0;
                    ((ViewGroup.MarginLayoutParams) lp).bottomMargin = 0;
                }
                if (lp instanceof RelativeLayout.LayoutParams) {
                    ((RelativeLayout.LayoutParams) lp).addRule(RelativeLayout.CENTER_VERTICAL);
                } else if (lp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
                } else if (lp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) lp).gravity |= Gravity.CENTER_VERTICAL;
                }
                iv.setLayoutParams(lp);
            }
        }
    }

    private void tintVisibleActionIcons(ViewGroup row, int color) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c == null || isSuppressedAvatar(c) || c.getClass().getName().endsWith("QQProAvatarView")) continue;
            if (c instanceof ImageView) {
                mSnapshot.recordStyleOnly(c);
                ((ImageView) c).setColorFilter(color);
            } else if (c instanceof ViewGroup) {
                tintVisibleActionIcons((ViewGroup) c, color);
            }
        }
    }

    private void setupCenteredEditTextRow(final Context ctx, final ViewGroup row, final EditText et) {
        if (row == null || et == null) return;
        mSnapshot.recordStyleOnly(row);
        mSnapshot.recordStyleOnly(et);
        et.setBackground(null);

        if (row instanceof LinearLayout) {
            ((LinearLayout) row).setGravity(Gravity.CENTER_VERTICAL);
        } else if (et.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
            RelativeLayout.LayoutParams rl = (RelativeLayout.LayoutParams) et.getLayoutParams();
            rl.removeRule(RelativeLayout.RIGHT_OF);
            rl.removeRule(RelativeLayout.LEFT_OF);
            rl.removeRule(RelativeLayout.END_OF);
            rl.removeRule(RelativeLayout.START_OF);
            rl.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
            rl.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
            rl.addRule(RelativeLayout.CENTER_VERTICAL);
            et.setLayoutParams(rl);
        }

        enforceRowGeometry(ctx, row, et);

        final View.OnLayoutChangeListener etGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (mAttached && needsGeometryRepair(ctx, row, et)) {
                et.post(() -> {
                    if (mAttached) enforceRowGeometry(ctx, row, et);
                });
            }
        };
        et.addOnLayoutChangeListener(etGuard);
        mSnapshot.addCleanup(() -> et.removeOnLayoutChangeListener(etGuard));

        for (int i = 0; i < row.getChildCount(); i++) {
            final View child = row.getChildAt(i);
            if (child == null || child == et || isSuppressedAvatar(child)) continue;
            final View.OnLayoutChangeListener sibGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (mAttached && (r - l) != (or - ol)) {
                    et.post(() -> {
                        if (mAttached) enforceRowGeometry(ctx, row, et);
                    });
                }
            };
            child.addOnLayoutChangeListener(sibGuard);
            mSnapshot.addCleanup(() -> child.removeOnLayoutChangeListener(sibGuard));
        }

        row.post(() -> {
            if (mAttached) enforceRowGeometry(ctx, row, et);
        });
    }

    private void computeRowHorizontalPadding(Context ctx, ViewGroup row, EditText et, int[] outLR) {
        outLR[0] = 0;
        outLR[1] = 0;
        if (row == null || et == null) return;

        if (row instanceof LinearLayout) {
            int leftW = 0;
            int rightW = 0;
            boolean passedEt = false;
            for (int i = 0; i < row.getChildCount(); i++) {
                View c = row.getChildAt(i);
                if (c == null || isSuppressedAvatar(c)) continue;
                if (c == et) {
                    passedEt = true;
                    continue;
                }
                if (c.getVisibility() == View.GONE) continue;
                int w = measureWidthWithMargins(c);
                if (passedEt) rightW += w;
                else leftW += w;
            }
            int diff = leftW - rightW;
            int padL = diff < 0 ? -diff : 0;
            int padR = diff > 0 ? diff : 0;
            int etW = et.getWidth();
            int minCenterTextW = UiDsl.dp(ctx, 110f);
            if (etW > 0) {
                int maxPad = Math.max(0, etW - minCenterTextW);
                if (padL > maxPad) padL = maxPad;
                if (padR > maxPad) padR = maxPad;
            }
            outLR[0] = padL;
            outLR[1] = padR;
            return;
        }

        int minLeft = 0;
        int minRight = 0;
        int rowW = row.getWidth();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c == null || c == et || isSuppressedAvatar(c) || c.getVisibility() == View.GONE) continue;
            int w = measureWidthWithMargins(c);
            if (isLeftSideChild(c, rowW)) minLeft += w;
            else minRight += w;
        }
        int symPad = Math.max(minLeft, minRight);
        int minCenterTextW = UiDsl.dp(ctx, 120f);
        if (rowW > 0 && (rowW - symPad * 2) < minCenterTextW) {
            int maxSym = Math.max(0, (rowW - minCenterTextW) / 2);
            symPad = Math.min(symPad, maxSym);
        }
        outLR[0] = symPad;
        outLR[1] = symPad;
    }

    private static boolean isLeftSideChild(View c, int rowW) {
        ViewGroup.LayoutParams lp = c.getLayoutParams();
        if (lp instanceof RelativeLayout.LayoutParams) {
            int[] rules = ((RelativeLayout.LayoutParams) lp).getRules();
            if (rules != null) {
                if ((rules.length > RelativeLayout.ALIGN_PARENT_LEFT && rules[RelativeLayout.ALIGN_PARENT_LEFT] != 0)
                        || (rules.length > RelativeLayout.ALIGN_PARENT_START && rules[RelativeLayout.ALIGN_PARENT_START] != 0)) {
                    return true;
                }
                if ((rules.length > RelativeLayout.ALIGN_PARENT_RIGHT && rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0)
                        || (rules.length > RelativeLayout.ALIGN_PARENT_END && rules[RelativeLayout.ALIGN_PARENT_END] != 0)) {
                    return false;
                }
            }
        } else if (lp instanceof FrameLayout.LayoutParams) {
            int g = ((FrameLayout.LayoutParams) lp).gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
            if (g == Gravity.LEFT || g == Gravity.START) return true;
            if (g == Gravity.RIGHT || g == Gravity.END) return false;
        }
        return rowW > 0 && (c.getLeft() + c.getWidth() * 0.5f) < (rowW * 0.5f);
    }

    private static int measureWidthWithMargins(View v) {
        int w = v.getWidth();
        if (w <= 0) w = v.getMeasuredWidth();
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (w <= 0 && lp != null && lp.width > 0) w = lp.width;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            w += mlp.leftMargin + mlp.rightMargin;
        }
        return Math.max(0, w);
    }

    private boolean needsGeometryRepair(Context ctx, ViewGroup row, EditText et) {
        if (row == null || et == null) return false;
        computeRowHorizontalPadding(ctx, row, et, mPadLR);
        if (et.getPaddingLeft() != mPadLR[0]
                || et.getPaddingRight() != mPadLR[1]
                || et.getPaddingTop() != 0
                || et.getPaddingBottom() != 0
                || et.getGravity() != Gravity.CENTER) {
            return true;
        }
        ViewGroup.LayoutParams lp = et.getLayoutParams();
        if (row instanceof LinearLayout && lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
            return ll.width != 0 || ll.height != ViewGroup.LayoutParams.MATCH_PARENT
                    || Math.abs(ll.weight - 1f) > 0.01f
                    || ll.gravity != Gravity.CENTER_VERTICAL
                    || ll.leftMargin != 0 || ll.rightMargin != 0
                    || ll.topMargin != 0 || ll.bottomMargin != 0;
        }
        return false;
    }

    private void enforceRowGeometry(Context ctx, ViewGroup row, EditText et) {
        if (row == null || et == null) return;
        computeRowHorizontalPadding(ctx, row, et, mPadLR);
        if (et.getPaddingLeft() != mPadLR[0]
                || et.getPaddingRight() != mPadLR[1]
                || et.getPaddingTop() != 0
                || et.getPaddingBottom() != 0) {
            et.setPadding(mPadLR[0], 0, mPadLR[1], 0);
        }
        if (et.getGravity() != Gravity.CENTER) {
            et.setGravity(Gravity.CENTER);
        }

        ViewGroup.LayoutParams lp = et.getLayoutParams();
        if (lp != null) {
            boolean changed = false;
            if (row instanceof LinearLayout && lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
                if (ll.width != 0) { ll.width = 0; changed = true; }
                if (ll.height != ViewGroup.LayoutParams.MATCH_PARENT) { ll.height = ViewGroup.LayoutParams.MATCH_PARENT; changed = true; }
                if (Math.abs(ll.weight - 1f) > 0.01f) { ll.weight = 1f; changed = true; }
                if (ll.gravity != Gravity.CENTER_VERTICAL) { ll.gravity = Gravity.CENTER_VERTICAL; changed = true; }
            } else {
                if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
                if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
            }
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (mlp.leftMargin != 0 || mlp.rightMargin != 0 || mlp.topMargin != 0 || mlp.bottomMargin != 0) {
                    mlp.setMargins(0, 0, 0, 0);
                    changed = true;
                }
            }
            if (changed) et.setLayoutParams(lp);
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

    private void suppressInlineAvatar(final View v) {
        if (v == null) return;
        mSnapshot.recordStyleOnly(v);
        final ViewGroup.LayoutParams origLp = v.getLayoutParams();
        final int origW = origLp != null ? origLp.width : ViewGroup.LayoutParams.WRAP_CONTENT;
        final int origH = origLp != null ? origLp.height : ViewGroup.LayoutParams.WRAP_CONTENT;
        mSnapshot.addCleanup(() -> {
            try {
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp != null) {
                    lp.width = origW;
                    lp.height = origH;
                    v.setLayoutParams(lp);
                }
            } catch (Throwable ignored) {}
        });
        v.setAlpha(0f);
        v.setVisibility(View.GONE);
        if (origLp != null) {
            origLp.width = 0;
            origLp.height = 0;
            v.setLayoutParams(origLp);
        }
    }

    private void keepInlineAvatarsHidden() {
        hideAndPost(mNativeLeftPlaceholderIv);
        hideAndPost(mNativeLeftAvatar);
        hideAndPost(mNativeLeftAvatarWrap);
    }

    private void hideAndPost(final View v) {
        if (v == null) return;
        v.setAlpha(0f);
        if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
        v.post(() -> {
            if (mAttached) {
                v.setAlpha(0f);
                if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
            }
        });
    }

    private boolean isSuppressedAvatar(View v) {
        return v != null && (v == mNativeLeftPlaceholderIv
                || v == mNativeLeftAvatar || v == mNativeLeftAvatarWrap);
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

        if (rawInput.equals(mDisplayedUin)) return;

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
        if (logo != null) setAvatarWithFade(logo);
    }

    private void setAvatarWithFade(Bitmap bmp) {
        if (mAvatarIv == null || bmp == null) return;
        mAvatarIv.animate().cancel();
        mAvatarIv.setAlpha(0.65f);
        mAvatarIv.setImageBitmap(bmp);
        mAvatarIv.animate().alpha(1.0f).setDuration(160L).start();
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null || mNativeAccountEt == null || mNativePwdEt == null) return;
        boolean ready = !TextUtils.isEmpty(mNativeAccountEt.getText())
                && !TextUtils.isEmpty(mNativePwdEt.getText());
        mRoundBtn.setActive(ready);
    }

    private static ViewGroup resolveDirectParent(View child, ViewGroup root, int maxChildren, View... excl) {
        if (child == null || !(child.getParent() instanceof ViewGroup)) return null;
        ViewGroup p = (ViewGroup) child.getParent();
        if (p == root || p.getChildCount() > maxChildren) return null;
        for (View ex : excl) {
            if (ex != null && (p == ex || isDescendant(p, ex))) return null;
        }
        return p;
    }

    private static View findLeftPlaceholderImageRecursive(View v) {
        if (v == null || v.getClass().getName().endsWith("QQProAvatarView")) return null;
        if (v instanceof ImageView && !v.hasOnClickListeners()) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View hit = findLeftPlaceholderImageRecursive(vg.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static View findDropdownDivider(ViewGroup panel, View list) {
        for (int i = 0; i < panel.getChildCount(); i++) {
            View c = panel.getChildAt(i);
            if (c != null && c != list && !(c instanceof ViewGroup)
                    && !(c instanceof TextView) && !(c instanceof ImageView)) {
                return c;
            }
        }
        return null;
    }
}