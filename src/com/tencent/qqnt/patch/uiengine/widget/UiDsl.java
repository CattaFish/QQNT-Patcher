package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.UiUtils;

public final class UiDsl {

    private UiDsl() {}

    public static int dp(Context ctx, float dp) {
        return UiUtils.dp2px(ctx, dp);
    }

    public static GradientDrawable roundedRect(Context ctx, int fillColor, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0f && strokeColor != 0) {
            gd.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return gd;
    }

    public static GradientDrawable verticalGradient(int top, int mid, int bottom) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, mid, bottom}
        );
        gd.setShape(GradientDrawable.RECTANGLE);
        return gd;
    }
    
    public static int hairlinePx(Context ctx) {
        if (ctx == null) return 1;
        return Math.max(1, Math.round(ctx.getResources().getDisplayMetrics().density * 0.65f));
    }

    /**
     * 无色极细光学发丝分割线：左右两端透明渐隐，融入液态玻璃材质
     */
    public static GradientDrawable hairlineDividerDrawable(UiTheme theme) {
        boolean isNight = (theme == null || theme.isNight);
        int edge = isNight ? 0x00FFFFFF : 0x00182234;
        int mid = isNight ? Color.argb(68, 255, 255, 255) : Color.argb(42, 24, 34, 52);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{ edge, mid, edge }
        );
        gd.setShape(GradientDrawable.RECTANGLE);
        return gd;
    }

    public static TextView createPillButton(Context ctx, String text, int textColor, int bgColor, int strokeColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTextColor(textColor);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        int ph = dp(ctx, 12f);
        int pv = dp(ctx, 6f);
        tv.setPadding(ph, pv, ph, pv);
        tv.setBackground(roundedRect(ctx, bgColor, 999f, strokeColor, 1f));
        PressMotion.attach(tv, PressMotion.SCALE_PILL);
        return tv;
    }

    public static void disableClipping(ViewGroup... groups) {
        if (groups == null) return;
        for (ViewGroup g : groups) {
            if (g != null) {
                g.setClipChildren(false);
                g.setClipToPadding(false);
            }
        }
    }

    public static LinearLayout.LayoutParams linearLp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams linearLp(Context ctx, int w, int h, float topDp, float bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.topMargin = dp(ctx, topDp);
        lp.bottomMargin = dp(ctx, bottomDp);
        return lp;
    }

    public static int getStatusBarHeight(Context ctx) {
        if (ctx == null) return 0;
        try {
            int resId = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) return ctx.getResources().getDimensionPixelSize(resId);
        } catch (Throwable ignored) {}
        return dp(ctx, 28f);
    }

    public static int getNavigationBarHeight(Context ctx) {
        if (ctx == null) return 0;
        try {
            int resId = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (resId > 0) {
                int h = ctx.getResources().getDimensionPixelSize(resId);
                if (h > 0 && h < dp(ctx, 96f)) return h;
            }
        } catch (Throwable ignored) {}
        return dp(ctx, 20f);
    }

    public static void detachFromParent(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }
}