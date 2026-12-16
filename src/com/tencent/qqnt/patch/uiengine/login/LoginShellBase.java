package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.BackdropStageView;
import com.tencent.qqnt.patch.uiengine.widget.GlassTiltCardLayout;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.LoginBottomBarView;
import com.tencent.qqnt.patch.uiengine.widget.RoundActionButtonHost;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

/**
 * 所有登录与注册子页共享的基础骨架：
 * - 接入 BackdropStageView + GlassTiltCardLayout + LoginTopBarBuilder + SystemBarsHelper
 * - 自适应 RelativeLayout / FrameLayout / LinearLayout / ScrollView 等各类根容器
 */
abstract class LoginShellBase implements LoginUiController.LoginRenderer {

    private final String mShellTag;
    protected final ViewSnapshot mSnapshot = new ViewSnapshot();
    private final LoginTopBarBuilder mTopBarBuilder = new LoginTopBarBuilder();

    protected Activity mActivity;
    protected ViewGroup mRootView;
    protected FrameLayout mShellRoot;
    protected BackdropStageView mBackdrop;
    protected LinearLayout mPageColumn;
    protected View mHeaderView;
    protected GlassTiltCardLayout mCardContainer;
    protected LiquidGlassDrawable mCardGlassDrawable;
    protected RoundActionButtonHost mRoundBtn;
    protected LoginBottomBarView mBottomBar;
    protected View mCustomBottomView;

    private SystemBarsHelper.Snapshot mSysBarsSnapshot;
    private Runnable mOnWindowFocusRegained;

    protected boolean mAttached = false;
    private boolean mLastLandscape = false;
    private UiTheme mCurrentTheme;

    private final Runnable mBlurReadyCallback = this::refreshAllGlassViews;

    LoginShellBase(String shellTag) {
        this.mShellTag = shellTag;
    }

    protected abstract boolean bindNativeViews(Object fragment, ViewGroup root);
    protected abstract View getNativeLoginButton();
    protected abstract View getNativeBottomActions();
    protected View getNativeBackButton() { return null; }
    protected TextView getNativeTopRightAction() { return null; }
    protected View buildHeaderView(Context ctx, UiTheme theme) { return null; }
    protected abstract void populateCard(Context ctx, LinearLayout card, UiTheme theme);
    protected abstract void onApplyChildTheme(Context ctx, UiTheme theme);
    protected void onResumeChild() {}
    protected void onDetachChild() {}
    protected View buildCustomBottomView(Context ctx, UiTheme theme) { return null; }

    protected float getCardGlassTintScale() {
        return 1.0f;
    }

    final void setWindowFocusCallback(Runnable r) {
        this.mOnWindowFocusRegained = r;
    }

    @Override
    public final boolean attach(Object fragment, View rootView, Activity activity, UiTheme theme, Runnable onSwitchOriginal) {
        if (mAttached || !(rootView instanceof ViewGroup) || activity == null) {
            return mAttached;
        }
        mActivity = activity;
        mRootView = (ViewGroup) rootView;
        mCurrentTheme = theme;
        if (!bindNativeViews(fragment, mRootView)) {
            return false;
        }

        setupRootContainer();

        Context ctx = mRootView.getContext();
        int statusH = UiDsl.getStatusBarHeight(ctx);
        int navH = UiDsl.getNavigationBarHeight(ctx);

        mShellRoot = new FrameLayout(ctx) {
            @Override
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                if (mAttached) {
                    enforceRootFullBleed();
                    applySystemBars(mActivity, mCurrentTheme);
                }
            }

            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && mAttached && mOnWindowFocusRegained != null) {
                    mOnWindowFocusRegained.run();
                }
            }
        };
        mShellRoot.setTag(mShellTag);
        mShellRoot.setClickable(true);
        mShellRoot.setFocusable(true);
        UiDsl.disableClipping(mShellRoot);

        mBackdrop = new BackdropStageView(ctx, "login");
        mBackdrop.addBlurListener(mBlurReadyCallback);
        mShellRoot.addView(mBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scrollView = new ScrollView(ctx);
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        UiDsl.disableClipping(scrollView);
        scrollView.setOnScrollChangeListener((v, sx, sy, osx, osy) -> refreshAllGlassViews());

        mPageColumn = new LinearLayout(ctx);
        mPageColumn.setOrientation(LinearLayout.VERTICAL);
        mPageColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        UiDsl.disableClipping(mPageColumn);
        mPageColumn.setOnClickListener(v -> hideKeyboard(activity, v));

        mPageColumn.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1.15f));

        mHeaderView = buildHeaderView(ctx, theme);
        if (mHeaderView != null) {
            mPageColumn.addView(mHeaderView);
        }

        mCardContainer = new GlassTiltCardLayout(ctx);
        mCardContainer.setOrientation(LinearLayout.VERTICAL);
        int cardPad = UiDsl.dp(ctx, 18f);
        mCardContainer.setPadding(cardPad, UiDsl.dp(ctx, 20f), cardPad, UiDsl.dp(ctx, 16f));
        mCardContainer.setOnEmptyClickListener(() -> hideKeyboard(activity, mCardContainer));
        UiDsl.disableClipping(mCardContainer);
        mPageColumn.addView(mCardContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        populateCard(ctx, mCardContainer, theme);

        int btnSize = UiDsl.dp(ctx, theme.actionBtnSizeDp);
        mRoundBtn = new RoundActionButtonHost(ctx, theme);
        mRoundBtn.bindBackdrop(mBackdrop);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(btnSize, btnSize);
        btnLp.topMargin = UiDsl.dp(ctx, 24f);
        btnLp.bottomMargin = UiDsl.dp(ctx, 10f);
        btnLp.gravity = Gravity.CENTER_HORIZONTAL;
        mPageColumn.addView(mRoundBtn, btnLp);

        View nativeBtn = getNativeLoginButton();
        mSnapshot.recordMovedOutside(nativeBtn);
        mRoundBtn.attachNativeButton(nativeBtn);

        mPageColumn.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 0.75f));

        View nativeBottom = getNativeBottomActions();
        if (nativeBottom != null) {
            mBottomBar = new LoginBottomBarView(ctx);
            mBottomBar.bindBackdrop(mBackdrop);
            mBottomBar.bindNativeActionsView(nativeBottom, theme);
            mPageColumn.addView(mBottomBar, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 0f));
        } else {
            mCustomBottomView = buildCustomBottomView(ctx, theme);
            if (mCustomBottomView != null) {
                mPageColumn.addView(mCustomBottomView, UiDsl.linearLp(
                        ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 0f));
            }
        }

        scrollView.addView(mPageColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mShellRoot.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View topBar = mTopBarBuilder.build(ctx, activity, statusH, getNativeBackButton(), getNativeTopRightAction());
        if (topBar != null) {
            mShellRoot.addView(topBar);
        }

        mountShellIntoRoot(ctx);

        View.OnLayoutChangeListener layoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
            enforceRootFullBleed();
            int w = r - l;
            int h = b - t;
            if (w > 0 && h > 0) {
                updateResponsiveLayout(ctx, w, h, statusH, navH);
                refreshAllGlassViews();
            }
        };
        mShellRoot.addOnLayoutChangeListener(layoutListener);
        mSnapshot.addCleanup(() -> {
            if (mShellRoot != null) mShellRoot.removeOnLayoutChangeListener(layoutListener);
        });

        int initW = ctx.getResources().getDisplayMetrics().widthPixels;
        int initH = ctx.getResources().getDisplayMetrics().heightPixels;
        mLastLandscape = !(initW > initH);
        updateResponsiveLayout(ctx, initW, initH, statusH, navH);

        mAttached = true;
        applyTheme(theme);

        applySystemBars(activity, theme);
        mShellRoot.post(() -> {
            if (mAttached) {
                enforceRootFullBleed();
                applySystemBars(mActivity, mCurrentTheme);
            }
        });
        return true;
    }

    private void setupRootContainer() {
        mSnapshot.recordStyleOnly(mRootView);
        mRootView.setPadding(0, 0, 0, 0);

        final boolean origFitsSysWin = mRootView.getFitsSystemWindows();
        mRootView.setFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT >= 20) {
            mRootView.setOnApplyWindowInsetsListener((v, insets) -> {
                v.setPadding(0, 0, 0, 0);
                return insets;
            });
            mSnapshot.addCleanup(() -> {
                mRootView.setOnApplyWindowInsetsListener(null);
                mRootView.setFitsSystemWindows(origFitsSysWin);
            });
        } else {
            mSnapshot.addCleanup(() -> mRootView.setFitsSystemWindows(origFitsSysWin));
        }

        boolean isLinearRoot = mRootView instanceof LinearLayout;
        boolean isScrollRoot = (mRootView instanceof ScrollView)
                || mRootView.getClass().getName().endsWith("ScrollView");
        int hideVis = (isLinearRoot || isScrollRoot) ? View.GONE : View.INVISIBLE;

        for (int i = 0; i < mRootView.getChildCount(); i++) {
            View child = mRootView.getChildAt(i);
            if (child == null || mShellTag.equals(child.getTag())) continue;
            mSnapshot.recordStyleOnly(child);
            child.setVisibility(hideVis);
        }
    }

    private void mountShellIntoRoot(Context ctx) {
        boolean isScrollRoot = (mRootView instanceof ScrollView)
                || mRootView.getClass().getName().endsWith("ScrollView");
        if (isScrollRoot) {
            if (mRootView instanceof ScrollView) {
                final ScrollView sv = (ScrollView) mRootView;
                final boolean origFill = sv.isFillViewport();
                sv.setFillViewport(true);
                mSnapshot.addCleanup(() -> sv.setFillViewport(origFill));
            }
            FrameLayout wrapper = new FrameLayout(ctx);
            for (int i = mRootView.getChildCount() - 1; i >= 0; i--) {
                View orig = mRootView.getChildAt(i);
                if (orig != null) mSnapshot.moveTo(orig, wrapper, null);
            }
            wrapper.addView(mShellRoot, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mRootView.addView(wrapper, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mSnapshot.addCleanup(() -> mRootView.removeView(wrapper));
        } else if (mRootView instanceof LinearLayout) {
            mRootView.addView(mShellRoot, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            mRootView.addView(mShellRoot, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private void enforceRootFullBleed() {
        if (mRootView == null) return;
        if (mRootView.getFitsSystemWindows()) {
            mRootView.setFitsSystemWindows(false);
        }
        if (mRootView.getPaddingLeft() != 0 || mRootView.getPaddingTop() != 0
                || mRootView.getPaddingRight() != 0 || mRootView.getPaddingBottom() != 0) {
            mRootView.setPadding(0, 0, 0, 0);
        }
    }

    private void applySystemBars(Activity activity, UiTheme theme) {
        if (activity == null || theme == null) return;
        mSysBarsSnapshot = SystemBarsHelper.applyTransparent(activity, !theme.isNight, mSysBarsSnapshot);
    }

    @Override
    public final void applyTheme(UiTheme theme) {
        if (!mAttached || theme == null || mShellRoot == null) return;
        mCurrentTheme = theme;
        Context ctx = mShellRoot.getContext();

        if (mBackdrop != null) mBackdrop.applyTheme(theme);

        if (mCardContainer != null) {
            mCardGlassDrawable = new LiquidGlassDrawable(ctx, mBackdrop, mCardContainer, theme, theme.cardRadiusDp, false)
                    .setTintAlphaScale(getCardGlassTintScale());
            mCardContainer.setBackground(mCardGlassDrawable);
            mCardContainer.bindGlassDrawable(mCardGlassDrawable);
        }

        if (mRoundBtn != null) {
            int targetBtnSize = UiDsl.dp(ctx, theme.actionBtnSizeDp);
            ViewGroup.LayoutParams blp = mRoundBtn.getLayoutParams();
            if (blp != null && (blp.width != targetBtnSize || blp.height != targetBtnSize)) {
                blp.width = targetBtnSize;
                blp.height = targetBtnSize;
                mRoundBtn.setLayoutParams(blp);
            }
            mRoundBtn.applyTheme(theme);
        }

        if (mBottomBar != null) mBottomBar.applyTheme(theme);
        mTopBarBuilder.applyTheme(ctx, mBackdrop, theme);
        applySystemBars(mActivity, theme);

        onApplyChildTheme(ctx, theme);
        refreshAllGlassViews();
    }

    @Override
    public final void onResume() {
        if (!mAttached) return;
        enforceRootFullBleed();
        applySystemBars(mActivity, mCurrentTheme);
        onResumeChild();
        refreshAllGlassViews();
    }

    private void refreshAllGlassViews() {
        if (mCardContainer != null) mCardContainer.invalidate();
        if (mRoundBtn != null) mRoundBtn.refreshGlass();
        if (mBottomBar != null) mBottomBar.refreshGlass();
        mTopBarBuilder.invalidate();
        invalidateViewTree(mCustomBottomView);
    }

    private static void invalidateViewTree(View v) {
        if (v == null) return;
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                invalidateViewTree(vg.getChildAt(i));
            }
        }
    }

    @Override
    public final void onPause() {
        if (mRoundBtn != null) mRoundBtn.pauseAnim();
    }

    @Override
    public final void detach() {
        if (!mAttached) return;
        mAttached = false;
        SystemBarsHelper.restore(mActivity, mSysBarsSnapshot);
        mSysBarsSnapshot = null;
        if (mCardContainer != null) mCardContainer.cancelTiltAnim();
        if (mRoundBtn != null) mRoundBtn.pauseAnim();
        if (mBottomBar != null) mBottomBar.detach();
        if (mBackdrop != null) {
            mBackdrop.removeBlurListener(mBlurReadyCallback);
            mBackdrop.release();
        }
        onDetachChild();
        mSnapshot.restoreAll();
        if (mShellRoot != null && mShellRoot.getParent() instanceof ViewGroup) {
            ((ViewGroup) mShellRoot.getParent()).removeView(mShellRoot);
        }
        mTopBarBuilder.reset();
        mShellRoot = null;
        mBackdrop = null;
        mCardContainer = null;
        mCardGlassDrawable = null;
        mRoundBtn = null;
        mBottomBar = null;
        mCustomBottomView = null;
        mOnWindowFocusRegained = null;
        mActivity = null;
    }

    private void updateResponsiveLayout(Context ctx, int w, int h, int statusH, int navH) {
        if (mPageColumn == null || mCardContainer == null) return;
        boolean landscape = w > h;
        int sidePad = UiDsl.dp(ctx, 20f);
        int cardW = landscape
                ? Math.min((int) (w * 0.44f), UiDsl.dp(ctx, 370f))
                : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));

        ViewGroup.LayoutParams cardLp = mCardContainer.getLayoutParams();
        if (cardLp != null && cardLp.width != cardW) {
            cardLp.width = cardW;
            mCardContainer.setLayoutParams(cardLp);
        }

        if (mBottomBar != null && mBottomBar.getLayoutParams() != null) {
            ViewGroup.LayoutParams blp = mBottomBar.getLayoutParams();
            int targetBarW = landscape ? cardW : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));
            if (blp.width != targetBarW) {
                blp.width = targetBarW;
                mBottomBar.setLayoutParams(blp);
            }
        }

        if (mCustomBottomView != null && mCustomBottomView.getLayoutParams() != null) {
            ViewGroup.LayoutParams clp = mCustomBottomView.getLayoutParams();
            int targetBarW = landscape ? cardW : Math.min(w - sidePad * 2, UiDsl.dp(ctx, 380f));
            if (clp.width != targetBarW) {
                clp.width = targetBarW;
                mCustomBottomView.setLayoutParams(clp);
            }
        }

        if (landscape != mLastLandscape) {
            mLastLandscape = landscape;
            int bottomPad = navH + UiDsl.dp(ctx, 18f);
            if (landscape) {
                int leftPad = Math.max(UiDsl.dp(ctx, 36f), (int) (w * 0.06f));
                mPageColumn.setGravity(Gravity.START);
                mPageColumn.setPadding(leftPad, statusH + UiDsl.dp(ctx, 44f), sidePad, bottomPad);
                alignToCardCenter(mHeaderView, cardW);
                alignToCardCenter(mRoundBtn, cardW);
            } else {
                mPageColumn.setGravity(Gravity.CENTER_HORIZONTAL);
                mPageColumn.setPadding(sidePad, statusH + UiDsl.dp(ctx, 56f), sidePad, bottomPad);
                resetCenter(mHeaderView);
                resetCenter(mRoundBtn);
            }
        }
    }

    protected void normalizePwdActionIcons(Context ctx, ViewGroup pwdRow) {
        if (pwdRow == null) return;
        int boxSize = UiDsl.dp(ctx, 38f);
        int pad = UiDsl.dp(ctx, 9f);

        for (int i = 0; i < pwdRow.getChildCount(); i++) {
            View child = pwdRow.getChildAt(i);
            if (!(child instanceof ImageView)) continue;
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

    protected void normalizeEditTextVerticalCenter(EditText et) {
        if (et == null) return;
        mSnapshot.recordStyleOnly(et);
        et.setPadding(et.getPaddingLeft(), 0, et.getPaddingRight(), 0);
        et.setGravity(Gravity.CENTER);
        ViewGroup.LayoutParams lp = et.getLayoutParams();
        if (lp != null) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) lp).topMargin = 0;
                ((ViewGroup.MarginLayoutParams) lp).bottomMargin = 0;
            }
            if (lp instanceof RelativeLayout.LayoutParams) {
                ((RelativeLayout.LayoutParams) lp).addRule(RelativeLayout.CENTER_VERTICAL);
            } else if (lp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) lp).gravity = Gravity.CENTER;
            } else if (lp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
            }
            et.setLayoutParams(lp);
        }
    }

    protected void tintChildImageViews(View root, int color) {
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

    protected static boolean isDescendant(ViewGroup parent, View target) {
        if (parent == null || target == null) return false;
        ViewParent p = target.getParent();
        while (p instanceof View) {
            if (p == parent) return true;
            p = p.getParent();
        }
        return false;
    }

    protected void tintChildTextViews(View root, int color) {
        if (root == null) return;
        if (root instanceof TextView && !(root instanceof android.widget.EditText)) {
            mSnapshot.recordStyleOnly(root);
            ((TextView) root).setTextColor(color);
        } else if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintChildTextViews(vg.getChildAt(i), color);
            }
        }
    }

    private static void alignToCardCenter(View v, int cardW) {
        if (v == null || !(v.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.gravity = Gravity.START;
        lp.leftMargin = (lp.width > 0) ? Math.max(0, (cardW - lp.width) / 2) : 0;
        v.setLayoutParams(lp);
    }

    private static void resetCenter(View v) {
        if (v == null || !(v.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.leftMargin = 0;
        v.setLayoutParams(lp);
    }

    private static void hideKeyboard(Activity act, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            View focused = act.getCurrentFocus();
            if (focused != null) focused.clearFocus();
        } catch (Throwable ignored) {}
    }
}