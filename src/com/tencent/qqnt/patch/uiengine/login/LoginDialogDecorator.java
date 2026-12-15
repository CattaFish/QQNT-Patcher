package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.ScreenGlassSheetDrawable;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 登录半屏弹窗 (LoginHalfScreenDialog / 帮助弹窗 f) 液态玻璃视觉重构器：
 * - 实时开关判定，关闭即零干涉原版
 * - 透明沉浸系统导航栏，消除原版底部黑边
 * - 顶部拖拽指示条 + 居中标题 + 圆形微透关闭按钮 + 无色极细发丝线
 * - 将 LoginFormItemRelativeLayout 列表项重构为统一通透玻璃分组卡片，100% 保留原点击逻辑
 */
public final class LoginDialogDecorator {

    private static final String TAG = "LoginDlgDeco";
    private static final int ID_CLOSE_BTN = 0x7f0a5bd9;
    private static final int ID_ITEM_ICON = 0x7f0a0681;
    private static final int ID_ITEM_TEXT = 0x7f0a5bdb;
    private static final String TAG_DECORATED = "zzz_glass_half_dialog";

    private LoginDialogDecorator() {}

    public static void onDialogCreated(Object dialogObj) {
        if (!(dialogObj instanceof Dialog) || !CustomUiModule.isLoginUiActive()) return;
        final Dialog dialog = (Dialog) dialogObj;
        try {
            final Context ctx = dialog.getContext();
            if (ctx == null) return;
            final UiTheme theme = ThemeManager.loadActiveTheme(ctx);

            applyTransparentDialogWindow(dialog, theme);

            final View floatingView = findFloatingView(dialog);
            final View headerView = findHeaderView(dialog);
            final ViewGroup panelContainer = resolvePanelContainer(headerView);

            if (panelContainer != null) {
                panelContainer.setBackground(new ScreenGlassSheetDrawable(ctx, panelContainer, theme, "login", 24f));
                attachLiveRefractionTracker(panelContainer);
            }

            boolean isHelpDialog = dialog.getClass().getName().endsWith(".dialog.f");
            if (headerView != null) {
                decorateHeader(ctx, headerView, theme, isHelpDialog ? "帮助" : "");
            }

            final View searchRoot = (panelContainer != null) ? panelContainer : floatingView;
            if (searchRoot != null) {
                decorateContentItems(ctx, searchRoot, theme);
                searchRoot.post(() -> {
                    try {
                        decorateContentItems(ctx, searchRoot, theme);
                        if (panelContainer != null) panelContainer.invalidate();
                    } catch (Throwable ignored) {}
                });
            }
        } catch (Throwable t) {
            PLog.w(TAG, "美化半屏弹窗异常，保留原版: " + t.getMessage());
        }
    }

    private static void attachLiveRefractionTracker(final View target) {
        final int[] loc = new int[2];
        final int[] lastXY = new int[]{ Integer.MIN_VALUE, Integer.MIN_VALUE };
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            target.getLocationOnScreen(loc);
            if (loc[0] != lastXY[0] || loc[1] != lastXY[1]) {
                lastXY[0] = loc[0];
                lastXY[1] = loc[1];
                target.invalidate();
            }
            return true;
        };
        target.getViewTreeObserver().addOnPreDrawListener(preDraw);
        target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static void applyTransparentDialogWindow(Dialog dialog, UiTheme theme) {
        Window window = dialog.getWindow();
        if (window == null) return;
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setDimAmount(theme.isNight ? 0.30f : 0.22f);
            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(false);
                window.setStatusBarContrastEnforced(false);
            }
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!theme.isNight) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        } catch (Throwable ignored) {}
    }

    private static void decorateHeader(Context ctx, View headerView, UiTheme theme, String title) {
        headerView.setBackground(null);

        View closeBtn = headerView.findViewById(ID_CLOSE_BTN);
        if (closeBtn == null && headerView instanceof ViewGroup) {
            closeBtn = LoginViewFinder.findFirstChildOfType((ViewGroup) headerView, ImageView.class);
        }
        if (closeBtn != null) {
            int btnSize = UiDsl.dp(ctx, 30f);
            ViewGroup.LayoutParams clp = closeBtn.getLayoutParams();
            if (clp != null) {
                clp.width = btnSize;
                clp.height = btnSize;
                closeBtn.setLayoutParams(clp);
            }
            closeBtn.setPadding(0, 0, 0, 0);
            closeBtn.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 999f, theme.glassEdgeColor, 0.9f));
            if (closeBtn instanceof ImageView) {
                ImageView iv = (ImageView) closeBtn;
                iv.clearColorFilter();
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageDrawable(new CloseIconDrawable(theme.textPrimary));
            }
            PressMotion.attach(closeBtn, PressMotion.SCALE_BOTTOM_BTN);
        }

        if (!(headerView instanceof ViewGroup)) return;
        ViewGroup hg = (ViewGroup) headerView;
        if (TAG_DECORATED.equals(hg.getTag())) return;
        hg.setTag(TAG_DECORATED);

        View handle = new View(ctx);
        int handleColor = theme.isNight ? Color.argb(92, 255, 255, 255) : Color.argb(56, 24, 34, 52);
        handle.setBackground(UiDsl.roundedRect(ctx, handleColor, 999f, 0, 0f));

        TextView titleTv = null;
        if (title != null && !title.isEmpty()) {
            titleTv = new TextView(ctx);
            titleTv.setText(title);
            titleTv.setTextSize(16.5f);
            titleTv.setLetterSpacing(0.05f);
            titleTv.getPaint().setFakeBoldText(true);
            titleTv.setTextColor(theme.textPrimary);
            titleTv.setGravity(Gravity.CENTER);
        }

        View hairline = new View(ctx);
        hairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        if (hg instanceof RelativeLayout) {
            RelativeLayout.LayoutParams hLp = new RelativeLayout.LayoutParams(UiDsl.dp(ctx, 36f), UiDsl.dp(ctx, 3.5f));
            hLp.addRule(RelativeLayout.CENTER_HORIZONTAL);
            hLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            hLp.topMargin = UiDsl.dp(ctx, 8f);
            hg.addView(handle, hLp);

            if (titleTv != null) {
                RelativeLayout.LayoutParams tLp = new RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tLp.addRule(RelativeLayout.CENTER_HORIZONTAL);
                tLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                tLp.bottomMargin = UiDsl.dp(ctx, 11f);
                hg.addView(titleTv, tLp);
            }

            RelativeLayout.LayoutParams lLp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx));
            lLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            lLp.leftMargin = UiDsl.dp(ctx, 20f);
            lLp.rightMargin = UiDsl.dp(ctx, 20f);
            hg.addView(hairline, lLp);
        } else if (hg instanceof FrameLayout) {
            FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(UiDsl.dp(ctx, 36f), UiDsl.dp(ctx, 3.5f));
            hLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            hLp.topMargin = UiDsl.dp(ctx, 8f);
            hg.addView(handle, hLp);

            if (titleTv != null) {
                FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                tLp.bottomMargin = UiDsl.dp(ctx, 11f);
                hg.addView(titleTv, tLp);
            }

            FrameLayout.LayoutParams lLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx));
            lLp.gravity = Gravity.BOTTOM;
            lLp.leftMargin = UiDsl.dp(ctx, 20f);
            lLp.rightMargin = UiDsl.dp(ctx, 20f);
            hg.addView(hairline, lLp);
        }
    }

    private static void decorateContentItems(Context ctx, View root, UiTheme theme) {
        List<ViewGroup> formItems = new ArrayList<>();
        collectFormItems(root, formItems);
        if (formItems.isEmpty()) return;

        ViewParent parent = formItems.get(0).getParent();
        if (!(parent instanceof LinearLayout)) return;
        LinearLayout listParent = (LinearLayout) parent;
        if (TAG_DECORATED.equals(listParent.getTag())) return;
        listParent.setTag(TAG_DECORATED);

        int navH = UiDsl.getNavigationBarHeight(ctx);
        int padH = UiDsl.dp(ctx, 16f);
        listParent.setPadding(padH, UiDsl.dp(ctx, 14f), padH, navH + UiDsl.dp(ctx, 20f));
        listParent.setBackground(null);

        LinearLayout groupCard = new LinearLayout(ctx);
        groupCard.setOrientation(LinearLayout.VERTICAL);
        groupCard.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));

        int total = formItems.size();
        for (int i = 0; i < total; i++) {
            ViewGroup item = formItems.get(i);
            if (item.getParent() instanceof ViewGroup) {
                ((ViewGroup) item.getParent()).removeView(item);
            }
            disableFormItemNativeDivider(item);
            item.setBackground(buildRowPressDrawable(ctx, theme, i == 0, i == total - 1));
            tintFormItemChildren(ctx, item, theme);

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 56f));
            groupCard.addView(item, itemLp);

            if (i < total - 1) {
                View sep = new View(ctx);
                sep.setBackground(UiDsl.hairlineDividerDrawable(theme));
                LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx));
                sepLp.leftMargin = UiDsl.dp(ctx, 16f);
                sepLp.rightMargin = UiDsl.dp(ctx, 16f);
                groupCard.addView(sep, sepLp);
            }
        }

        listParent.addView(groupCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void collectFormItems(View v, List<ViewGroup> out) {
        if (v == null) return;
        if (v instanceof ViewGroup && v.getClass().getName().endsWith("LoginFormItemRelativeLayout")) {
            out.add((ViewGroup) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectFormItems(vg.getChildAt(i), out);
            }
        }
    }

    private static void disableFormItemNativeDivider(ViewGroup item) {
        try {
            Field f = item.getClass().getDeclaredField("f");
            if (f.getType() == int.class) {
                f.setAccessible(true);
                f.setInt(item, 0);
            }
        } catch (Throwable ignored) {}
    }

    private static Drawable buildRowPressDrawable(Context ctx, UiTheme theme, boolean roundTop, boolean roundBottom) {
        float r = UiDsl.dp(ctx, 16f);
        float rt = roundTop ? r : 0f;
        float rb = roundBottom ? r : 0f;

        GradientDrawable pressed = new GradientDrawable();
        pressed.setShape(GradientDrawable.RECTANGLE);
        pressed.setColor(theme.isNight ? Color.argb(30, 255, 255, 255) : Color.argb(22, 0, 0, 0));
        pressed.setCornerRadii(new float[]{ rt, rt, rt, rt, rb, rb, rb, rb });

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.TRANSPARENT);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{ android.R.attr.state_pressed }, pressed);
        sld.addState(new int[0], normal);
        return sld;
    }

    private static void tintFormItemChildren(Context ctx, ViewGroup item, UiTheme theme) {
        View iconV = item.findViewById(ID_ITEM_ICON);
        View textV = item.findViewById(ID_ITEM_TEXT);
        int iconRingColor = theme.isNight ? Color.argb(34, 255, 255, 255) : Color.argb(20, 24, 34, 52);

        if (iconV instanceof ImageView) {
            ImageView iv = (ImageView) iconV;
            iv.setColorFilter(theme.textPrimary);
            if (iv.getPaddingLeft() == 0 && iv.getPaddingTop() == 0) {
                int p = UiDsl.dp(ctx, 6f);
                iv.setPadding(p, p, p, p);
            }
            iv.setBackground(UiDsl.roundedRect(ctx, iconRingColor, 999f, 0, 0f));
        }
        if (textV instanceof TextView) {
            ((TextView) textV).setTextColor(theme.textPrimary);
        }

        for (int i = 0; i < item.getChildCount(); i++) {
            View c = item.getChildAt(i);
            if (c == iconV || c == textV) continue;
            if (c instanceof ImageView) {
                ((ImageView) c).setColorFilter(theme.textSecondary);
                c.setAlpha(0.75f);
            } else if (c instanceof TextView) {
                ((TextView) c).setTextColor(theme.textSecondary);
            } else if (c instanceof ViewGroup) {
                tintRecursive((ViewGroup) c, iconV, textV, theme);
            }
        }
    }

    private static void tintRecursive(ViewGroup vg, View skipIcon, View skipText, UiTheme theme) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == skipIcon || c == skipText) continue;
            if (c instanceof ImageView) {
                ((ImageView) c).setColorFilter(theme.textSecondary);
            } else if (c instanceof TextView) {
                ((TextView) c).setTextColor(theme.textPrimary);
            } else if (c instanceof ViewGroup) {
                tintRecursive((ViewGroup) c, skipIcon, skipText, theme);
            }
        }
    }

    private static View findFloatingView(Dialog dialog) {
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType().getName().endsWith("QUSHalfScreenFloatingView")) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(dialog);
                        if (v instanceof View) return (View) v;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return dialog.findViewById(0x7f0a5eed);
    }

    private static View findHeaderView(Dialog dialog) {
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType().getName().endsWith("kotlin.Lazy")) {
                    try {
                        f.setAccessible(true);
                        Object lazy = f.get(dialog);
                        if (lazy != null) {
                            Method getVal = lazy.getClass().getMethod("getValue");
                            Object res = getVal.invoke(lazy);
                            if (res instanceof View) return (View) res;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static ViewGroup resolvePanelContainer(View headerView) {
        if (headerView == null) return null;
        ViewParent p1 = headerView.getParent();
        ViewParent p2 = (p1 != null) ? p1.getParent() : null;
        return (p2 instanceof ViewGroup) ? (ViewGroup) p2 : null;
    }

    private static final class CloseIconDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CloseIconDrawable(int color) {
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setColor(color);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = s * 0.21f;
            mPaint.setStrokeWidth(Math.max(2f, s * 0.07f));
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, mPaint);
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { mPaint.setColorFilter(colorFilter); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}