package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.ScreenGlassSheetDrawable;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 短信/一键登录多 QQ 号选择弹窗 (widget/cu) 液态玻璃适配器。
 * 保持 SelectAccountView 与 QUIButton 原生 OnTouchListener 不动，确保拖拽与列表滚动互斥正常工作。
 */
public final class SelectAccountDialogStyler {

    private static final String TAG = "SelectAccDlg";

    private static final int FALLBACK_CLOSE_BTN = 0x7f0a5bd9;
    private static final int FALLBACK_TITLE_TV = 0x7f0a0ae9;
    private static final int FALLBACK_MSG_TV = 0x7f0a0ae6;
    private static final int FALLBACK_TIP_TV = 0x7f0a1815;
    private static final int FALLBACK_ROW_LOGIN_BTN = 0x7f0a419c;

    private static final int TAG_LAYOUT_GUARD = 0x5A5A6001;
    private static final int TAG_ROW_GUARD = 0x5A5A6002;
    private static final int TAG_ROW_BG = 0x5A5A6003;
    private static final int TAG_ROW_STATE = 0x5A5A6004;
    private static final int TAG_BTN_BG = 0x5A5A6005;

    private SelectAccountDialogStyler() {}

    public static void onDialogCreated(Object dialogObj) {
        if (!(dialogObj instanceof Dialog) || !CustomUiModule.isLoginUiActive()) return;
        final Dialog dialog = (Dialog) dialogObj;
        try {
            Context ctx = dialog.getContext();
            if (ctx == null) return;
            UiTheme theme = ThemeManager.loadActiveTheme(ctx);

            Window window = dialog.getWindow();
            if (window != null) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            }
            SystemBarsHelper.applyTransparentDialogWindow(dialog, theme.isNight);

            View floatingView = DialogHeaderStyler.findFloatingView(dialog);
            ViewGroup contentRoot = findContentRoot(dialog, floatingView);
            if (contentRoot == null) return;

            View bounceScroll = LoginViewFinder.findViewByTypeSuffix(contentRoot, "BounceScrollView");
            View recyclerView = LoginViewFinder.findViewByTypeSuffix(contentRoot, "RecyclerView");

            ViewGroup panelContainer = resolvePanelContainer(floatingView, contentRoot);
            ViewGroup headerContainer = (panelContainer != null)
                    ? findHeaderContainer(panelContainer, contentRoot)
                    : null;

            if (floatingView instanceof ViewGroup) {
                softenFloatingDimMask((ViewGroup) floatingView, panelContainer, theme);
            }

            if (panelContainer != null) {
                clearIntermediateBackgrounds(panelContainer, contentRoot);
                panelContainer.setBackground(new ScreenGlassSheetDrawable(ctx, panelContainer, theme, "login", 24f));
                DialogHeaderStyler.attachLiveRefractionTracker(panelContainer);
                installSheetPositionGuard(ctx, floatingView, panelContainer);
                panelContainer.post(panelContainer::invalidate);
                panelContainer.postDelayed(() -> ensureSheetBottomAligned(ctx, floatingView, panelContainer), 380L);
            }

            View listAnchor = (bounceScroll != null) ? bounceScroll : recyclerView;
            TextView titleTv = resolveTitleTv(contentRoot, listAnchor);
            TextView msgTv = resolveMsgTv(contentRoot, titleTv, listAnchor);
            TextView tipTv = resolveTipTv(contentRoot, listAnchor);

            String headerTitle = LoginViewFinder.extractTextAnyVisibility(titleTv);
            if (headerTitle.isEmpty()) headerTitle = "选择要登录的账号";

            if (titleTv != null) {
                ViewParent tp = titleTv.getParent();
                if (tp instanceof ViewGroup && tp != contentRoot
                        && (msgTv == null || msgTv.getParent() != tp)
                        && !isAncestor(tp, listAnchor)) {
                    ((View) tp).setVisibility(View.GONE);
                } else {
                    titleTv.setVisibility(View.GONE);
                }
            }

            if (headerContainer != null) {
                clearHeaderChildBackgrounds(headerContainer);
                DialogHeaderStyler.decorateHeader(ctx, headerContainer, theme, headerTitle, null);
            }

            contentRoot.setBackground(null);
            int navH = UiDsl.getNavigationBarHeight(ctx);
            int padH = UiDsl.dp(ctx, 16f);
            contentRoot.setPadding(padH, UiDsl.dp(ctx, 10f), padH, navH + UiDsl.dp(ctx, 20f));

            if (msgTv != null && msgTv.getVisibility() == View.VISIBLE) {
                msgTv.setTextColor(theme.textSecondary);
            }

            if (listAnchor != null) {
                clearIntermediateBackgrounds(contentRoot, listAnchor);
                listAnchor.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
                try {
                    listAnchor.setClipToOutline(true);
                } catch (Throwable ignored) {}
            }

            if (recyclerView instanceof ViewGroup) {
                recyclerView.setBackgroundColor(Color.TRANSPARENT);
                attachRowThemeSync(ctx, (ViewGroup) recyclerView, theme);
            }

            if (tipTv != null && tipTv.getVisibility() == View.VISIBLE) {
                styleUnbindTipText(tipTv, theme);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "美化多账号选择弹窗异常，保留原版: " + t.getMessage());
        }
    }

    private static ViewGroup findContentRoot(Dialog dialog, View floatingView) {
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (LinearLayout.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(dialog);
                        if (val instanceof ViewGroup
                                && LoginViewFinder.findViewByTypeSuffix((View) val, "RecyclerView") != null) {
                            return (ViewGroup) val;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (floatingView != null) {
            View rv = LoginViewFinder.findViewByTypeSuffix(floatingView, "RecyclerView");
            ViewParent p = (rv != null) ? rv.getParent() : null;
            while (p instanceof ViewGroup && p != floatingView) {
                if (p instanceof LinearLayout) return (ViewGroup) p;
                p = p.getParent();
            }
        }
        return null;
    }

    /**
     * 定位 QUSHalfScreenFloatingView 的直接子面板容器（cu.onCreate 里挂了 smoothCorner 背景的 LinearLayout）。
     */
    private static ViewGroup resolvePanelContainer(View floatingView, ViewGroup contentRoot) {
        if (!(floatingView instanceof ViewGroup) || contentRoot == null) return null;
        View cur = contentRoot;
        while (cur.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) cur.getParent();
            if (parent == floatingView) {
                return (cur instanceof ViewGroup) ? (ViewGroup) cur : null;
            }
            cur = parent;
        }
        return null;
    }

    /**
     * 在真实 panelContainer 下查找与 contentRoot 并列的顶栏容器（FrameLayout [0,0,W,81]）。
     */
    private static ViewGroup findHeaderContainer(ViewGroup panelContainer, ViewGroup contentRoot) {
        ViewGroup fallback = null;
        for (int i = 0; i < panelContainer.getChildCount(); i++) {
            View child = panelContainer.getChildAt(i);
            if (!(child instanceof ViewGroup) || child == contentRoot) continue;
            ViewGroup cg = (ViewGroup) child;
            if (isAncestor(cg, contentRoot)) continue;
            if (cg.findViewById(FALLBACK_CLOSE_BTN) != null) {
                return cg;
            }
            if (fallback == null && findFirstClickableImage(cg) != null) {
                fallback = cg;
            }
        }
        return fallback;
    }

    private static void clearHeaderChildBackgrounds(ViewGroup headerContainer) {
        headerContainer.setBackground(null);
        for (int i = 0; i < headerContainer.getChildCount(); i++) {
            View c = headerContainer.getChildAt(i);
            if (c instanceof ViewGroup) {
                c.setBackground(null);
            }
        }
    }

    private static void softenFloatingDimMask(ViewGroup floatingView, ViewGroup panelContainer, UiTheme theme) {
        for (int i = 0; i < floatingView.getChildCount(); i++) {
            View c = floatingView.getChildAt(i);
            if (c == null || c == panelContainer) continue;
            Drawable bg = c.getBackground();
            if (bg instanceof ColorDrawable) {
                int color = ((ColorDrawable) bg).getColor();
                if ((color & 0x00FFFFFF) == 0 && Color.alpha(color) > 64) {
                    c.setBackgroundColor(Color.argb(theme.isNight ? 56 : 36, 0, 0, 0));
                }
            }
        }
    }

    private static void clearIntermediateBackgrounds(ViewGroup ancestor, View target) {
        if (!isAncestor(ancestor, target)) return;
        ViewParent p = target.getParent();
        while (p instanceof View && p != ancestor) {
            ((View) p).setBackground(null);
            p = p.getParent();
        }
    }
    
    private static TextView resolveTitleTv(ViewGroup contentRoot, View listAnchor) {
        View byId = contentRoot.findViewById(FALLBACK_TITLE_TV);
        if (byId instanceof TextView) return (TextView) byId;
        List<TextView> beforeList = new ArrayList<>();
        collectTextsBeforeOrAfter(contentRoot, listAnchor, false, new boolean[]{false}, beforeList);
        return beforeList.isEmpty() ? null : beforeList.get(0);
    }

    private static TextView resolveMsgTv(ViewGroup contentRoot, TextView titleTv, View listAnchor) {
        View byId = contentRoot.findViewById(FALLBACK_MSG_TV);
        if (byId instanceof TextView) return (TextView) byId;
        List<TextView> beforeList = new ArrayList<>();
        collectTextsBeforeOrAfter(contentRoot, listAnchor, false, new boolean[]{false}, beforeList);
        for (TextView tv : beforeList) {
            if (tv != titleTv) return tv;
        }
        return null;
    }

    private static TextView resolveTipTv(ViewGroup contentRoot, View listAnchor) {
        View byId = contentRoot.findViewById(FALLBACK_TIP_TV);
        if (byId instanceof TextView) return (TextView) byId;
        List<TextView> afterList = new ArrayList<>();
        collectTextsBeforeOrAfter(contentRoot, listAnchor, true, new boolean[]{false}, afterList);
        return afterList.isEmpty() ? null : afterList.get(0);
    }

    private static void collectTextsBeforeOrAfter(
            View v, View anchor, boolean wantAfter, boolean[] passed, List<TextView> out) {
        if (v == null) return;
        if (v == anchor) {
            passed[0] = true;
            return;
        }
        if (v instanceof TextView && !(v instanceof Button)) {
            if (wantAfter == passed[0]) out.add((TextView) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTextsBeforeOrAfter(vg.getChildAt(i), anchor, wantAfter, passed, out);
            }
        }
    }

    private static void styleUnbindTipText(TextView tv, UiTheme theme) {
        CharSequence cur = tv.getText();
        if (cur instanceof Spanned) {
            Spanned sp = (Spanned) cur;
            ClickableSpan[] clicks = sp.getSpans(0, sp.length(), ClickableSpan.class);
            ForegroundColorSpan[] fgs = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
            if ((clicks != null && clicks.length > 0) || (fgs != null && fgs.length > 0)) {
                SpannableStringBuilder ssb = new SpannableStringBuilder(sp);
                if (fgs != null) {
                    for (ForegroundColorSpan f : fgs) ssb.removeSpan(f);
                }
                if (clicks != null) {
                    final int accent = theme.accentTextColor;
                    for (final ClickableSpan cs : clicks) {
                        int s = ssb.getSpanStart(cs);
                        int e = ssb.getSpanEnd(cs);
                        int flags = ssb.getSpanFlags(cs);
                        if (s < 0 || e <= s) continue;
                        ssb.removeSpan(cs);
                        ssb.setSpan(new ClickableSpan() {
                            @Override
                            public void onClick(View widget) {
                                cs.onClick(widget);
                            }

                            @Override
                            public void updateDrawState(TextPaint ds) {
                                ds.setColor(accent);
                                ds.setUnderlineText(false);
                            }
                        }, s, e, flags);
                    }
                }
                tv.setTextColor(theme.textSecondary);
                tv.setLinkTextColor(theme.accentTextColor);
                tv.setHighlightColor(Color.TRANSPARENT);
                tv.setText(ssb, TextView.BufferType.SPANNABLE);
                return;
            }
        }
        tv.setTextColor(tv.hasOnClickListeners() ? theme.accentTextColor : theme.textSecondary);
    }

    private static void attachRowThemeSync(final Context ctx, final ViewGroup rv, final UiTheme theme) {
        for (int i = 0; i < rv.getChildCount(); i++) {
            installRowGuard(ctx, rv, rv.getChildAt(i), theme);
        }
        rv.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                installRowGuard(ctx, rv, child, theme);
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        });
    }

    private static void installRowGuard(
            final Context ctx, final ViewGroup rv, final View row, final UiTheme theme) {
        if (!(row instanceof ViewGroup)) return;
        styleAccountRow(ctx, rv, row, theme, true);

        if (Boolean.TRUE.equals(row.getTag(TAG_ROW_GUARD))) return;
        row.setTag(TAG_ROW_GUARD, Boolean.TRUE);

        final ViewTreeObserver vto = row.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            styleAccountRow(ctx, rv, row, theme, false);
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                styleAccountRow(ctx, rv, v, theme, true);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                v.setTag(TAG_ROW_GUARD, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private static void styleAccountRow(
            Context ctx, ViewGroup rv, View row, UiTheme theme, boolean force) {
        if (!(row instanceof ViewGroup)) return;
        ViewGroup rowGroup = (ViewGroup) row;

        int pos = getChildAdapterPosition(rv, row);
        if (pos < 0) pos = rv.indexOfChild(row);
        int count = getAdapterItemCount(rv);
        if (count <= 0) count = Math.max(1, rv.getChildCount());
        int stateKey = (pos << 16) ^ count;

        Object expectedBg = row.getTag(TAG_ROW_BG);
        Object lastState = row.getTag(TAG_ROW_STATE);
        if (force || row.getBackground() != expectedBg
                || !(lastState instanceof Integer) || ((Integer) lastState) != stateKey) {
            boolean isFirst = (pos == 0);
            boolean isLast = (pos >= count - 1);
            Drawable rowBg = new SelectRowDrawable(ctx, theme, isFirst, isLast);
            row.setTag(TAG_ROW_BG, rowBg);
            row.setTag(TAG_ROW_STATE, stateKey);
            row.setBackground(rowBg);
        }

        hideThinNativeDividers(ctx, rowGroup);
        normalizeAvatarViews(rowGroup);

        List<TextView> texts = new ArrayList<>();
        collectRowTexts(rowGroup, texts);
        for (int i = 0; i < texts.size(); i++) {
            TextView tv = texts.get(i);
            int targetColor = (i == 0) ? theme.textPrimary : theme.textSecondary;
            if (tv.getCurrentTextColor() != targetColor) {
                tv.setTextColor(targetColor);
            }
        }

        Button loginBtn = findRowLoginButton(rowGroup);
        if (loginBtn != null && loginBtn.getVisibility() == View.VISIBLE) {
            Object expectedBtnBg = loginBtn.getTag(TAG_BTN_BG);
            if (force || loginBtn.getBackground() != expectedBtnBg) {
                Drawable btnBg = buildPrimaryGlassPillDrawable(ctx, theme);
                loginBtn.setTag(TAG_BTN_BG, btnBg);
                loginBtn.setBackground(btnBg);
            }
            if (loginBtn.getCurrentTextColor() != theme.primaryIconColor) {
                loginBtn.setTextColor(theme.primaryIconColor);
            }
        }
    }

    private static Drawable buildPrimaryGlassPillDrawable(Context ctx, UiTheme theme) {
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{theme.primaryStartColor, theme.primaryEndColor});
        normal.setCornerRadius(UiDsl.dp(ctx, 999f));
        normal.setStroke(Math.max(1, UiDsl.dp(ctx, 1f)), theme.primaryStrokeColor);

        GradientDrawable pressed = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{boostAlpha(theme.primaryStartColor, 1.25f), boostAlpha(theme.primaryEndColor, 1.25f)});
        pressed.setCornerRadius(UiDsl.dp(ctx, 999f));
        pressed.setStroke(Math.max(1, UiDsl.dp(ctx, 1f)), theme.primaryStrokeColor);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[0], normal);
        return sld;
    }

    private static int boostAlpha(int color, float factor) {
        int a = Math.min(255, Math.round(Color.alpha(color) * factor));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static Button findRowLoginButton(ViewGroup vg) {
        View byId = vg.findViewById(FALLBACK_ROW_LOGIN_BTN);
        if (byId instanceof Button) return (Button) byId;
        View byType = LoginViewFinder.findViewByTypeSuffix(vg, "QUIButton");
        return (byType instanceof Button) ? (Button) byType : null;
    }

    private static void collectRowTexts(ViewGroup vg, List<TextView> out) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof Button || c.getClass().getName().endsWith("QUIButton")) continue;
            if (c instanceof TextView) {
                out.add((TextView) c);
            } else if (c instanceof ViewGroup && !c.getClass().getName().endsWith("QQProAvatarView")) {
                collectRowTexts((ViewGroup) c, out);
            }
        }
    }

    private static void hideThinNativeDividers(Context ctx, ViewGroup vg) {
        int maxDivH = UiDsl.dp(ctx, 2.5f);
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null || c instanceof ViewGroup || c instanceof TextView || c instanceof ImageView) continue;
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            int h = (lp != null && lp.height > 0) ? lp.height : c.getHeight();
            if (h > 0 && h <= maxDivH && c.getVisibility() == View.VISIBLE) {
                c.setVisibility(View.GONE);
            }
        }
    }

    private static void normalizeAvatarViews(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c.getClass().getName().endsWith("QQProAvatarView")) {
                try {
                    c.getClass().getMethod("setDrawAreaMode", int.class).invoke(c, 0);
                } catch (Throwable ignored) {}
                try {
                    c.getClass().getMethod("setEnableFrame", int.class, int.class).invoke(c, 0, 0);
                } catch (Throwable ignored) {}
            } else if (c instanceof ViewGroup) {
                normalizeAvatarViews((ViewGroup) c);
            }
        }
    }

    private static int getChildAdapterPosition(ViewGroup rv, View child) {
        try {
            Method m = rv.getClass().getMethod("getChildAdapterPosition", View.class);
            Object res = m.invoke(rv, child);
            if (res instanceof Integer) return (Integer) res;
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int getAdapterItemCount(ViewGroup rv) {
        try {
            Object adapter = rv.getClass().getMethod("getAdapter").invoke(rv);
            if (adapter != null) {
                Object res = adapter.getClass().getMethod("getItemCount").invoke(adapter);
                if (res instanceof Integer) return (Integer) res;
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static void installSheetPositionGuard(final Context ctx, final View floatingView, final ViewGroup sheetPanel) {
        if (floatingView == null || sheetPanel == null) return;
        if (Boolean.TRUE.equals(floatingView.getTag(TAG_LAYOUT_GUARD))) return;
        floatingView.setTag(TAG_LAYOUT_GUARD, Boolean.TRUE);

        final WeakReference<View> floatRef = new WeakReference<>(floatingView);
        final WeakReference<ViewGroup> panelRef = new WeakReference<>(sheetPanel);
        final View.OnLayoutChangeListener listener = (v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                View fv = floatRef.get();
                ViewGroup sp = panelRef.get();
                if (fv != null && sp != null) {
                    fv.post(() -> {
                        try {
                            fv.getClass().getMethod("G").invoke(fv);
                        } catch (Throwable ignored) {}
                        fv.post(() -> ensureSheetBottomAligned(ctx, fv, sp));
                    });
                }
            }
        };
        floatingView.addOnLayoutChangeListener(listener);
        floatingView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeOnLayoutChangeListener(listener);
                v.setTag(TAG_LAYOUT_GUARD, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private static void ensureSheetBottomAligned(Context ctx, View floatingView, ViewGroup sheetPanel) {
        if (floatingView == null || sheetPanel == null || !sheetPanel.isAttachedToWindow()) return;
        int floatH = floatingView.getHeight();
        int panelH = sheetPanel.getHeight();
        if (floatH <= 0 || panelH <= 0 || panelH >= floatH) return;

        float currentBottom = sheetPanel.getY() + panelH;
        if (currentBottom < floatH - UiDsl.dp(ctx, 6f)) {
            sheetPanel.setY(floatH - panelH);
            sheetPanel.invalidate();
        }
    }

    private static ImageView findFirstClickableImage(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ImageView && c.hasOnClickListeners()) return (ImageView) c;
            if (c instanceof ViewGroup) {
                ImageView hit = findFirstClickableImage((ViewGroup) c);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static boolean isAncestor(ViewParent candidate, View target) {
        if (candidate == null || target == null) return false;
        ViewParent p = target.getParent();
        while (p != null) {
            if (p == candidate) return true;
            p = p.getParent();
        }
        return false;
    }

    private static final class SelectRowDrawable extends Drawable {
        private final boolean mDrawDivider;
        private final float mHairlinePx;
        private final float mInsetPx;
        private final float[] mRadii;
        private final Paint mPressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mDividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path mPath = new android.graphics.Path();
        private final android.graphics.RectF mRectF = new android.graphics.RectF();
        private final boolean mIsNight;
        private boolean mPressed = false;
        private int mLastWidth = -1;

        SelectRowDrawable(Context ctx, UiTheme theme, boolean roundTop, boolean roundBottom) {
            this.mDrawDivider = !roundBottom;
            this.mHairlinePx = UiDsl.hairlinePx(ctx);
            this.mInsetPx = UiDsl.dp(ctx, 16f);
            this.mIsNight = theme.isNight;
            float r = UiDsl.dp(ctx, 16f);
            float rt = roundTop ? r : 0f;
            float rb = roundBottom ? r : 0f;
            this.mRadii = new float[]{rt, rt, rt, rt, rb, rb, rb, rb};
            mPressPaint.setStyle(Paint.Style.FILL);
            mPressPaint.setColor(theme.isNight ? Color.argb(30, 255, 255, 255) : Color.argb(22, 0, 0, 0));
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
                mPath.addRoundRect(mRectF, mRadii, android.graphics.Path.Direction.CW);
                if (mDrawDivider && mLastWidth != bounds.width()) {
                    mLastWidth = bounds.width();
                    int edge = mIsNight ? 0x00FFFFFF : 0x00182234;
                    int mid = mIsNight ? Color.argb(56, 255, 255, 255) : Color.argb(38, 24, 34, 52);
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
            if (mPressed) {
                canvas.drawPath(mPath, mPressPaint);
            }
            if (mDrawDivider) {
                canvas.drawRect(b.left + mInsetPx, b.bottom - mHairlinePx, b.right - mInsetPx, b.bottom, mDividerPaint);
            }
        }

        @Override public void setAlpha(int alpha) { mPressPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { mPressPaint.setColorFilter(colorFilter); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}