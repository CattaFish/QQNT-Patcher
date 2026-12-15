package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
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
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.LoginBottomBarView;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.RoundActionButtonHost;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

/**
 * 所有登录与注册子页共享的基础骨架：
 * - 接入场景背景舞台 (scene="login") + 全局模糊缓存
 * - 自适应 RelativeLayout / FrameLayout / LinearLayout / ScrollView 等各类根容器
 * - 液态玻璃参数、圆角、按钮尺寸与自定义图标全部由 UiTheme 驱动
 * - 顶部栏支持左侧返回圆键与右侧可选辅助胶囊按钮
 * - 底部系统三大金刚与状态栏沉浸（退出/关闭时无损还原）
 */
abstract class LoginShellBase implements LoginUiController.LoginRenderer {

    private static final String TAG = "LoginShellBase";

    private final String mShellTag;
    protected final ViewSnapshot mSnapshot = new ViewSnapshot();

    protected Activity mActivity;
    protected ViewGroup mRootView;
    protected FrameLayout mShellRoot;
    protected BackdropStageView mBackdrop;
    protected LinearLayout mPageColumn;
    protected View mHeaderView;
    protected LinearLayout mCardContainer;
    protected RoundActionButtonHost mRoundBtn;
    protected LoginBottomBarView mBottomBar;
    protected View mCustomBottomView;

    private FrameLayout mBackCircleBtn;
    private ImageView mBackCustomIv;
    private BackChevronView mBackIconView;
    private TextView mTopRightGlassBtn;

    private boolean mNavStateSaved = false;
    private int mOrigNavBarColor = Color.BLACK;
    private int mOrigStatusBarColor = Color.TRANSPARENT;
    private int mOrigSysUiFlags = 0;
    private boolean mOrigNavContrastEnforced = true;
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

        mSnapshot.recordStyleOnly(mRootView);
        mRootView.setPadding(0, 0, 0, 0);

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

        Context ctx = mRootView.getContext();
        int statusH = UiDsl.getStatusBarHeight(ctx);
        int navH = UiDsl.getNavigationBarHeight(ctx);

        mShellRoot = new FrameLayout(ctx) {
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

        mCardContainer = new LinearLayout(ctx);
        mCardContainer.setOrientation(LinearLayout.VERTICAL);
        int cardPad = UiDsl.dp(ctx, 18f);
        mCardContainer.setPadding(cardPad, UiDsl.dp(ctx, 20f), cardPad, UiDsl.dp(ctx, 16f));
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

        View topBar = buildTopBar(ctx, activity, statusH);
        if (topBar != null) {
            mShellRoot.addView(topBar);
        }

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
                if (orig != null) {
                    mSnapshot.moveTo(orig, wrapper, null);
                }
            }
            wrapper.addView(mShellRoot, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mRootView.addView(wrapper, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mSnapshot.addCleanup(() -> mRootView.removeView(wrapper));
        } else if (isLinearRoot) {
            mRootView.addView(mShellRoot, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            mRootView.addView(mShellRoot, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        View.OnLayoutChangeListener layoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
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

        applyTransparentSystemBars(activity, theme);
        mShellRoot.post(() -> {
            if (mAttached && mActivity != null && mCurrentTheme != null) {
                applyTransparentSystemBars(mActivity, mCurrentTheme);
            }
        });
        return true;
    }

    @Override
    public final void applyTheme(UiTheme theme) {
        if (!mAttached || theme == null || mShellRoot == null) return;
        mCurrentTheme = theme;
        Context ctx = mShellRoot.getContext();

        if (mBackdrop != null) mBackdrop.applyTheme(theme);

        if (mCardContainer != null) {
            mCardContainer.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mCardContainer, theme, theme.cardRadiusDp, false));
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

        if (mBackCircleBtn != null) {
            mBackCircleBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mBackCircleBtn, theme, 0f, true));
            refreshBackButtonIcon(ctx, theme);
        }

        if (mTopRightGlassBtn != null) {
            mTopRightGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mTopRightGlassBtn, theme, 999f, false));
            mTopRightGlassBtn.setTextColor(theme.textPrimary);
        }

        if (mActivity != null) {
            applyTransparentSystemBars(mActivity, theme);
        }

        onApplyChildTheme(ctx, theme);
        refreshAllGlassViews();
    }

    @Override
    public final void onResume() {
        if (!mAttached) return;
        onResumeChild();
        refreshAllGlassViews();
    }

    private void refreshBackButtonIcon(Context ctx, UiTheme theme) {
        if (mBackCircleBtn == null || mBackCustomIv == null || mBackIconView == null) return;
        Bitmap customBack = theme.resolveIcon(ctx, "ic_back", UiDsl.dp(ctx, 26f));
        if (customBack != null && !customBack.isRecycled()) {
            int pad = UiDsl.dp(ctx, 8f);
            mBackCircleBtn.setPadding(pad, pad, pad, pad);
            mBackCustomIv.setImageBitmap(customBack);
            if (theme.tintCustomIcons) {
                mBackCustomIv.setColorFilter(theme.textPrimary);
            } else {
                mBackCustomIv.clearColorFilter();
            }
            mBackCustomIv.setVisibility(View.VISIBLE);
            mBackIconView.setVisibility(View.GONE);
        } else {
            int pad = UiDsl.dp(ctx, 9f);
            mBackCircleBtn.setPadding(pad, pad, pad, pad);
            mBackCustomIv.setImageDrawable(null);
            mBackCustomIv.setVisibility(View.GONE);
            mBackIconView.setColor(theme.textPrimary);
            mBackIconView.setVisibility(View.VISIBLE);
        }
    }

    private void refreshAllGlassViews() {
        if (mCardContainer != null) mCardContainer.invalidate();
        if (mRoundBtn != null) mRoundBtn.refreshGlass();
        if (mBottomBar != null) mBottomBar.refreshGlass();
        if (mBackCircleBtn != null) mBackCircleBtn.invalidate();
        if (mTopRightGlassBtn != null) mTopRightGlassBtn.invalidate();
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
        restoreSystemBars();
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
        mShellRoot = null;
        mBackdrop = null;
        mRoundBtn = null;
        mBottomBar = null;
        mBackCircleBtn = null;
        mBackCustomIv = null;
        mBackIconView = null;
        mTopRightGlassBtn = null;
        mCustomBottomView = null;
        mOnWindowFocusRegained = null;
        mActivity = null;
    }

    @SuppressWarnings("deprecation")
    private void applyTransparentSystemBars(Activity activity, UiTheme theme) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            View decor = window.getDecorView();

            if (!mNavStateSaved) {
                mOrigNavBarColor = window.getNavigationBarColor();
                mOrigStatusBarColor = window.getStatusBarColor();
                mOrigSysUiFlags = decor.getSystemUiVisibility();
                if (Build.VERSION.SDK_INT >= 29) {
                    mOrigNavContrastEnforced = window.isNavigationBarContrastEnforced();
                }
                mNavStateSaved = true;
            }

            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setStatusBarColor(Color.TRANSPARENT);

            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(false);
                window.setStatusBarContrastEnforced(false);
            }

            int flags = decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;

            boolean useDarkIcons = theme != null && !theme.isNight;
            if (Build.VERSION.SDK_INT >= 23) {
                if (useDarkIcons) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
            }
            if (useDarkIcons) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
            decor.requestApplyInsets();
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void restoreSystemBars() {
        if (!mNavStateSaved || mActivity == null || mActivity.isDestroyed()) return;
        try {
            Window window = mActivity.getWindow();
            if (window == null) return;
            window.setNavigationBarColor(mOrigNavBarColor);
            window.setStatusBarColor(mOrigStatusBarColor);
            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(mOrigNavContrastEnforced);
            }
            window.getDecorView().setSystemUiVisibility(mOrigSysUiFlags);
            window.getDecorView().requestApplyInsets();
        } catch (Throwable ignored) {}
        mNavStateSaved = false;
    }

    private View buildTopBar(Context ctx, Activity activity, int statusH) {
        final View nativeBack = getNativeBackButton();
        boolean showBack = (nativeBack != null && nativeBack.getVisibility() == View.VISIBLE);

        final TextView nativeRight = getNativeTopRightAction();
        String rightLabel = (nativeRight != null && nativeRight.getVisibility() == View.VISIBLE && nativeRight.getText() != null)
                ? nativeRight.getText().toString().trim()
                : "";
        boolean showRight = !rightLabel.isEmpty();

        if (!showBack && !showRight) {
            return null;
        }

        FrameLayout bar = new FrameLayout(ctx);
        UiDsl.disableClipping(bar);
        int padH = UiDsl.dp(ctx, 16f);
        bar.setPadding(padH, statusH + UiDsl.dp(ctx, 10f), padH, UiDsl.dp(ctx, 6f));

        if (showBack) {
            int btnSize = UiDsl.dp(ctx, 40f);
            mBackCircleBtn = new FrameLayout(ctx);
            int iconPad = UiDsl.dp(ctx, 9f);
            mBackCircleBtn.setPadding(iconPad, iconPad, iconPad, iconPad);

            mBackCustomIv = new ImageView(ctx);
            mBackCustomIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mBackCustomIv.setVisibility(View.GONE);
            mBackCircleBtn.addView(mBackCustomIv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            mBackIconView = new BackChevronView(ctx, Color.WHITE);
            mBackCircleBtn.addView(mBackIconView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            PressMotion.attach(mBackCircleBtn, PressMotion.SCALE_BOTTOM_BTN);
            mBackCircleBtn.setOnClickListener(v -> {
                try {
                    nativeBack.performClick();
                } catch (Throwable t) {
                    PLog.e(TAG, "返回按钮透传异常", t);
                    if (t instanceof Error) throw (Error) t;
                    activity.onBackPressed();
                }
            });

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(btnSize, btnSize);
            lp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            bar.addView(mBackCircleBtn, lp);
        }

        if (showRight) {
            mTopRightGlassBtn = new TextView(ctx);
            mTopRightGlassBtn.setText(rightLabel);
            mTopRightGlassBtn.setTextSize(12.5f);
            mTopRightGlassBtn.setSingleLine(true);
            mTopRightGlassBtn.setEllipsize(TextUtils.TruncateAt.END);
            mTopRightGlassBtn.setGravity(Gravity.CENTER);
            int ph = UiDsl.dp(ctx, 14f);
            mTopRightGlassBtn.setPadding(ph, 0, ph, 0);
            PressMotion.attach(mTopRightGlassBtn, PressMotion.SCALE_PILL);
            mTopRightGlassBtn.setOnClickListener(v -> {
                try {
                    nativeRight.performClick();
                } catch (Throwable t) {
                    PLog.e(TAG, "顶部右侧辅助按钮透传异常", t);
                    if (t instanceof Error) throw (Error) t;
                }
            });

            FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 36f));
            rlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            bar.addView(mTopRightGlassBtn, rlp);
        }

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.TOP;
        bar.setLayoutParams(barLp);
        return bar;
    }

    private static final class BackChevronView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        BackChevronView(Context context, int color) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setColor(color);
        }

        void setColor(int color) {
            if (mPaint.getColor() != color) {
                mPaint.setColor(color);
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float s = Math.min(w, h);
            float ox = (w - s) * 0.5f;
            float oy = (h - s) * 0.5f;
            mPaint.setStrokeWidth(Math.max(2.2f, s * 0.105f));

            float xRight = ox + s * 0.62f;
            float xLeft = ox + s * 0.35f;
            float yTop = oy + s * 0.24f;
            float yMid = oy + s * 0.50f;
            float yBot = oy + s * 0.76f;

            mPath.reset();
            mPath.moveTo(xRight, yTop);
            mPath.lineTo(xLeft, yMid);
            mPath.lineTo(xRight, yBot);
            canvas.drawPath(mPath, mPaint);
        }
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

    /**
     * 修复密码框小眼睛与清空叉叉被压扁变形的问题：
     * 保留原 LayoutParams 水平对齐规则，强制 FIT_CENTER + 38dp 正方热区 + 四边等比 9dp 内边距 + 垂直居中。
     */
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