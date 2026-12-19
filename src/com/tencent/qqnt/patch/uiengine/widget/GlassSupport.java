package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/**
 * 共享液态玻璃运行时辅助（折射追踪、半屏贴底守护、遮罩柔化、头像铺满、返回键图标刷新、富文本重着色）。
 */
public final class GlassSupport {

    public static final int TAG_LIVE_TRACKER = 0x5A5A2099;
    public static final int TAG_LAYOUT_GUARD = 0x5A5A4002;
    public static final int TAG_ORIG_SPANNED = 0x5A5A5001;

    private GlassSupport() {}

    public static void attachLiveRefractionTracker(final View target) {
        if (target == null) return;
        if (Boolean.TRUE.equals(target.getTag(TAG_LIVE_TRACKER))) {
            target.invalidate();
            return;
        }
        target.setTag(TAG_LIVE_TRACKER, Boolean.TRUE);

        final int[] loc = new int[2];
        final int[] lastXY = new int[]{Integer.MIN_VALUE, Integer.MIN_VALUE};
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
                v.setTag(TAG_LIVE_TRACKER, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
        target.invalidate();
    }

    public static void installSheetPositionGuard(
            final Context ctx, final View floatingView, final ViewGroup sheetPanel) {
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

    public static void ensureSheetBottomAligned(Context ctx, View floatingView, ViewGroup sheetPanel) {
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

    /**
     * 柔化 QUSHalfScreenFloatingView 自带的 #80000000 黑遮罩，避免叠在窗口 dimAmount 上压暗背景。
     */
    public static void softenFloatingDimMask(ViewGroup floatingView, ViewGroup panelContainer, UiTheme theme) {
        if (floatingView == null || theme == null) return;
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

    public static void setAvatarDrawAreaMode(View avatarView, int mode) {
        if (avatarView == null) return;
        try {
            Method m = avatarView.getClass().getMethod("setDrawAreaMode", int.class);
            m.invoke(avatarView, mode);
        } catch (Throwable ignored) {}
    }

    public static void normalizeAvatarView(View avatarView) {
        if (avatarView == null) return;
        setAvatarDrawAreaMode(avatarView, 0);
        try {
            Method m = avatarView.getClass().getMethod("setEnableFrame", int.class, int.class);
            m.invoke(avatarView, 0, 0);
        } catch (Throwable ignored) {}
    }

    public static void normalizeAvatarViews(ViewGroup root) {
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            if (c.getClass().getName().endsWith("QQProAvatarView")) {
                normalizeAvatarView(c);
            } else if (c instanceof ViewGroup) {
                normalizeAvatarViews((ViewGroup) c);
            }
        }
    }

    public static void refreshBackButtonIcon(
            Context ctx,
            UiTheme theme,
            View container,
            ImageView customIv,
            GlassIcons.BackChevronView fallbackIcon
    ) {
        if (container == null || customIv == null || fallbackIcon == null || theme == null) return;
        Bitmap customBack = theme.resolveIcon(ctx, "ic_back", UiDsl.dp(ctx, 26f));
        if (customBack != null && !customBack.isRecycled()) {
            int pad = UiDsl.dp(ctx, 8f);
            container.setPadding(pad, pad, pad, pad);
            customIv.setImageBitmap(customBack);
            if (theme.tintCustomIcons) {
                customIv.setColorFilter(theme.textPrimary);
            } else {
                customIv.clearColorFilter();
            }
            customIv.setVisibility(View.VISIBLE);
            fallbackIcon.setVisibility(View.GONE);
        } else {
            int pad = UiDsl.dp(ctx, 9f);
            container.setPadding(pad, pad, pad, pad);
            customIv.setImageDrawable(null);
            customIv.setVisibility(View.GONE);
            fallbackIcon.setColor(theme.textPrimary);
            fallbackIcon.setVisibility(View.VISIBLE);
        }
    }

    public static boolean isDangerRed(int color) {
        if (Color.alpha(color) < 100) return false;
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        return r >= 180 && (r - g) >= 80 && (r - b) >= 80;
    }

    /**
     * 代理重着色 ClickableSpan / ForegroundColorSpan（保留原生点击逻辑，防止多次切换主题时嵌套包裹）。
     * 首次接管时返回用于恢复原文与链接颜色的 Runnable，后续主题刷新复用原文并返回 null。
     */
    public static Runnable applySpanColors(
            final TextView tv,
            final int plainColor,
            final int linkColor,
            final boolean keepClausePrefixPlain,
            final boolean preserveDangerRed
    ) {
        if (tv == null) return null;
        Object savedTag = tv.getTag(TAG_ORIG_SPANNED);
        Runnable restoreTask = null;

        if (savedTag == null) {
            CharSequence curText = tv.getText();
            if (!(curText instanceof Spanned)) return null;
            Spanned sp = (Spanned) curText;
            ClickableSpan[] checkClicks = sp.getSpans(0, sp.length(), ClickableSpan.class);
            ForegroundColorSpan[] checkFgs = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
            if ((checkClicks == null || checkClicks.length == 0)
                    && (checkFgs == null || checkFgs.length == 0)) {
                return null;
            }
            final CharSequence origText = curText;
            final ColorStateList origLinkColors = tv.getLinkTextColors();
            final int origHighlight = tv.getHighlightColor();
            tv.setTag(TAG_ORIG_SPANNED, origText);
            restoreTask = () -> {
                try {
                    tv.setTag(TAG_ORIG_SPANNED, null);
                    tv.setText(origText);
                    if (origLinkColors != null) tv.setLinkTextColor(origLinkColors);
                    tv.setHighlightColor(origHighlight);
                } catch (Throwable ignored) {}
            };
            savedTag = origText;
        }

        if (!(savedTag instanceof CharSequence)) return restoreTask;
        SpannableStringBuilder ssb = new SpannableStringBuilder((CharSequence) savedTag);
        ClickableSpan[] clickSpans = ssb.getSpans(0, ssb.length(), ClickableSpan.class);
        ForegroundColorSpan[] fgSpans = ssb.getSpans(0, ssb.length(), ForegroundColorSpan.class);

        if (fgSpans != null) {
            for (ForegroundColorSpan fgs : fgSpans) {
                int c = fgs.getForegroundColor();
                if (preserveDangerRed && isDangerRed(c)) continue;
                int s = ssb.getSpanStart(fgs);
                int e = ssb.getSpanEnd(fgs);
                int flags = ssb.getSpanFlags(fgs);
                ssb.removeSpan(fgs);
                if (preserveDangerRed && s >= 0 && e > s
                        && !overlapsAnyClickable(ssb, s, e, clickSpans) && isBlueAccent(c)) {
                    ssb.setSpan(new ForegroundColorSpan(linkColor), s, e, flags);
                }
            }
        }

        if (clickSpans != null) {
            for (final ClickableSpan cs : clickSpans) {
                int s = ssb.getSpanStart(cs);
                int e = ssb.getSpanEnd(cs);
                int flags = ssb.getSpanFlags(cs);
                if (s < 0 || e <= s) continue;

                boolean isPlain = false;
                if (keepClausePrefixPlain) {
                    String seg = ssb.subSequence(s, e).toString();
                    isPlain = seg.contains("阅读") || seg.contains("同意");
                }
                final int targetColor = isPlain ? plainColor : linkColor;

                ssb.removeSpan(cs);
                ssb.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(View widget) {
                        cs.onClick(widget);
                    }

                    @Override
                    public void updateDrawState(TextPaint ds) {
                        ds.setColor(targetColor);
                        ds.setUnderlineText(false);
                    }
                }, startSafe(s), e, flags);
            }
        }

        tv.setLinkTextColor(linkColor);
        tv.setHighlightColor(Color.TRANSPARENT);
        tv.setText(ssb, TextView.BufferType.SPANNABLE);
        return restoreTask;
    }

    private static int startSafe(int s) {
        return Math.max(0, s);
    }

    private static boolean overlapsAnyClickable(Spanned sp, int start, int end, ClickableSpan[] clicks) {
        if (clicks == null) return false;
        for (ClickableSpan cs : clicks) {
            if (sp.getSpanStart(cs) < end && sp.getSpanEnd(cs) > start) return true;
        }
        return false;
    }

    private static boolean isBlueAccent(int color) {
        if (Color.alpha(color) < 100) return false;
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        return b > r + 40 && b >= g;
    }
}