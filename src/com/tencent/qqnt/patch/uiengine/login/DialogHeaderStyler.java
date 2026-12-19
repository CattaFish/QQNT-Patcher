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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 半屏弹窗共享顶栏与通用样式助手（无硬编码 ID 强依赖）。
 */
final class DialogHeaderStyler {

    private static final String TAG = "DialogHeader";
    private static final int FALLBACK_CLOSE_BTN = 0x7f0a5bd9;
    private static final int FALLBACK_FLOATING_VIEW = 0x7f0a5eed;
    private static final int TAG_KEY_LIVE_TRACKER = 0x5A5A2099;
    static final String TAG_DECORATED = "zzz_glass_half_dialog";

    private DialogHeaderStyler() {}

    static void decorateHeader(
            Context ctx,
            View headerView,
            UiTheme theme,
            String title,
            TextView leftActionBtn
    ) {
        decorateHeader(ctx, headerView, theme, title, leftActionBtn, 16.5f);
    }

    static void decorateHeader(
            Context ctx,
            View headerView,
            UiTheme theme,
            String title,
            TextView leftActionBtn,
            float titleSizeSp
    ) {
        headerView.setBackground(null);
        if (!(headerView instanceof ViewGroup)) return;

        ViewGroup hg = (ViewGroup) headerView;
        if (TAG_DECORATED.equals(hg.getTag())) return;
        hg.setTag(TAG_DECORATED);
        hg.setPadding(0, 0, 0, 0);
        hg.setClipChildren(false);
        hg.setClipToPadding(false);

        View closeBtn = findClickableCloseImageView(hg);
        if (closeBtn == null) {
            closeBtn = hg.findViewById(FALLBACK_CLOSE_BTN);
        }
        if (closeBtn == null) {
            closeBtn = LoginViewFinder.findFirstChildOfType(hg, ImageView.class);
        }

        ImageView glassCloseBtn = null;
        if (closeBtn != null) {
            closeBtn.setVisibility(View.INVISIBLE);
            final View nativeClose = closeBtn;

            GradientDrawable circleBg = new GradientDrawable();
            circleBg.setShape(GradientDrawable.OVAL);
            circleBg.setColor(theme.inputBgColor);
            circleBg.setStroke(Math.max(1, UiDsl.dp(ctx, 0.9f)), theme.glassEdgeColor);

            glassCloseBtn = new ImageView(ctx);
            glassCloseBtn.setBackground(circleBg);
            glassCloseBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
            glassCloseBtn.setImageDrawable(new CloseIconDrawable(theme.textPrimary));
            glassCloseBtn.setContentDescription(closeBtn.getContentDescription());
            PressMotion.attach(glassCloseBtn, PressMotion.SCALE_BOTTOM_BTN);
            glassCloseBtn.setOnClickListener(v -> {
                try {
                    nativeClose.performClick();
                } catch (Throwable t) {
                    PLog.e(TAG, "关闭弹窗透传点击异常", t);
                }
            });
        }

        if (leftActionBtn != null) {
            leftActionBtn.setTextSize(12.5f);
            leftActionBtn.setTextColor(theme.accentTextColor);
            leftActionBtn.setIncludeFontPadding(false);
            leftActionBtn.setGravity(Gravity.CENTER);
            leftActionBtn.setMinWidth(0);
            leftActionBtn.setMinimumWidth(0);
            leftActionBtn.setMinHeight(0);
            leftActionBtn.setMinimumHeight(0);
            int lPad = UiDsl.dp(ctx, 11f);
            leftActionBtn.setPadding(lPad, 0, lPad, 0);
            leftActionBtn.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 999f, theme.glassEdgeColor, 0.9f));
            PressMotion.attach(leftActionBtn, PressMotion.SCALE_PILL);
        }

        View handle = new View(ctx);
        int handleColor = theme.isNight ? Color.argb(92, 255, 255, 255) : Color.argb(56, 24, 34, 52);
        handle.setBackground(UiDsl.roundedRect(ctx, handleColor, 999f, 0, 0f));

        TextView titleTv = null;
        if (title != null && !title.isEmpty()) {
            titleTv = new TextView(ctx);
            titleTv.setText(title);
            titleTv.setTextSize(titleSizeSp);
            titleTv.setLetterSpacing(0.05f);
            titleTv.getPaint().setFakeBoldText(true);
            titleTv.setIncludeFontPadding(false);
            titleTv.setTextColor(theme.textPrimary);
            titleTv.setGravity(Gravity.CENTER);
        }

        View hairline = new View(ctx);
        hairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        int rowHeight = UiDsl.dp(ctx, 28f);
        int rowBottomMargin = UiDsl.dp(ctx, 9f);
        int sideMargin = UiDsl.dp(ctx, 16f);

        if (hg instanceof RelativeLayout) {
            RelativeLayout.LayoutParams hLp = new RelativeLayout.LayoutParams(UiDsl.dp(ctx, 36f), UiDsl.dp(ctx, 3.5f));
            hLp.addRule(RelativeLayout.CENTER_HORIZONTAL);
            hLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            hLp.topMargin = UiDsl.dp(ctx, 8f);
            hg.addView(handle, hLp);

            if (leftActionBtn != null) {
                RelativeLayout.LayoutParams aLp = new RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, rowHeight);
                aLp.addRule(RelativeLayout.ALIGN_PARENT_START);
                aLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                aLp.bottomMargin = rowBottomMargin;
                aLp.leftMargin = sideMargin;
                aLp.setMarginStart(sideMargin);
                hg.addView(leftActionBtn, aLp);
            }

            if (titleTv != null) {
                RelativeLayout.LayoutParams tLp = new RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, rowHeight);
                tLp.addRule(RelativeLayout.CENTER_HORIZONTAL);
                tLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                tLp.bottomMargin = rowBottomMargin;
                hg.addView(titleTv, tLp);
            }

            if (glassCloseBtn != null) {
                RelativeLayout.LayoutParams cLp = new RelativeLayout.LayoutParams(rowHeight, rowHeight);
                cLp.addRule(RelativeLayout.ALIGN_PARENT_END);
                cLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                cLp.bottomMargin = rowBottomMargin;
                cLp.rightMargin = sideMargin;
                cLp.setMarginEnd(sideMargin);
                hg.addView(glassCloseBtn, cLp);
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

            if (leftActionBtn != null) {
                FrameLayout.LayoutParams aLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, rowHeight);
                aLp.gravity = Gravity.START | Gravity.BOTTOM;
                aLp.bottomMargin = rowBottomMargin;
                aLp.leftMargin = sideMargin;
                aLp.setMarginStart(sideMargin);
                hg.addView(leftActionBtn, aLp);
            }

            if (titleTv != null) {
                FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, rowHeight);
                tLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                tLp.bottomMargin = rowBottomMargin;
                hg.addView(titleTv, tLp);
            }

            if (glassCloseBtn != null) {
                FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(rowHeight, rowHeight);
                cLp.gravity = Gravity.END | Gravity.BOTTOM;
                cLp.bottomMargin = rowBottomMargin;
                cLp.rightMargin = sideMargin;
                cLp.setMarginEnd(sideMargin);
                hg.addView(glassCloseBtn, cLp);
            }

            FrameLayout.LayoutParams lLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx));
            lLp.gravity = Gravity.BOTTOM;
            lLp.leftMargin = UiDsl.dp(ctx, 20f);
            lLp.rightMargin = UiDsl.dp(ctx, 20f);
            hg.addView(hairline, lLp);
        }
    }

    private static View findClickableCloseImageView(ViewGroup hg) {
        for (int i = 0; i < hg.getChildCount(); i++) {
            View c = hg.getChildAt(i);
            if (c instanceof ImageView && c.hasOnClickListeners()) {
                return c;
            }
            if (c instanceof ViewGroup) {
                View hit = findClickableCloseImageView((ViewGroup) c);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    static void attachLiveRefractionTracker(final View target) {
        if (target == null) return;
        if (Boolean.TRUE.equals(target.getTag(TAG_KEY_LIVE_TRACKER))) {
            target.invalidate();
            return;
        }
        target.setTag(TAG_KEY_LIVE_TRACKER, Boolean.TRUE);

        final int[] loc = new int[2];
        final int[] lastXY = new int[]{ Integer.MIN_VALUE, Integer.MIN_VALUE };
        final ViewTreeObserver vto = target.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            target.getLocationOnScreen(loc);
            if (loc[0] != lastXY[0] || loc[1] != lastXY[1]) {
                lastXY[0] = loc[0];
                lastXY[1] = loc[1];
                target.invalidate();
            }
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                lastXY[0] = Integer.MIN_VALUE;
                lastXY[1] = Integer.MIN_VALUE;
                v.invalidate();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                v.setTag(TAG_KEY_LIVE_TRACKER, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
        target.invalidate();
    }

    static Drawable buildRowPressDrawable(Context ctx, UiTheme theme, boolean roundTop, boolean roundBottom) {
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

    static View findFloatingView(Dialog dialog) {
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
        return dialog.findViewById(FALLBACK_FLOATING_VIEW);
    }

    static View findHeaderView(Dialog dialog) {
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

    static ViewGroup resolvePanelContainer(View headerView) {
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
            mPaint.setStrokeWidth(Math.max(2f, s * 0.075f));
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, mPaint);
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { mPaint.setColorFilter(colorFilter); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}