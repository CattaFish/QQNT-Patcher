package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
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
import com.tencent.qqnt.patch.uiengine.widget.GlassSupport;
import com.tencent.qqnt.patch.uiengine.widget.GlassTiltCardLayout;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.LoginBottomBarView;
import com.tencent.qqnt.patch.uiengine.widget.RoundActionButtonHost;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.uiengine.widget.ViewSnapshot;

import java.util.ArrayList;
import java.util.List;

/**
 * 所有登录与注册子页共享的基础骨架（布局与动画已解耦至 LoginShellLayoutHelper / LoginTransitionAnimator）。
 */
abstract class LoginShellBase implements LoginUiController.LoginRenderer {

    private final String mShellTag;
    protected final ViewSnapshot mSnapshot = new ViewSnapshot();
    private final LoginTopBarBuilder mTopBarBuilder = new LoginTopBarBuilder();
    private final LoginShellLayoutHelper mLayoutHelper = new LoginShellLayoutHelper();
    private final LoginTransitionAnimator mTransitionAnimator = new LoginTransitionAnimator();
    protected void onEnterSnapshotSkipped(LoginTransitionManager.Snapshot snap) {}
    
    protected boolean isManagedOverlayChild(View child) {
        return false;
    }

    protected View buildOverlayView(Context ctx, UiTheme theme) {
        return null;
    }

    protected Activity mActivity;
    protected ViewGroup mRootView;
    protected FrameLayout mShellRoot;
    protected BackdropStageView mBackdrop;
    protected LinearLayout mPageColumn;
    protected View mTopSpacer;
    protected View mHeaderView;
    protected GlassTiltCardLayout mCardContainer;
    protected LiquidGlassDrawable mCardGlassDrawable;
    protected RoundActionButtonHost mRoundBtn;
    protected View mBottomSpacer;
    protected LoginBottomBarView mBottomBar;
    protected View mCustomBottomView;

    private SystemBarsHelper.Snapshot mSysBarsSnapshot;
    private Runnable mOnWindowFocusRegained;

    protected boolean mAttached = false;
    private boolean mJustAttached = false;
    private UiTheme mCurrentTheme;

    private final Runnable mBlurReadyCallback = this::refreshAllGlassViews;

    private final LoginTransitionAnimator.HostCallback mAnimatorCallback = new LoginTransitionAnimator.HostCallback() {
        @Override
        public boolean isHostAttached() {
            return mAttached;
        }

        @Override
        public void onRefreshGlass() {
            refreshAllGlassViews();
        }
    };

    LoginShellBase(String shellTag) {
        this.mShellTag = shellTag;
    }

    protected abstract boolean bindNativeViews(Object fragment, ViewGroup root);
    protected abstract View getNativeLoginButton();
    protected abstract View getNativeBottomActions();
    protected View getNativeBackButton() { return null; }
    protected View getNativeTopRightAction() { return null; }
    protected View buildHeaderView(Context ctx, UiTheme theme) { return null; }
    protected abstract void populateCard(Context ctx, LinearLayout card, UiTheme theme);
    protected abstract void onApplyChildTheme(Context ctx, UiTheme theme);
    protected void onResumeChild() {}
    protected void onDetachChild() {}
    protected View buildCustomBottomView(Context ctx, UiTheme theme) { return null; }

    protected boolean useRoundActionButton() {
        return true;
    }

    protected boolean allowEnterTransition() {
        return true;
    }

    protected boolean centerVerticallyInLandscape() {
        return false;
    }

    protected float getCardGlassTintScale() {
        return 1.0f;
    }

    final void setWindowFocusCallback(Runnable r) {
        this.mOnWindowFocusRegained = r;
    }

    boolean hasTopBackButton() {
        return mTopBarBuilder.hasBackButton();
    }

    String getTopRightLabel() {
        return mTopBarBuilder.getTopRightLabel();
    }

    List<String> snapshotCustomBottomLabels() {
        List<String> labels = new ArrayList<>();
        if (mCustomBottomView != null && mCustomBottomView.getVisibility() == View.VISIBLE) {
            LoginTransitionAnimator.collectVisibleLabels(mCustomBottomView, labels);
        }
        return labels;
    }

    SystemBarsHelper.Snapshot consumeSysBarsSnapshotForInPlace() {
        SystemBarsHelper.Snapshot snap = mSysBarsSnapshot;
        mSysBarsSnapshot = null;
        return snap;
    }

    void restoreSysBarsSnapshotForInPlace(SystemBarsHelper.Snapshot snap) {
        if (mSysBarsSnapshot == null && snap != null) {
            mSysBarsSnapshot = snap;
        }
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

        LoginTransitionManager.Snapshot forwardSnap = LoginTransitionManager.consumeForwardSnapshot(activity, fragment);
        if (LoginInPlaceRouter.hasInheritedSysBars()) {
            mSysBarsSnapshot = LoginInPlaceRouter.consumeInheritedSysBars();
        }

        try {
            // 必须在 setupRootContainer() 隐藏根视图直接子节点之前快照顶栏按钮可见性
            final View nativeBack = getNativeBackButton();
            final boolean nativeBackWasVisible = (nativeBack != null && nativeBack.getVisibility() == View.VISIBLE);
            final View nativeRight = getNativeTopRightAction();
            final boolean nativeRightWasVisible = (nativeRight != null && nativeRight.getVisibility() == View.VISIBLE);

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
            if (forwardSnap != null && forwardSnap.stageWidth > 0 && forwardSnap.stageHeight > 0) {
                mBackdrop.setExpectedStageSize(forwardSnap.stageWidth, forwardSnap.stageHeight);
            }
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
            mPageColumn.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            UiDsl.disableClipping(mPageColumn);
            mPageColumn.setOnClickListener(v -> hideKeyboard(activity, v));

            mTopSpacer = new View(ctx);
            mPageColumn.addView(mTopSpacer, new LinearLayout.LayoutParams(1, 0, 1.0f));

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
            btnLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            mPageColumn.addView(mRoundBtn, btnLp);

            if (useRoundActionButton()) {
                View nativeBtn = getNativeLoginButton();
                if (nativeBtn != null) {
                    mSnapshot.recordMovedOutside(nativeBtn);
                    mRoundBtn.attachNativeButton(nativeBtn);
                } else {
                    mRoundBtn.setVisibility(View.GONE);
                }
            } else {
                mRoundBtn.setVisibility(View.GONE);
            }

            mBottomSpacer = new View(ctx);
            mPageColumn.addView(mBottomSpacer, new LinearLayout.LayoutParams(1, UiDsl.dp(ctx, 80f)));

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
                    
            View overlayView = buildOverlayView(ctx, theme);
            if (overlayView != null) {
                mShellRoot.addView(overlayView);
            }

            boolean forceShowBack = LoginInPlaceRouter.hasInPlaceBackStack(activity);
            View topBar = mTopBarBuilder.build(
                    ctx, activity, statusH,
                    nativeBack, nativeBackWasVisible,
                    nativeRight, nativeRightWasVisible,
                    forceShowBack);
            if (topBar != null) {
                mShellRoot.addView(topBar);
            }

            mountShellIntoRoot(ctx);

            View.OnLayoutChangeListener layoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
                enforceRootFullBleed();
                int w = r - l;
                int h = b - t;
                if (w > 0 && h > 0) {
                    mLayoutHelper.update(
                            ctx, w, h, statusH, navH, mTransitionAnimator.isRunning(), centerVerticallyInLandscape(), mCurrentTheme,
                            mPageColumn, mTopSpacer, mHeaderView, mCardContainer,
                            mRoundBtn, mBottomSpacer, mBottomBar, mCustomBottomView
                    );
                    refreshAllGlassViews();
                }
            };
            mShellRoot.addOnLayoutChangeListener(layoutListener);
            mSnapshot.addCleanup(() -> {
                if (mShellRoot != null) mShellRoot.removeOnLayoutChangeListener(layoutListener);
            });

            int[] initSize = new int[2];
            UiDsl.getRealWindowSize(ctx, activity, initSize);
            int initW = (forwardSnap != null && forwardSnap.stageWidth > 0 && ((forwardSnap.stageWidth > forwardSnap.stageHeight) == (initSize[0] > initSize[1])))
                    ? forwardSnap.stageWidth : initSize[0];
            int initH = (forwardSnap != null && forwardSnap.stageHeight > 0 && ((forwardSnap.stageWidth > forwardSnap.stageHeight) == (initSize[0] > initSize[1])))
                    ? forwardSnap.stageHeight : initSize[1];
            mLayoutHelper.reset(initW > initH);

            mAttached = true;
            mJustAttached = true;
            applyTheme(theme);
            mLayoutHelper.update(
                    ctx, initW, initH, statusH, navH, false, centerVerticallyInLandscape(), mCurrentTheme,
                    mPageColumn, mTopSpacer, mHeaderView, mCardContainer,
                    mRoundBtn, mBottomSpacer, mBottomBar, mCustomBottomView
            );
            applySystemBars(activity, theme);

            if (forwardSnap != null && allowEnterTransition()) {
                mTransitionAnimator.play(
                        forwardSnap, mLayoutHelper.getLastMeasuredCardH(),
                        mShellRoot, mCardContainer, mHeaderView, mTopBarBuilder,
                        mBottomBar, mCustomBottomView, mAnimatorCallback
                );
            } else if (forwardSnap != null) {
                onEnterSnapshotSkipped(forwardSnap);
            }
            return true;
        } catch (Throwable t) {
            performDetachCleanup();
            throw t;
        }
    }

    private void setupRootContainer() {
        mSnapshot.recordStyleOnly(mRootView);
        mRootView.setBackground(null);
        mRootView.setPadding(0, 0, 0, 0);

        ViewParent parent = mRootView.getParent();
        while (parent instanceof View) {
            View pv = (View) parent;
            if (pv.getBackground() != null) {
                mSnapshot.recordStyleOnly(pv);
                pv.setBackground(null);
            }
            if (pv.getId() == android.R.id.content) {
                break;
            }
            parent = pv.getParent();
        }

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
            if (child == null || mShellTag.equals(child.getTag()) || isManagedOverlayChild(child)) continue;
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

        if (mJustAttached) {
            mJustAttached = false;
        } else {
            LoginTransitionManager.Snapshot backSnap = LoginTransitionManager.consumeBackSnapshot(mActivity);
            if (backSnap != null && mCardContainer != null) {
                int targetH = mCardContainer.getHeight();
                if (targetH <= 0) targetH = mLayoutHelper.getLastMeasuredCardH();
                if (targetH <= 0 && mLayoutHelper.getLastMeasuredCardW() > 0) {
                    targetH = LoginShellLayoutHelper.measureViewHeightForWidth(
                            mCardContainer, mLayoutHelper.getLastMeasuredCardW());
                }
                mTransitionAnimator.play(
                        backSnap, targetH,
                        mShellRoot, mCardContainer, mHeaderView, mTopBarBuilder,
                        mBottomBar, mCustomBottomView, mAnimatorCallback
                );
            }
        }
        refreshAllGlassViews();
    }

    @Override
    public final void onPause() {
        mTransitionAnimator.cancel();
        if (mRoundBtn != null) mRoundBtn.pauseAnim();
    }

    @Override
    public final void detach() {
        if (!mAttached) return;
        performDetachCleanup();
    }

    private void performDetachCleanup() {
        mAttached = false;
        mJustAttached = false;
        mTransitionAnimator.cancel();
        if (mSysBarsSnapshot != null) {
            SystemBarsHelper.restore(mActivity, mSysBarsSnapshot);
            mSysBarsSnapshot = null;
        }
        if (mCardContainer != null) mCardContainer.cancelTiltAnim();
        if (mRoundBtn != null) mRoundBtn.pauseAnim();
        if (mBottomBar != null) mBottomBar.detach();
        if (mBackdrop != null) {
            mBackdrop.removeBlurListener(mBlurReadyCallback);
            mBackdrop.release();
        }
        try {
            onDetachChild();
        } catch (Throwable ignored) {}
        mSnapshot.restoreAll();
        if (mShellRoot != null && mShellRoot.getParent() instanceof ViewGroup) {
            ((ViewGroup) mShellRoot.getParent()).removeView(mShellRoot);
        }
        mTopBarBuilder.reset();
        mShellRoot = null;
        mBackdrop = null;
        mPageColumn = null;
        mTopSpacer = null;
        mHeaderView = null;
        mBottomSpacer = null;
        mCardContainer = null;
        mCardGlassDrawable = null;
        mRoundBtn = null;
        mBottomBar = null;
        mCustomBottomView = null;
        mOnWindowFocusRegained = null;
        mRootView = null;
        mActivity = null;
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
                    ((LinearLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER_VERTICAL;
                } else if (lp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) lp).gravity |= android.view.Gravity.CENTER_VERTICAL;
                }
                iv.setLayoutParams(lp);
            }
        }
    }

    protected void normalizeEditTextVerticalCenter(EditText et) {
        if (et == null) return;
        mSnapshot.recordStyleOnly(et);
        et.setPadding(et.getPaddingLeft(), 0, et.getPaddingRight(), 0);
        et.setGravity(android.view.Gravity.CENTER);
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
                ((FrameLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER;
            } else if (lp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER_VERTICAL;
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
        if (root instanceof TextView
                && !(root instanceof android.widget.EditText)
                && !(root instanceof android.widget.CompoundButton)) {
            TextView tv = (TextView) root;
            mSnapshot.recordStyleOnly(tv);
            LoginViewFinder.setTextSizeSpIfNeeded(tv, 13.5f);
            applyUniformSpanColorsIfNeeded(tv, color);
            tv.setTextColor(color);
        } else if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintChildTextViews(vg.getChildAt(i), color);
            }
        }
    }

    private void applyUniformSpanColorsIfNeeded(final TextView tv, int plainColor) {
        int linkColor = (mCurrentTheme != null) ? mCurrentTheme.linkTextColor : plainColor;
        Runnable restore = GlassSupport.applySpanColors(tv, plainColor, linkColor, true, false);
        if (restore != null) {
            mSnapshot.addCleanup(restore);
        }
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