package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.BackdropStageView;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.ThemeHelper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 国家/区号选择页 (NewStyleCountryActivity) 液态玻璃控制器（无硬编码 ID 强依赖）。
 */
public final class CountryCodeStyler {

    private static final String SHELL_TAG = "zzz_custom_country_shell";
    private static final int FALLBACK_BACK_BTN = 0x7f0a4f61;
    private static final int FALLBACK_LIST_VIEW = 0x7f0a16ad;

    private static final Map<Activity, CountryCodeStyler> sInstances =
            Collections.synchronizedMap(new WeakHashMap<Activity, CountryCodeStyler>());

    private final Activity mActivity;
    private final ViewSnapshot mSnapshot = new ViewSnapshot();

    private ViewGroup mRootContent;
    private FrameLayout mShellRoot;
    private BackdropStageView mBackdrop;

    private FrameLayout mBackCircleBtn;
    private ImageView mBackCustomIv;
    private BackChevronView mBackIconView;
    private TextView mTitleTv;

    private LinearLayout mSearchBox;
    private SearchIconView mSearchIconView;
    private EditText mSearchEt;
    private ClearIconView mSearchClearBtn;

    private View mNativeListView;
    private View mNativeBackBtn;
    private TextView mEmptyHintTv;

    private CountryIndexBarView mQuickIndexBar;
    private FrameLayout mLetterBubbleBox;
    private TextView mLetterBubbleTv;
    private CountryListHelper mListHelper;

    private UiTheme mCurrentTheme;
    private int mAppliedThemeVersion = -1;
    private boolean mAppliedNight = false;
    private SystemBarsHelper.Snapshot mSysBarsSnapshot;
    private Application.ActivityLifecycleCallbacks mLifecycleCallback;
    private boolean mAttached = false;

    private final Runnable mBlurReadyCallback = this::refreshAllGlassViews;
    private final Runnable mHideBubbleTask = () -> {
        if (mLetterBubbleBox != null && mLetterBubbleBox.getVisibility() == View.VISIBLE) {
            mLetterBubbleBox.animate().cancel();
            mLetterBubbleBox.animate()
                    .alpha(0f)
                    .setDuration(180L)
                    .withEndAction(() -> {
                        if (mLetterBubbleBox != null) mLetterBubbleBox.setVisibility(View.GONE);
                    })
                    .start();
        }
    };

    private CountryCodeStyler(Activity activity) {
        this.mActivity = activity;
    }

    public static void onActivityCreated(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!CustomUiModule.isLoginUiActive()) return;

        CountryCodeStyler existing = sInstances.get(activity);
        if (existing != null) {
            existing.syncWithConfig();
            return;
        }
        CountryCodeStyler styler = new CountryCodeStyler(activity);
        if (styler.attach()) {
            sInstances.put(activity, styler);
            styler.registerLifecycleWatcher();
        }
    }

    public static void onGetView(Object adapterOrHost, int position, View itemView) {
        if (itemView == null || !CustomUiModule.isLoginUiActive()) return;
        Activity act = UiDsl.unwrapActivity(itemView.getContext());
        if (act == null) return;
        CountryCodeStyler styler = sInstances.get(act);
        if (styler == null || !styler.mAttached || styler.mListHelper == null) return;
        boolean hasIndex = (styler.mQuickIndexBar != null && styler.mQuickIndexBar.getVisibility() == View.VISIBLE);
        styler.mListHelper.styleRow(position, itemView, styler.mCurrentTheme, hasIndex);
    }

    private boolean attach() {
        if (mAttached) return true;

        View contentView = mActivity.findViewById(android.R.id.content);
        if (!(contentView instanceof ViewGroup) || ((ViewGroup) contentView).getChildCount() == 0) return false;
        View firstChild = ((ViewGroup) contentView).getChildAt(0);
        if (!(firstChild instanceof ViewGroup)) return false;

        mRootContent = (ViewGroup) firstChild;
        mNativeListView = resolveNativeListView();
        if (mNativeListView == null) return false;
        mNativeBackBtn = resolveNativeBackButton();

        Intent intent = mActivity.getIntent();
        String selCode = intent != null && intent.getStringExtra("k_code") != null
                ? intent.getStringExtra("k_code").trim() : "";
        String selName = intent != null && intent.getStringExtra("k_name") != null
                ? intent.getStringExtra("k_name").trim() : "";

        mListHelper = CountryListHelper.create(mActivity, mNativeListView, selCode, selName);
        if (mListHelper == null) return false;

        Context ctx = mActivity;
        UiTheme theme = ThemeManager.loadActiveTheme(ctx);
        mCurrentTheme = theme;
        mAppliedThemeVersion = ThemeManager.getVersion();
        mAppliedNight = isNightSafe();

        setupRootContainer();

        int statusH = UiDsl.getStatusBarHeight(ctx);
        int navH = UiDsl.getNavigationBarHeight(ctx);

        mShellRoot = new FrameLayout(ctx);
        mShellRoot.setTag(SHELL_TAG);
        mShellRoot.setClickable(true);
        mShellRoot.setFocusable(true);
        UiDsl.disableClipping(mShellRoot);

        String bgScene = theme.hasSceneBackground("country") ? "country" : "login";
        mBackdrop = new BackdropStageView(ctx, bgScene);
        mBackdrop.addBlurListener(mBlurReadyCallback);
        mShellRoot.addView(mBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout mainCol = new LinearLayout(ctx);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setPadding(0, statusH, 0, 0);
        UiDsl.disableClipping(mainCol);

        mainCol.addView(buildTopBar(ctx));
        mainCol.addView(buildSearchRow(ctx));

        FrameLayout listWrap = new FrameLayout(ctx);
        listWrap.setClipChildren(true);
        listWrap.setClipToPadding(true);
        mainCol.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mSnapshot.moveTo(mNativeListView, listWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        configureListView(ctx, navH);

        mEmptyHintTv = new TextView(ctx);
        mEmptyHintTv.setText("未找到匹配的国家或地区");
        mEmptyHintTv.setTextSize(14f);
        mEmptyHintTv.setGravity(Gravity.CENTER);
        mEmptyHintTv.setVisibility(View.GONE);
        listWrap.addView(mEmptyHintTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        mQuickIndexBar = new CountryIndexBarView(ctx);
        mQuickIndexBar.setOnIndexListener(new CountryIndexBarView.OnIndexListener() {
            @Override
            public void onSelect(String rawKey, String displayLabel) {
                showIndexBubble(displayLabel);
                mListHelper.scrollToGroup(rawKey);
                hideKeyboard();
            }

            @Override
            public void onRelease() {
                hideIndexBubbleDelayed();
            }
        });
        FrameLayout.LayoutParams idxLp = new FrameLayout.LayoutParams(
                UiDsl.dp(ctx, 22f), ViewGroup.LayoutParams.WRAP_CONTENT);
        idxLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        idxLp.rightMargin = UiDsl.dp(ctx, 6f);
        idxLp.topMargin = UiDsl.dp(ctx, 6f);
        idxLp.bottomMargin = navH + UiDsl.dp(ctx, 16f);
        listWrap.addView(mQuickIndexBar, idxLp);

        int bubbleSize = UiDsl.dp(ctx, 66f);
        mLetterBubbleBox = new FrameLayout(ctx);
        mLetterBubbleBox.setVisibility(View.GONE);
        mLetterBubbleTv = new TextView(ctx);
        mLetterBubbleTv.setTextSize(26f);
        mLetterBubbleTv.getPaint().setFakeBoldText(true);
        mLetterBubbleTv.setGravity(Gravity.CENTER);
        mLetterBubbleBox.addView(mLetterBubbleTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        listWrap.addView(mLetterBubbleBox, new FrameLayout.LayoutParams(
                bubbleSize, bubbleSize, Gravity.CENTER));

        mShellRoot.addView(mainCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mRootContent.addView(mShellRoot, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSnapshot.addCleanup(() -> {
            if (mShellRoot != null && mShellRoot.getParent() instanceof ViewGroup) {
                ((ViewGroup) mShellRoot.getParent()).removeView(mShellRoot);
            }
        });

        mAttached = true;
        applyTheme(theme);
        mQuickIndexBar.updateFromMap(mListHelper.getCurrentIndexMap());
        mListHelper.notifyDataChanged();
        return true;
    }

    private View resolveNativeListView() {
        for (Field f : mActivity.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType().getName().endsWith("PinnedDividerListView")) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(mActivity);
                    if (v instanceof View) return (View) v;
                } catch (Throwable ignored) {}
            }
        }
        View byType = LoginViewFinder.findViewByTypeSuffix(mRootContent, "PinnedDividerListView");
        if (byType != null) return byType;
        return mActivity.findViewById(FALLBACK_LIST_VIEW);
    }

    private View resolveNativeBackButton() {
        View byStructure = findFirstClickableBackView(mRootContent);
        if (byStructure != null) return byStructure;
        return mActivity.findViewById(FALLBACK_BACK_BTN);
    }

    private View findFirstClickableBackView(View v) {
        if (v == null || v == mNativeListView) return null;
        if (v.getClass().getName().endsWith("IndexView")) return null;
        if (!(v instanceof ViewGroup) && v.hasOnClickListeners()) {
            return v;
        }
        if (v instanceof ViewGroup) {
            if (v.hasOnClickListeners() && v != mRootContent) {
                return v;
            }
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View hit = findFirstClickableBackView(vg.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private void setupRootContainer() {
        mSnapshot.recordStyleOnly(mRootContent);
        mRootContent.setBackground(null);
        mRootContent.setPadding(0, 0, 0, 0);

        ViewParent parent = mRootContent.getParent();
        if (parent instanceof View) {
            View pv = (View) parent;
            if (pv.getBackground() != null) {
                mSnapshot.recordStyleOnly(pv);
                pv.setBackground(null);
            }
        }

        final boolean origFits = mRootContent.getFitsSystemWindows();
        mRootContent.setFitsSystemWindows(false);
        mSnapshot.addCleanup(() -> mRootContent.setFitsSystemWindows(origFits));

        for (int i = 0; i < mRootContent.getChildCount(); i++) {
            View child = mRootContent.getChildAt(i);
            if (child == null || SHELL_TAG.equals(child.getTag()) || child == mNativeListView) continue;
            mSnapshot.recordStyleOnly(child);
            child.setVisibility(View.INVISIBLE);
        }
    }

    private View buildTopBar(Context ctx) {
        FrameLayout bar = new FrameLayout(ctx);
        int padH = UiDsl.dp(ctx, 16f);
        bar.setPadding(padH, UiDsl.dp(ctx, 10f), padH, UiDsl.dp(ctx, 8f));
        UiDsl.disableClipping(bar);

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
            hideKeyboard();
            try {
                if (mNativeBackBtn != null && mNativeBackBtn.hasOnClickListeners()) {
                    mNativeBackBtn.performClick();
                } else {
                    mActivity.onBackPressed();
                }
            } catch (Throwable t) {
                mActivity.onBackPressed();
            }
        });

        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(btnSize, btnSize);
        bLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        bar.addView(mBackCircleBtn, bLp);

        mTitleTv = new TextView(ctx);
        mTitleTv.setText("选择国家或地区");
        mTitleTv.setTextSize(17.5f);
        mTitleTv.setLetterSpacing(0.04f);
        mTitleTv.getPaint().setFakeBoldText(true);
        mTitleTv.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.gravity = Gravity.CENTER;
        bar.addView(mTitleTv, tLp);

        return bar;
    }

    private View buildSearchRow(Context ctx) {
        mSearchBox = new LinearLayout(ctx);
        mSearchBox.setOrientation(LinearLayout.HORIZONTAL);
        mSearchBox.setGravity(Gravity.CENTER_VERTICAL);
        mSearchBox.setPadding(UiDsl.dp(ctx, 14f), 0, UiDsl.dp(ctx, 8f), 0);

        int iconSize = UiDsl.dp(ctx, 18f);
        mSearchIconView = new SearchIconView(ctx);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        iLp.rightMargin = UiDsl.dp(ctx, 10f);
        mSearchBox.addView(mSearchIconView, iLp);

        mSearchEt = new EditText(ctx);
        mSearchEt.setBackground(null);
        mSearchEt.setSingleLine(true);
        mSearchEt.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        mSearchEt.setHint("搜索国家、地区或区号");
        mSearchEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        mSearchEt.setPadding(0, 0, 0, 0);
        mSearchEt.setGravity(Gravity.CENTER_VERTICAL);
        mSearchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString() : "";
                if (mSearchClearBtn != null) {
                    mSearchClearBtn.setVisibility(q.trim().isEmpty() ? View.GONE : View.VISIBLE);
                }
                applySearchQuery(q);
            }
        });
        mSearchBox.addView(mSearchEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        int clearSize = UiDsl.dp(ctx, 32f);
        mSearchClearBtn = new ClearIconView(ctx);
        mSearchClearBtn.setVisibility(View.GONE);
        mSearchClearBtn.setPadding(UiDsl.dp(ctx, 7f), UiDsl.dp(ctx, 7f), UiDsl.dp(ctx, 7f), UiDsl.dp(ctx, 7f));
        mSearchClearBtn.setOnClickListener(v -> {
            if (mSearchEt != null) {
                mSearchEt.setText("");
                mSearchEt.clearFocus();
            }
            hideKeyboard();
        });
        mSearchBox.addView(mSearchClearBtn, new LinearLayout.LayoutParams(clearSize, clearSize));

        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 44f));
        int side = UiDsl.dp(ctx, 16f);
        boxLp.leftMargin = side;
        boxLp.rightMargin = side;
        boxLp.topMargin = UiDsl.dp(ctx, 4f);
        boxLp.bottomMargin = UiDsl.dp(ctx, 6f);
        mSearchBox.setLayoutParams(boxLp);
        return mSearchBox;
    }

    private void configureListView(Context ctx, int navH) {
        mSnapshot.recordStyleOnly(mNativeListView);
        mNativeListView.setVisibility(View.VISIBLE);
        mNativeListView.setBackground(null);
        mNativeListView.setPadding(0, 0, 0, navH + UiDsl.dp(ctx, 20f));
        if (mNativeListView instanceof ViewGroup) {
            ((ViewGroup) mNativeListView).setClipToPadding(false);
        }
        mNativeListView.setVerticalScrollBarEnabled(false);

        try {
            mNativeListView.getClass().getMethod("setCacheColorHint", int.class).invoke(mNativeListView, Color.TRANSPARENT);
        } catch (Throwable ignored) {}
        try {
            mNativeListView.getClass().getMethod("setSelector", Drawable.class)
                    .invoke(mNativeListView, new ColorDrawable(Color.TRANSPARENT));
        } catch (Throwable ignored) {}

        installListScrollListener();

        if (mListHelper.getFloatingDivider() != null) {
            mSnapshot.recordStyleOnly(mListHelper.getFloatingDivider());
        }
    }

    private void installListScrollListener() {
        try {
            ClassLoader cl = mActivity.getClassLoader();
            Class<?> listenerClz = Class.forName("com.tencent.widget.AbsListView$OnScrollListener", false, cl);
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listenerClz}, (p, method, args) -> {
                if ("onScrollStateChanged".equals(method.getName()) && args != null && args.length >= 2) {
                    int state = (Integer) args[1];
                    if (state == 1) {
                        hideKeyboard();
                        if (mSearchEt != null) mSearchEt.clearFocus();
                    }
                }
                return null;
            });
            mNativeListView.getClass().getMethod("setOnScrollListener", listenerClz).invoke(mNativeListView, proxy);
            mSnapshot.addCleanup(() -> {
                try {
                    mNativeListView.getClass().getMethod("setOnScrollListener", listenerClz).invoke(mNativeListView, new Object[]{null});
                } catch (Throwable ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    private void applySearchQuery(String query) {
        if (mListHelper == null) return;
        boolean hasResult = mListHelper.filter(query);
        if (!hasResult) {
            if (mNativeListView != null) mNativeListView.setVisibility(View.GONE);
            if (mQuickIndexBar != null) mQuickIndexBar.setVisibility(View.GONE);
            if (mEmptyHintTv != null) mEmptyHintTv.setVisibility(View.VISIBLE);
            return;
        }
        if (mEmptyHintTv != null) mEmptyHintTv.setVisibility(View.GONE);
        if (mNativeListView != null) mNativeListView.setVisibility(View.VISIBLE);
        if (mQuickIndexBar != null) {
            mQuickIndexBar.updateFromMap(mListHelper.getCurrentIndexMap());
        }
        mListHelper.notifyDataChanged();
        mListHelper.scrollToPosition(0);
    }

    private void applyTheme(UiTheme theme) {
        if (!mAttached || theme == null) return;
        mCurrentTheme = theme;
        Context ctx = mActivity;

        mSysBarsSnapshot = SystemBarsHelper.applyTransparent(mActivity, !theme.isNight, mSysBarsSnapshot);
        if (mBackdrop != null) mBackdrop.applyTheme(theme);

        if (mBackCircleBtn != null) {
            mBackCircleBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mBackCircleBtn, theme, 0f, true));
            refreshBackIcon(ctx, theme);
        }
        if (mTitleTv != null) {
            mTitleTv.setTextColor(theme.textPrimary);
            mTitleTv.setShadowLayer(4f, 0f, 1f, theme.textShadowColor);
        }
        if (mSearchBox != null) {
            mSearchBox.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mSearchBox, theme, 22f, false));
        }
        if (mSearchIconView != null) {
            mSearchIconView.setColor(theme.textHint);
        }
        if (mSearchEt != null) {
            mSearchEt.setTextColor(theme.textPrimary);
            mSearchEt.setHintTextColor(theme.textHint);
        }
        if (mSearchClearBtn != null) {
            mSearchClearBtn.setColor(theme.textSecondary);
        }
        if (mEmptyHintTv != null) {
            mEmptyHintTv.setTextColor(theme.textSecondary);
        }
        if (mQuickIndexBar != null) {
            mQuickIndexBar.applyTheme(ctx, mBackdrop, theme);
        }
        if (mLetterBubbleBox != null) {
            mLetterBubbleBox.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mLetterBubbleBox, theme, 20f, false));
            mLetterBubbleTv.setTextColor(theme.accentTextColor);
        }
        mListHelper.styleFloatingDivider(ctx, theme);
        mListHelper.notifyDataChanged();
        refreshAllGlassViews();
    }

    private void refreshBackIcon(Context ctx, UiTheme theme) {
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

    private void showIndexBubble(String label) {
        if (mLetterBubbleBox == null || mLetterBubbleTv == null) return;
        mLetterBubbleBox.removeCallbacks(mHideBubbleTask);
        mLetterBubbleBox.animate().cancel();
        mLetterBubbleTv.setText(label);
        mLetterBubbleBox.setAlpha(1f);
        mLetterBubbleBox.setVisibility(View.VISIBLE);
    }

    private void hideIndexBubbleDelayed() {
        if (mLetterBubbleBox == null) return;
        mLetterBubbleBox.removeCallbacks(mHideBubbleTask);
        mLetterBubbleBox.postDelayed(mHideBubbleTask, 180L);
    }

    private void syncWithConfig() {
        if (!CustomUiModule.isLoginUiActive()) {
            detach();
            return;
        }
        if (!mAttached) return;
        int curVer = ThemeManager.getVersion();
        boolean curNight = isNightSafe();
        if (mAppliedThemeVersion != curVer || mAppliedNight != curNight) {
            mAppliedThemeVersion = curVer;
            mAppliedNight = curNight;
            applyTheme(ThemeManager.loadActiveTheme(mActivity));
        } else {
            mSysBarsSnapshot = SystemBarsHelper.applyTransparent(mActivity, !mCurrentTheme.isNight, mSysBarsSnapshot);
        }
        refreshAllGlassViews();
    }

    private void detach() {
        if (!mAttached) return;
        mAttached = false;
        sInstances.remove(mActivity);
        unregisterLifecycleWatcher();

        if (mLetterBubbleBox != null) {
            mLetterBubbleBox.removeCallbacks(mHideBubbleTask);
        }
        if (mListHelper != null) {
            mListHelper.restoreOriginalData();
        }

        SystemBarsHelper.restore(mActivity, mSysBarsSnapshot);
        mSysBarsSnapshot = null;
        if (mBackdrop != null) {
            mBackdrop.removeBlurListener(mBlurReadyCallback);
            mBackdrop.release();
        }
        mSnapshot.restoreAll();
    }

    private void registerLifecycleWatcher() {
        Application app = mActivity.getApplication();
        if (app == null || mLifecycleCallback != null) return;
        final WeakReference<Activity> actRef = new WeakReference<>(mActivity);
        mLifecycleCallback = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {
                if (a == actRef.get()) syncWithConfig();
            }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle outState) {}
            @Override public void onActivityDestroyed(Activity a) {
                if (a == actRef.get()) detach();
            }
        };
        app.registerActivityLifecycleCallbacks(mLifecycleCallback);
    }

    private void unregisterLifecycleWatcher() {
        Application app = mActivity != null ? mActivity.getApplication() : null;
        if (app != null && mLifecycleCallback != null) {
            try {
                app.unregisterActivityLifecycleCallbacks(mLifecycleCallback);
            } catch (Throwable ignored) {}
            mLifecycleCallback = null;
        }
    }

    private void refreshAllGlassViews() {
        if (mBackCircleBtn != null) mBackCircleBtn.invalidate();
        if (mSearchBox != null) mSearchBox.invalidate();
        if (mQuickIndexBar != null) mQuickIndexBar.invalidate();
        if (mLetterBubbleBox != null && mLetterBubbleBox.getVisibility() == View.VISIBLE) {
            mLetterBubbleBox.invalidate();
        }
        if (mNativeListView != null) mNativeListView.invalidate();
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) mActivity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && mSearchEt != null) {
                imm.hideSoftInputFromWindow(mSearchEt.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isNightSafe() {
        try {
            return ThemeHelper.isNightMode();
        } catch (Throwable ignored) {
            return false;
        }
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
            mPath.reset();
            mPath.moveTo(ox + s * 0.62f, oy + s * 0.24f);
            mPath.lineTo(ox + s * 0.35f, oy + s * 0.50f);
            mPath.lineTo(ox + s * 0.62f, oy + s * 0.76f);
            canvas.drawPath(mPath, mPaint);
        }
    }

    private static final class SearchIconView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchIconView(Context context) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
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
            mPaint.setStrokeWidth(Math.max(1.8f, s * 0.11f));
            float r = s * 0.28f;
            float cx = ox + s * 0.43f;
            float cy = oy + s * 0.43f;
            canvas.drawCircle(cx, cy, r, mPaint);
            float d = r * 0.707f;
            canvas.drawLine(cx + d, cy + d, ox + s * 0.84f, oy + s * 0.84f, mPaint);
        }
    }

    private static final class ClearIconView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ClearIconView(Context context) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setColor(int color) {
            if (mPaint.getColor() != color) {
                mPaint.setColor(color);
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth() - getPaddingLeft() - getPaddingRight();
            int h = getHeight() - getPaddingTop() - getPaddingBottom();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float cx = getPaddingLeft() + w * 0.5f;
            float cy = getPaddingTop() + h * 0.5f;
            float r = s * 0.28f;
            mPaint.setStrokeWidth(Math.max(1.8f, s * 0.11f));
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, mPaint);
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, mPaint);
        }
    }
}