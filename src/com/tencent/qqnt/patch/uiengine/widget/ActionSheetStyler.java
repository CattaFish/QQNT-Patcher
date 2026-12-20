package com.tencent.qqnt.patch.uiengine.widget;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ThemeHelper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 全局 ActionSheet 液态玻璃适配器：
 * - 登录/注册页内复用缓存壁纸实时折射并跟随 custom_ui 外观模式
 * - 非登录页使用独立磨砂玻璃底并严格跟随 QQ 内部日夜模式（避免串用残留壁纸）
 * - 兼容 prepareContentViews() / updateAllButton() 重建与 show(ZI) 的 adjustNavigationBar 覆盖
 */
public final class ActionSheetStyler {

    private static final String TAG = "ActionSheetStyler";
    private static final String NO_CACHE_SCENE = "__no_cache__";
    private static final float SHEET_RADIUS_DP = 22f;

    private static final int FALLBACK_MAIN_TITLE_TV = 0x7f0a0131;
    private static final int FALLBACK_BTN_TITLE_TV = 0x7f0a011d;
    private static final int FALLBACK_BTN_SUB_TV = 0x7f0a809f;
    private static final int FALLBACK_CANCEL_BTN = 0x7f0a011c;
    private static final int FALLBACK_ACCUSE_BTN = 0x7f0a011b;
    private static final int FALLBACK_CANCEL_GAP = 0x7f0a0124;

    private static final int TAG_ROW_BG = 0x5A5A9001;
    private static final int TAG_GAP_BG = 0x5A5A9002;

    private static final class SheetState {
        ViewSnapshot snapshot;
        boolean decorated;
        int appliedThemeVersion = -1;
        boolean appliedNight = false;
        boolean appliedSceneCache = false;
        boolean savedWindowState = false;
        float origDimAmount = 0.5f;
        int origNavBarColor = Color.BLACK;
        int origStatusBarColor = Color.TRANSPARENT;
        int origSysUiFlags = 0;
        boolean origNavContrastEnforced = true;
    }

    private static final Map<Dialog, SheetState> sStates =
            Collections.synchronizedMap(new WeakHashMap<Dialog, SheetState>());

    private ActionSheetStyler() {}

    public static void onDialogPrepared(Object dialogObj) {
        if (!(dialogObj instanceof Dialog)) return;
        final Dialog dialog = (Dialog) dialogObj;
        try {
            SheetState st = sStates.get(dialog);
            if (!CustomUiModule.isModuleActive()) {
                if (st != null && st.decorated) {
                    restoreSheetState(dialog, st);
                }
                return;
            }

            ViewGroup contentContainer = getFieldOrNull(dialog, "mContentContainer", ViewGroup.class);
            if (contentContainer == null || contentContainer.getChildCount() == 0) {
                return;
            }

            applyGlassStyling(dialog, contentContainer);
        } catch (Throwable t) {
            PLog.w(TAG, "美化 ActionSheet 异常，保留原版: " + t.getMessage());
        }
    }

    private static void applyGlassStyling(Dialog dialog, ViewGroup contentContainer) {
        Context ctx = dialog.getContext();
        if (ctx == null) return;

        Activity hostAct = UiDsl.unwrapActivity(ctx);
        UiTheme probeTheme = ThemeManager.loadActiveTheme(ctx);
        String resolvedScene = SceneBackdropRegistry.resolveSceneKey(hostAct, probeTheme);
        boolean allowSceneCache = (resolvedScene != null);
        boolean curNight = allowSceneCache ? ThemeManager.isEffectiveNightMode() : isNightSafe();
        UiTheme theme = allowSceneCache
                ? probeTheme
                : ThemeManager.loadActiveThemeForMode(ctx, curNight);
        int curVer = ThemeManager.getVersion();

        SheetState st = sStates.get(dialog);
        if (st == null) {
            st = new SheetState();
            sStates.put(dialog, st);
        }

        boolean themeUnchanged = st.decorated
                && st.appliedThemeVersion == curVer
                && st.appliedNight == curNight
                && st.appliedSceneCache == allowSceneCache;

        if (themeUnchanged) {
            // 始终重新同步透明窗口参数，防止 show(ZI) 内的 adjustNavigationBar 覆写导航栏颜色
            configureDialogWindow(dialog, st, theme);
            if (anyChildUnstyled(dialog, contentContainer)) {
                styleContentChildren(ctx, dialog, st.snapshot, contentContainer, theme);
            }
            contentContainer.invalidate();
            return;
        }

        if (st.decorated) {
            restoreSheetState(dialog, st);
        }

        ViewSnapshot snap = new ViewSnapshot();
        st.snapshot = snap;
        st.appliedThemeVersion = curVer;
        st.appliedNight = curNight;
        st.appliedSceneCache = allowSceneCache;
        st.decorated = true;

        configureDialogWindow(dialog, st, theme);

        ViewGroup rootView = getFieldOrNull(dialog, "mRootView", ViewGroup.class);
        if (rootView != null) {
            Drawable rootBg = rootView.getBackground();
            if (rootBg instanceof ColorDrawable) {
                int color = ((ColorDrawable) rootBg).getColor();
                if ((color & 0x00FFFFFF) == 0 && Color.alpha(color) > 64) {
                    snap.recordStyleOnly(rootView);
                    rootView.setBackgroundColor(Color.argb(theme.isNight ? 56 : 36, 0, 0, 0));
                }
            }
        }

        View actionView = getFieldOrNull(dialog, "mActionView", View.class);
        if (actionView != null && actionView.getBackground() != null) {
            snap.recordStyleOnly(actionView);
            actionView.setBackground(null);
        }

        String sceneKey = allowSceneCache ? resolvedScene : NO_CACHE_SCENE;
        snap.recordStyleOnly(contentContainer);
        contentContainer.setBackground(
                new ScreenGlassSheetDrawable(ctx, contentContainer, theme, sceneKey, SHEET_RADIUS_DP));

        int navH = UiDsl.getNavigationBarHeight(ctx);
        int existingBottom = contentContainer.getPaddingBottom()
                + (actionView != null ? actionView.getPaddingBottom() : 0)
                + (rootView != null ? rootView.getPaddingBottom() : 0);
        if (navH > 0 && existingBottom < navH) {
            contentContainer.setPadding(
                    contentContainer.getPaddingLeft(),
                    contentContainer.getPaddingTop(),
                    contentContainer.getPaddingRight(),
                    contentContainer.getPaddingBottom() + navH);
        }

        GlassSupport.attachLiveRefractionTracker(contentContainer);
        styleContentChildren(ctx, dialog, snap, contentContainer, theme);
        contentContainer.invalidate();
    }

    private static boolean anyChildUnstyled(Dialog dialog, ViewGroup contentContainer) {
        if (!(contentContainer.getBackground() instanceof ScreenGlassSheetDrawable)) {
            return true;
        }
        CharSequence cancelText = getFieldOrNull(dialog, "mCancelText", CharSequence.class);
        int count = contentContainer.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = contentContainer.getChildAt(i);
            if (child == null) continue;
            if (isCancelContainer(child, cancelText, i == count - 1)) {
                View cancelBtn = resolveCancelButton(child);
                if (cancelBtn != null && cancelBtn.getBackground() != cancelBtn.getTag(TAG_ROW_BG)) {
                    return true;
                }
                continue;
            }
            Object expected = child.getTag(TAG_ROW_BG);
            if (expected != null && child.getBackground() != expected) {
                return true;
            }
            if (expected == null && !isThinDivider(contentContainer.getContext(), child)) {
                return true;
            }
        }
        return false;
    }

    private static void styleContentChildren(
            Context ctx, Dialog dialog, ViewSnapshot snap, ViewGroup contentContainer, UiTheme theme) {
        int count = contentContainer.getChildCount();
        if (count == 0) return;

        CharSequence mainTitle = getFieldOrNull(dialog, "mMainTitle", CharSequence.class);
        TextView mainTitleTv = getFieldOrNull(dialog, "mainTitleText", TextView.class);
        CharSequence cancelText = getFieldOrNull(dialog, "mCancelText", CharSequence.class);

        int titleIdx = -1;
        int cancelIdx = -1;
        for (int i = 0; i < count; i++) {
            View c = contentContainer.getChildAt(i);
            if (c == null) continue;
            if (titleIdx == -1 && i == 0
                    && ((mainTitleTv != null && (c == mainTitleTv || isUnder(c, mainTitleTv)))
                    || (mainTitle != null && c.findViewById(FALLBACK_MAIN_TITLE_TV) != null))) {
                titleIdx = i;
            }
            if (cancelIdx == -1 && isCancelContainer(c, cancelText, i == count - 1)) {
                cancelIdx = i;
            }
        }

        int firstBtnIdx = -1;
        int lastBtnIdx = -1;
        for (int i = 0; i < count; i++) {
            if (i == titleIdx || i == cancelIdx) continue;
            View c = contentContainer.getChildAt(i);
            if (c == null || isThinDivider(ctx, c)) continue;
            if (firstBtnIdx == -1) firstBtnIdx = i;
            lastBtnIdx = i;
        }

        float rPx = UiDsl.dp(ctx, SHEET_RADIUS_DP);
        int hairlinePx = UiDsl.hairlinePx(ctx);
        int pressColor = theme.isNight ? Color.argb(30, 255, 255, 255) : Color.argb(20, 0, 0, 0);

        for (int i = 0; i < count; i++) {
            View c = contentContainer.getChildAt(i);
            if (c == null) continue;

            if (i == titleIdx) {
                styleTitleRow(snap, c, mainTitleTv, theme, hairlinePx, i < count - 1);
            } else if (i == cancelIdx) {
                styleCancelContainer(ctx, snap, c, theme, pressColor, hairlinePx);
            } else if (isThinDivider(ctx, c)) {
                snap.recordStyleOnly(c);
                Drawable divBg = UiDsl.hairlineDividerDrawable(theme);
                c.setTag(TAG_ROW_BG, divBg);
                c.setBackground(divBg);
            } else {
                boolean roundTop = (titleIdx == -1 && i == firstBtnIdx);
                boolean drawDivider = (i < lastBtnIdx);
                styleActionRow(snap, c, theme, roundTop ? rPx : 0f, pressColor, drawDivider, hairlinePx);
            }
        }
    }

    private static void styleTitleRow(
            ViewSnapshot snap, View titleRow, TextView mainTitleTv, UiTheme theme, int hairlinePx, boolean drawDivider) {
        snap.recordStyleOnly(titleRow);
        int pL = titleRow.getPaddingLeft();
        int pT = titleRow.getPaddingTop();
        int pR = titleRow.getPaddingRight();
        int pB = titleRow.getPaddingBottom();

        Drawable bg = new SheetRowDrawable(0f, 0f, Color.TRANSPARENT, drawDivider, theme.dividerColor, hairlinePx);
        titleRow.setTag(TAG_ROW_BG, bg);
        titleRow.setBackground(bg);
        titleRow.setPadding(pL, pT, pR, pB);

        TextView tv = mainTitleTv;
        if (tv == null) {
            View byId = titleRow.findViewById(FALLBACK_MAIN_TITLE_TV);
            if (byId instanceof TextView) tv = (TextView) byId;
        }
        if (tv != null) {
            snap.recordStyleOnly(tv);
            tv.setTextColor(theme.textSecondary);
        }
    }

    private static void styleActionRow(
            ViewSnapshot snap, View row, UiTheme theme, float topRadiusPx,
            int pressColor, boolean drawDivider, int hairlinePx) {
        snap.recordStyleOnly(row);
        int pL = row.getPaddingLeft();
        int pT = row.getPaddingTop();
        int pR = row.getPaddingRight();
        int pB = row.getPaddingBottom();

        if (row instanceof ViewGroup) {
            clearNestedGroupBackgrounds(snap, (ViewGroup) row);
        }

        Drawable bg = new SheetRowDrawable(topRadiusPx, 0f, pressColor, drawDivider, theme.dividerColor, hairlinePx);
        row.setTag(TAG_ROW_BG, bg);
        row.setBackground(bg);
        row.setPadding(pL, pT, pR, pB);

        View titleV = row.findViewById(FALLBACK_BTN_TITLE_TV);
        View subV = row.findViewById(FALLBACK_BTN_SUB_TV);
        if (titleV instanceof TextView) {
            TextView tv = (TextView) titleV;
            snap.recordStyleOnly(tv);
            if (!GlassSupport.isDangerRed(tv.getCurrentTextColor())) {
                tv.setTextColor(theme.textPrimary);
            }
            if (subV instanceof TextView) {
                TextView stv = (TextView) subV;
                snap.recordStyleOnly(stv);
                stv.setTextColor(theme.textSecondary);
            }
            return;
        }

        List<TextView> texts = new ArrayList<>();
        collectTexts(row, texts);
        for (int i = 0; i < texts.size(); i++) {
            TextView tv = texts.get(i);
            snap.recordStyleOnly(tv);
            if (i == 0) {
                if (!GlassSupport.isDangerRed(tv.getCurrentTextColor())) {
                    tv.setTextColor(theme.textPrimary);
                }
            } else {
                tv.setTextColor(theme.textSecondary);
            }
        }
    }

    private static void styleCancelContainer(
            Context ctx, ViewSnapshot snap, View cancelContainer, UiTheme theme, int pressColor, int hairlinePx) {
        snap.recordStyleOnly(cancelContainer);
        cancelContainer.setBackground(null);

        View gapV = cancelContainer.findViewById(FALLBACK_CANCEL_GAP);
        if (gapV == null && cancelContainer instanceof ViewGroup) {
            int maxGapH = UiDsl.dp(ctx, 18f);
            ViewGroup cg = (ViewGroup) cancelContainer;
            for (int i = 0; i < cg.getChildCount(); i++) {
                View c = cg.getChildAt(i);
                if (c == null || c instanceof Button || c instanceof TextView || c instanceof ViewGroup) continue;
                ViewGroup.LayoutParams lp = c.getLayoutParams();
                int h = (lp != null && lp.height > 0) ? lp.height : c.getHeight();
                if (h > 0 && h <= maxGapH) {
                    gapV = c;
                    break;
                }
            }
        }
        if (gapV != null) {
            snap.recordStyleOnly(gapV);
            int gapColor = theme.isNight
                    ? Color.argb(28, 255, 255, 255)
                    : Color.argb(18, 24, 34, 52);
            Drawable gapBg = new ColorDrawable(gapColor);
            gapV.setTag(TAG_GAP_BG, gapBg);
            gapV.setBackground(gapBg);
        }

        View accuseBtn = cancelContainer.findViewById(FALLBACK_ACCUSE_BTN);
        if (accuseBtn instanceof TextView && accuseBtn.getVisibility() == View.VISIBLE) {
            styleSingleCancelButton(snap, (TextView) accuseBtn, theme.textPrimary, pressColor, true, theme.dividerColor, hairlinePx);
        }

        View cancelBtn = resolveCancelButton(cancelContainer);
        if (cancelBtn instanceof TextView) {
            styleSingleCancelButton(snap, (TextView) cancelBtn, theme.textPrimary, pressColor, false, 0, hairlinePx);
        }
    }

    private static void styleSingleCancelButton(
            ViewSnapshot snap, TextView btn, int defaultTextColor, int pressColor,
            boolean drawDivider, int dividerColor, int hairlinePx) {
        snap.recordStyleOnly(btn);
        int pL = btn.getPaddingLeft();
        int pT = btn.getPaddingTop();
        int pR = btn.getPaddingRight();
        int pB = btn.getPaddingBottom();

        Drawable bg = new SheetRowDrawable(0f, 0f, pressColor, drawDivider, dividerColor, hairlinePx);
        btn.setTag(TAG_ROW_BG, bg);
        btn.setBackground(bg);
        btn.setPadding(pL, pT, pR, pB);

        if (!GlassSupport.isDangerRed(btn.getCurrentTextColor())) {
            btn.setTextColor(defaultTextColor);
        }
    }

    private static View resolveCancelButton(View cancelContainer) {
        View byId = cancelContainer.findViewById(FALLBACK_CANCEL_BTN);
        if (byId instanceof Button) return byId;
        if (cancelContainer instanceof ViewGroup) {
            ViewGroup cg = (ViewGroup) cancelContainer;
            for (int i = cg.getChildCount() - 1; i >= 0; i--) {
                View c = cg.getChildAt(i);
                if (c instanceof Button && c.getVisibility() == View.VISIBLE) {
                    return c;
                }
            }
        }
        return null;
    }

    private static boolean isCancelContainer(View child, CharSequence cancelText, boolean isLast) {
        if (child.findViewById(FALLBACK_CANCEL_BTN) != null) return true;
        if (cancelText != null && isLast && child instanceof ViewGroup) {
            ViewGroup cg = (ViewGroup) child;
            for (int i = 0; i < cg.getChildCount(); i++) {
                if (cg.getChildAt(i) instanceof Button) return true;
            }
        }
        return false;
    }

    private static boolean isThinDivider(Context ctx, View v) {
        if (v == null || v instanceof ViewGroup || v instanceof TextView) return false;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        int h = (lp != null && lp.height > 0) ? lp.height : v.getHeight();
        return h > 0 && h <= UiDsl.dp(ctx, 3f);
    }

    private static void clearNestedGroupBackgrounds(ViewSnapshot snap, ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ViewGroup) {
                if (c.getBackground() != null) {
                    snap.recordStyleOnly(c);
                    c.setBackground(null);
                }
                clearNestedGroupBackgrounds(snap, (ViewGroup) c);
            }
        }
    }

    private static void collectTexts(View v, List<TextView> out) {
        if (v instanceof TextView) {
            out.add((TextView) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTexts(vg.getChildAt(i), out);
            }
        }
    }

    private static boolean isUnder(View ancestor, View target) {
        if (!(ancestor instanceof ViewGroup) || target == null) return false;
        ViewGroup ag = (ViewGroup) ancestor;
        for (int i = 0; i < ag.getChildCount(); i++) {
            View c = ag.getChildAt(i);
            if (c == target || isUnder(c, target)) return true;
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private static void configureDialogWindow(Dialog dialog, SheetState st, UiTheme theme) {
        Window window = dialog.getWindow();
        if (window == null) return;
        WindowManager.LayoutParams lp = window.getAttributes();
        if (!st.savedWindowState) {
            st.origDimAmount = lp.dimAmount;
            st.origNavBarColor = window.getNavigationBarColor();
            st.origStatusBarColor = window.getStatusBarColor();
            st.origSysUiFlags = window.getDecorView().getSystemUiVisibility();
            if (Build.VERSION.SDK_INT >= 29) {
                st.origNavContrastEnforced = window.isNavigationBarContrastEnforced();
            }
            st.savedWindowState = true;
        }
        SystemBarsHelper.applyTransparentDialogWindow(dialog, theme.isNight);
    }

    @SuppressWarnings("deprecation")
    private static void restoreSheetState(Dialog dialog, SheetState st) {
        if (st.snapshot != null) {
            st.snapshot.restoreAll();
            st.snapshot = null;
        }
        if (st.savedWindowState && dialog.getWindow() != null) {
            try {
                Window window = dialog.getWindow();
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.dimAmount = st.origDimAmount;
                window.setAttributes(lp);
                window.setNavigationBarColor(st.origNavBarColor);
                window.setStatusBarColor(st.origStatusBarColor);
                if (Build.VERSION.SDK_INT >= 29) {
                    window.setNavigationBarContrastEnforced(st.origNavContrastEnforced);
                }
                window.getDecorView().setSystemUiVisibility(st.origSysUiFlags);
            } catch (Throwable ignored) {}
        }
        st.decorated = false;
        st.savedWindowState = false;
        st.appliedThemeVersion = -1;
    }

    @SuppressWarnings("unchecked")
    private static <T> T getFieldOrNull(Object target, String name, Class<T> type) {
        for (Class<?> cur = target.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                Object val = f.get(target);
                return type.isInstance(val) ? (T) val : null;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static boolean isNightSafe() {
        try {
            return ThemeHelper.isNightMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class SheetRowDrawable extends Drawable {
        private final float[] mRadii;
        private final float mHairlinePx;
        private final Paint mPressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mDividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRectF = new RectF();
        private final boolean mDrawDivider;
        private final int mDividerMidColor;
        private boolean mPressed = false;
        private int mLastWidth = -1;

        SheetRowDrawable(float rTop, float rBot, int pressColor, boolean drawDivider, int dividerColor, float hairlinePx) {
            this.mRadii = new float[]{rTop, rTop, rTop, rTop, rBot, rBot, rBot, rBot};
            this.mDrawDivider = drawDivider;
            this.mDividerMidColor = dividerColor;
            this.mHairlinePx = Math.max(1f, hairlinePx);
            mPressPaint.setStyle(Paint.Style.FILL);
            mPressPaint.setColor(pressColor);
            mDividerPaint.setStyle(Paint.Style.FILL);
        }

        @Override public boolean isStateful() { return true; }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean pressed = false;
            if (state != null) {
                for (int s : state) {
                    if (s == android.R.attr.state_pressed) {
                        pressed = true;
                        break;
                    }
                }
            }
            if (mPressed != pressed) {
                mPressed = pressed;
                invalidateSelf();
                return true;
            }
            return false;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            mPath.reset();
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                mRectF.set(bounds);
                mPath.addRoundRect(mRectF, mRadii, Path.Direction.CW);
                if (mDrawDivider && mLastWidth != bounds.width()) {
                    mLastWidth = bounds.width();
                    int mid = mDividerMidColor;
                    int edge = mid & 0x00FFFFFF;
                    mDividerPaint.setShader(new LinearGradient(
                            bounds.left, 0f, bounds.right, 0f,
                            new int[]{edge, mid, mid, edge},
                            new float[]{0f, 0.08f, 0.92f, 1f},
                            Shader.TileMode.CLAMP));
                }
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            if (mPressed && mPressPaint.getColor() != Color.TRANSPARENT) {
                canvas.drawPath(mPath, mPressPaint);
            }
            if (mDrawDivider) {
                canvas.drawRect(b.left, b.bottom - mHairlinePx, b.right, b.bottom, mDividerPaint);
            }
        }

        @Override public void setAlpha(int alpha) { mPressPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { mPressPaint.setColorFilter(colorFilter); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}