package com.tencent.qqnt.patch.uiengine.widget;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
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
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.login.LoginTransitionManager;
import com.tencent.qqnt.patch.uiengine.login.ViewSnapshot;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ThemeHelper;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 全局 QQCustomDialog 液态玻璃适配器：
 * - 登录/注册页对齐折射缓存壁纸，非登录页抓取真实窗口画面折射，与主界面保持一致透光度
 * - 代理重着色消息区 ClickableSpan / ForegroundColorSpan（保留危险红语义色），支持免重启热切换与复原
 */
public final class QQCustomDialogStyler {

    private static final String TAG = "CustomDlgStyler";
    private static final float DIALOG_RADIUS_DP = 18f;

    private static final int FALLBACK_ROOT_VIEW = 0x7f0a1954;
    private static final int FALLBACK_BTN_THIRD = 0x7f0a1943;
    private static final int FALLBACK_PLAIN_MSG_TV = 0x7f0a1959;
    private static final int FALLBACK_DIV_MAIN = 0x7f0a1944;
    private static final int FALLBACK_DIV_1 = 0x7f0a1945;
    private static final int FALLBACK_DIV_2 = 0x7f0a1946;
    private static final int FALLBACK_DIV_3 = 0x7f0a1947;
    private static final int FALLBACK_DIV_4 = 0x7f0a0c79;

    private static final int TAG_LIVE_TRACKER = 0x5A5A7001;
    private static final int TAG_LIST_GUARD = 0x5A5A7002;
    private static final int TAG_LIST_ROW_GUARD = 0x5A5A7003;
    private static final int TAG_LIST_ROW_BG = 0x5A5A7004;
    private static final int TAG_LIST_ROW_STATE = 0x5A5A7005;
    private static final int TAG_DEFER_RETRY = 0x5A5A7006;

    private static final class DialogState {
        ViewSnapshot snapshot;
        boolean decorated;
        int appliedThemeVersion = -1;
        boolean appliedNight = false;
        boolean appliedSceneCache = false;
        boolean savedWindowState = false;
        float origDimAmount = 0.5f;
    }

    private static final Map<Dialog, DialogState> sStates =
            Collections.synchronizedMap(new WeakHashMap<Dialog, DialogState>());

    private QQCustomDialogStyler() {}

    public static void onDialogShown(Object dialogObj) {
        if (!(dialogObj instanceof Dialog)) return;
        final Dialog dialog = (Dialog) dialogObj;
        try {
            DialogState st = sStates.get(dialog);
            if (!CustomUiModule.isModuleActive()) {
                if (st != null && st.decorated) {
                    restoreDialogState(dialog, st);
                }
                return;
            }

            View rootView = resolveRootView(dialog);
            if (rootView == null) {
                scheduleRetryOnce(dialog);
                return;
            }

            applyGlassStyling(dialog, rootView);
        } catch (Throwable t) {
            PLog.w(TAG, "美化 QQCustomDialog 异常，保留原版: " + t.getMessage());
        }
    }

    private static void scheduleRetryOnce(final Dialog dialog) {
        Window window = dialog.getWindow();
        if (window == null || window.getDecorView() == null) return;
        View decor = window.getDecorView();
        if (Boolean.TRUE.equals(decor.getTag(TAG_DEFER_RETRY))) return;
        decor.setTag(TAG_DEFER_RETRY, Boolean.TRUE);
        decor.post(() -> {
            decor.setTag(TAG_DEFER_RETRY, null);
            if (!CustomUiModule.isModuleActive()) return;
            View rv = resolveRootView(dialog);
            if (rv != null) {
                try {
                    applyGlassStyling(dialog, rv);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void applyGlassStyling(Dialog dialog, View rootView) {
        Context ctx = dialog.getContext();
        if (ctx == null) return;

        UiTheme theme = ThemeManager.loadActiveTheme(ctx);
        int curVer = ThemeManager.getVersion();
        boolean curNight = isNightSafe();
        Activity hostAct = UiDsl.unwrapActivity(ctx);
        boolean allowSceneCache = CustomUiModule.isLoginUiActive() && isLoginContext(hostAct);

        DialogState st = sStates.get(dialog);
        if (st == null) {
            st = new DialogState();
            sStates.put(dialog, st);
        }

        if (st.decorated) {
            if (st.appliedThemeVersion == curVer && st.appliedNight == curNight
                    && st.appliedSceneCache == allowSceneCache) {
                return;
            }
            restoreDialogState(dialog, st);
        }

        ViewSnapshot snap = new ViewSnapshot();
        st.snapshot = snap;
        st.appliedThemeVersion = curVer;
        st.appliedNight = curNight;
        st.appliedSceneCache = allowSceneCache;
        st.decorated = true;

        configureDialogWindow(dialog, st, theme, allowSceneCache);
        String sceneKey = resolveSceneKey(hostAct, theme);

        snap.recordStyleOnly(rootView);
        final boolean origClipToOutline = rootView.getClipToOutline();
        snap.addCleanup(() -> {
            try {
                rootView.setClipToOutline(origClipToOutline);
            } catch (Throwable ignored) {}
        });

        FloatingGlassCardDrawable cardBg = new FloatingGlassCardDrawable(
                ctx, rootView, hostAct, theme, sceneKey, allowSceneCache, DIALOG_RADIUS_DP);
        rootView.setBackground(cardBg);
        try {
            rootView.setClipToOutline(true);
        } catch (Throwable ignored) {}
        attachLiveRefractionTracker(rootView);

        TextView titleTv = getFieldOrNull(dialog, "title", TextView.class);
        TextView msgTv = getFieldOrNull(dialog, "text", TextView.class);
        TextView plainMsgTv = findTextViewById(dialog, FALLBACK_PLAIN_MSG_TV);
        TextView countTv = getFieldOrNull(dialog, "countText", TextView.class);
        TextView checkTxtTv = getFieldOrNull(dialog, "checkTxt", TextView.class);
        EditText editEt = getFieldOrNull(dialog, "dialogEdit", EditText.class);
        View mSwitchView = getFieldOrNull(dialog, "mSwitch", View.class);
        TextView lBtn = getFieldOrNull(dialog, "lBtn", TextView.class);
        TextView rBtn = getFieldOrNull(dialog, "rBtn", TextView.class);
        TextView thirdBtn = findTextViewById(dialog, FALLBACK_BTN_THIRD);
        View listView = getFieldOrNull(dialog, "list", View.class);

        boolean hasTitle = (titleTv != null && titleTv.getVisibility() == View.VISIBLE);
        if (hasTitle) {
            snap.recordStyleOnly(titleTv);
            titleTv.setTextColor(theme.textPrimary);
        }

        int msgColor = hasTitle ? theme.textSecondary : theme.textPrimary;
        styleMessageText(snap, msgTv, msgColor, theme.accentTextColor);
        styleMessageText(snap, plainMsgTv, msgColor, theme.accentTextColor);

        if (countTv != null && countTv.getVisibility() == View.VISIBLE) {
            snap.recordStyleOnly(countTv);
            countTv.setTextColor(theme.textHint);
        }

        if (checkTxtTv != null && checkTxtTv.getVisibility() == View.VISIBLE) {
            snap.recordStyleOnly(checkTxtTv);
            checkTxtTv.setTextColor(theme.textSecondary);
        }

        if (editEt != null && editEt.getVisibility() == View.VISIBLE) {
            snap.recordStyleOnly(editEt);
            editEt.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, Math.min(12f, theme.inputRadiusDp), theme.inputStrokeColor, 1f));
            editEt.setTextColor(theme.textPrimary);
            editEt.setHintTextColor(theme.textHint);
            int padH = Math.max(editEt.getPaddingLeft(), UiDsl.dp(ctx, 12f));
            int padV = Math.max(editEt.getPaddingTop(), UiDsl.dp(ctx, 8f));
            editEt.setPadding(padH, padV, padH, padV);
        }

        if (mSwitchView instanceof ViewGroup && mSwitchView.getVisibility() == View.VISIBLE) {
            snap.recordStyleOnly(mSwitchView);
            mSwitchView.setBackgroundColor(Color.TRANSPARENT);
            tintSwitchTexts(snap, (ViewGroup) mSwitchView, theme.textPrimary, theme.textSecondary);
        }

        styleDividers(ctx, dialog, snap, theme);
        styleButtons(ctx, snap, theme, lBtn, rBtn, thirdBtn);

        if (listView instanceof ViewGroup && listView.getVisibility() == View.VISIBLE) {
            styleListSection(ctx, snap, (ViewGroup) listView, theme, !hasTitle);
        }
    }

    private static void restoreDialogState(Dialog dialog, DialogState st) {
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
            } catch (Throwable ignored) {}
        }
        st.decorated = false;
        st.savedWindowState = false;
        st.appliedThemeVersion = -1;
    }

    private static void configureDialogWindow(
            Dialog dialog, DialogState st, UiTheme theme, boolean allowSceneCache) {
        Window window = dialog.getWindow();
        if (window == null) return;

        WindowManager.LayoutParams lp = window.getAttributes();
        if (!st.savedWindowState) {
            st.origDimAmount = lp.dimAmount;
            st.savedWindowState = true;
        }
        if (allowSceneCache) {
            lp.dimAmount = theme.isNight ? 0.08f : 0.04f;
        } else {
            lp.dimAmount = theme.isNight ? 0.14f : 0.08f;
        }
        try {
            window.setAttributes(lp);
        } catch (Throwable ignored) {}
    }

    private static void styleMessageText(
            final ViewSnapshot snap, final TextView tv, final int textColor, final int linkColor) {
        if (tv == null || tv.getVisibility() != View.VISIBLE) return;
        snap.recordStyleOnly(tv);
        tv.setTextColor(textColor);
        tv.setLinkTextColor(linkColor);
        tv.setHighlightColor(Color.TRANSPARENT);

        CharSequence cur = tv.getText();
        if (!(cur instanceof Spanned)) return;
        Spanned sp = (Spanned) cur;
        ClickableSpan[] clicks = sp.getSpans(0, sp.length(), ClickableSpan.class);
        ForegroundColorSpan[] fgs = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
        if ((clicks == null || clicks.length == 0) && (fgs == null || fgs.length == 0)) {
            return;
        }

        final CharSequence origText = cur;
        final ColorStateList origLinkColors = tv.getLinkTextColors();
        final int origHighlight = tv.getHighlightColor();
        snap.addCleanup(() -> {
            try {
                tv.setText(origText);
                if (origLinkColors != null) tv.setLinkTextColor(origLinkColors);
                tv.setHighlightColor(origHighlight);
            } catch (Throwable ignored) {}
        });

        SpannableStringBuilder ssb = new SpannableStringBuilder(sp);
        if (fgs != null) {
            for (ForegroundColorSpan f : fgs) {
                int c = f.getForegroundColor();
                if (isDangerRed(c)) continue;
                int s = ssb.getSpanStart(f);
                int e = ssb.getSpanEnd(f);
                int flags = ssb.getSpanFlags(f);
                ssb.removeSpan(f);
                if (s >= 0 && e > s && !overlapsAnyClickable(ssb, s, e, clicks) && isBlueAccent(c)) {
                    ssb.setSpan(new ForegroundColorSpan(linkColor), s, e, flags);
                }
            }
        }
        if (clicks != null) {
            for (final ClickableSpan cs : clicks) {
                int s = ssb.getSpanStart(cs);
                int e = ssb.getSpanEnd(cs);
                int flags = ssb.getSpanFlags(cs);
                if (s < 0 || e <= s) continue;
                String seg = ssb.subSequence(s, e).toString();
                boolean isPlainPrefix = seg.contains("阅读") || seg.contains("同意");
                final int targetColor = isPlainPrefix ? textColor : linkColor;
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
                }, s, e, flags);
            }
        }
        tv.setText(ssb, TextView.BufferType.SPANNABLE);
    }

    private static boolean overlapsAnyClickable(Spanned sp, int start, int end, ClickableSpan[] clicks) {
        if (clicks == null) return false;
        for (ClickableSpan cs : clicks) {
            int csStart = sp.getSpanStart(cs);
            int csEnd = sp.getSpanEnd(cs);
            if (csStart < end && csEnd > start) return true;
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

    private static void tintSwitchTexts(ViewSnapshot snap, ViewGroup vg, int primary, int secondary) {
        int idx = 0;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof TextView) {
                snap.recordStyleOnly(c);
                ((TextView) c).setTextColor(idx == 0 ? primary : secondary);
                idx++;
            } else if (c instanceof ViewGroup) {
                tintSwitchTexts(snap, (ViewGroup) c, primary, secondary);
            }
        }
    }

    private static void styleDividers(Context ctx, Dialog dialog, ViewSnapshot snap, UiTheme theme) {
        int[] divIds = new int[]{
                FALLBACK_DIV_MAIN, FALLBACK_DIV_1, FALLBACK_DIV_2, FALLBACK_DIV_3, FALLBACK_DIV_4
        };
        int solidVertical = theme.isNight ? Color.argb(56, 255, 255, 255) : Color.argb(38, 24, 34, 52);
        int maxThin = UiDsl.dp(ctx, 2.5f);

        for (int id : divIds) {
            View div = dialog.findViewById(id);
            if (div == null || div.getVisibility() != View.VISIBLE) continue;
            snap.recordStyleOnly(div);
            ViewGroup.LayoutParams lp = div.getLayoutParams();
            boolean isVertical = (lp != null && lp.width > 0 && lp.width <= maxThin
                    && (lp.height == ViewGroup.LayoutParams.MATCH_PARENT || lp.height > maxThin));
            if (isVertical) {
                GradientDrawable gd = new GradientDrawable();
                gd.setColor(solidVertical);
                div.setBackground(gd);
            } else {
                div.setBackground(UiDsl.hairlineDividerDrawable(theme));
            }
        }
    }

    private static void styleButtons(
            Context ctx, ViewSnapshot snap, UiTheme theme,
            TextView lBtn, TextView rBtn, TextView thirdBtn) {
        boolean showL = (lBtn != null && lBtn.getVisibility() == View.VISIBLE);
        boolean showR = (rBtn != null && rBtn.getVisibility() == View.VISIBLE);
        boolean show3 = (thirdBtn != null && thirdBtn.getVisibility() == View.VISIBLE);

        float r = UiDsl.dp(ctx, DIALOG_RADIUS_DP);
        int hairlinePx = UiDsl.hairlinePx(ctx);
        int pressColor = theme.isNight ? Color.argb(34, 255, 255, 255) : Color.argb(22, 0, 0, 0);
        int confirmPress = theme.isNight
                ? Color.argb(46, Color.red(theme.accentTextColor), Color.green(theme.accentTextColor), Color.blue(theme.accentTextColor))
                : Color.argb(26, Color.red(theme.accentTextColor), Color.green(theme.accentTextColor), Color.blue(theme.accentTextColor));

        if (show3) {
            if (showL) styleSingleBtn(snap, lBtn, theme.textSecondary, pressColor, 0f, 0f, hairlinePx);
            if (showR) styleSingleBtn(snap, rBtn, theme.accentTextColor, confirmPress, 0f, 0f, hairlinePx);
            styleSingleBtn(snap, thirdBtn, theme.textSecondary, pressColor, r, r, hairlinePx);
            return;
        }

        if (showL && showR) {
            boolean vertical = isVerticalPair(lBtn, rBtn);
            if (vertical) {
                styleSingleBtn(snap, lBtn, theme.textSecondary, pressColor, 0f, 0f, hairlinePx);
                styleSingleBtn(snap, rBtn, theme.accentTextColor, confirmPress, r, r, hairlinePx);
            } else {
                styleSingleBtn(snap, lBtn, theme.textSecondary, pressColor, r, 0f, hairlinePx);
                styleSingleBtn(snap, rBtn, theme.accentTextColor, confirmPress, 0f, r, hairlinePx);
            }
        } else if (showL) {
            styleSingleBtn(snap, lBtn, theme.textSecondary, pressColor, r, r, hairlinePx);
        } else if (showR) {
            styleSingleBtn(snap, rBtn, theme.accentTextColor, confirmPress, r, r, hairlinePx);
        }
    }

    private static void styleSingleBtn(
            ViewSnapshot snap, TextView btn, int defaultTextColor, int pressColor,
            float bl, float br, int hairlinePx) {
        snap.recordStyleOnly(btn);
        if (!isDangerRed(btn.getCurrentTextColor())) {
            btn.setTextColor(defaultTextColor);
        }
        btn.setBackground(new DialogRowDrawable(0f, bl, br, pressColor, false, false, hairlinePx));
    }

    private static boolean isVerticalPair(View a, View b) {
        if (a.getParent() instanceof LinearLayout && a.getParent() == b.getParent()) {
            return ((LinearLayout) a.getParent()).getOrientation() == LinearLayout.VERTICAL;
        }
        return false;
    }

    private static boolean isDangerRed(int color) {
        if (Color.alpha(color) < 100) return false;
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        return r >= 180 && (r - g) >= 80 && (r - b) >= 80;
    }

    private static void styleListSection(
            final Context ctx, ViewSnapshot snap, final ViewGroup listView,
            final UiTheme theme, final boolean roundTop) {
        snap.recordStyleOnly(listView);
        listView.setBackgroundColor(Color.TRANSPARENT);
        try {
            listView.getClass().getMethod("setCacheColorHint", int.class).invoke(listView, Color.TRANSPARENT);
        } catch (Throwable ignored) {}
        try {
            listView.getClass().getMethod("setSelector", Drawable.class)
                    .invoke(listView, new ColorDrawable(Color.TRANSPARENT));
        } catch (Throwable ignored) {}

        if (Boolean.TRUE.equals(listView.getTag(TAG_LIST_GUARD))) return;
        listView.setTag(TAG_LIST_GUARD, Boolean.TRUE);
        snap.addCleanup(() -> {
            listView.setOnHierarchyChangeListener(null);
            listView.setTag(TAG_LIST_GUARD, null);
        });

        for (int i = 0; i < listView.getChildCount(); i++) {
            installListRowGuard(ctx, listView, listView.getChildAt(i), theme, roundTop);
        }
        listView.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                installListRowGuard(ctx, listView, child, theme, roundTop);
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        });
    }

    private static void installListRowGuard(
            final Context ctx, final ViewGroup listView, final View row,
            final UiTheme theme, final boolean roundTop) {
        if (row == null) return;
        styleListRow(ctx, listView, row, theme, roundTop, true);

        if (Boolean.TRUE.equals(row.getTag(TAG_LIST_ROW_GUARD))) return;
        row.setTag(TAG_LIST_ROW_GUARD, Boolean.TRUE);

        final ViewTreeObserver vto = row.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            styleListRow(ctx, listView, row, theme, roundTop, false);
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                styleListRow(ctx, listView, v, theme, roundTop, true);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                v.setTag(TAG_LIST_ROW_GUARD, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private static void styleListRow(
            Context ctx, ViewGroup listView, View row, UiTheme theme, boolean roundTop, boolean force) {
        TextView targetTv = resolveListRowTextView(row);
        if (targetTv == null) return;

        int pos = getListPosition(listView, row);
        int count = getListAdapterCount(listView);
        if (count <= 0) count = Math.max(1, listView.getChildCount());
        int stateKey = (pos << 16) ^ count;

        Object expectedBg = targetTv.getTag(TAG_LIST_ROW_BG);
        Object lastState = targetTv.getTag(TAG_LIST_ROW_STATE);
        if (force || targetTv.getBackground() != expectedBg
                || !(lastState instanceof Integer) || ((Integer) lastState) != stateKey) {
            int pL = targetTv.getPaddingLeft();
            int pT = targetTv.getPaddingTop();
            int pR = targetTv.getPaddingRight();
            int pB = targetTv.getPaddingBottom();

            float r = UiDsl.dp(ctx, DIALOG_RADIUS_DP);
            float rt = (roundTop && pos == 0) ? r : 0f;
            float rb = (pos >= count - 1) ? r : 0f;
            int pressColor = theme.isNight ? Color.argb(30, 255, 255, 255) : Color.argb(20, 0, 0, 0);
            Drawable bg = new DialogRowDrawable(rt, rb, rb, pressColor, pos < count - 1, theme.isNight, UiDsl.hairlinePx(ctx));

            targetTv.setTag(TAG_LIST_ROW_BG, bg);
            targetTv.setTag(TAG_LIST_ROW_STATE, stateKey);
            targetTv.setBackground(bg);
            targetTv.setPadding(pL, pT, pR, pB);
        }

        if (!isDangerRed(targetTv.getCurrentTextColor()) && targetTv.getCurrentTextColor() != theme.textPrimary) {
            targetTv.setTextColor(theme.textPrimary);
        }
    }

    private static TextView resolveListRowTextView(View row) {
        Object tag = row.getTag();
        if (tag != null) {
            TextView tv = getFieldOrNull(tag, "text", TextView.class);
            if (tv != null) return tv;
        }
        if (row instanceof TextView) return (TextView) row;
        if (row instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) row;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c instanceof TextView) return (TextView) c;
            }
        }
        return null;
    }

    private static int getListPosition(ViewGroup listView, View row) {
        try {
            Object res = listView.getClass().getMethod("getPositionForView", View.class).invoke(listView, row);
            if (res instanceof Integer) return (Integer) res;
        } catch (Throwable ignored) {}
        return listView.indexOfChild(row);
    }

    private static int getListAdapterCount(ViewGroup listView) {
        try {
            Object adapter = listView.getClass().getMethod("getAdapter").invoke(listView);
            if (adapter != null) {
                Object res = adapter.getClass().getMethod("getCount").invoke(adapter);
                if (res instanceof Integer) return (Integer) res;
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static void attachLiveRefractionTracker(final View target) {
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
    }

    private static View resolveRootView(Dialog dialog) {
        View rv = getFieldOrNull(dialog, "rootView", View.class);
        if (rv != null) return rv;
        return dialog.findViewById(FALLBACK_ROOT_VIEW);
    }

    private static TextView findTextViewById(Dialog dialog, int id) {
        View v = dialog.findViewById(id);
        return (v instanceof TextView) ? (TextView) v : null;
    }

    private static boolean isLoginContext(Activity act) {
        if (act == null) return false;
        String cls = act.getClass().getName();
        if ("com.tencent.mobileqq.activity.LoginActivity".equals(cls)
                || "com.tencent.mobileqq.activity.RegisterSendUpSms".equals(cls)
                || "com.tencent.mobileqq.activity.phone.NewStyleCountryActivity".equals(cls)) {
            return true;
        }
        return LoginTransitionManager.hasActiveShellForActivity(act);
    }

    private static String resolveSceneKey(Activity act, UiTheme theme) {
        if (act != null && act.getClass().getName().endsWith(".NewStyleCountryActivity")
                && theme.hasSceneBackground("country")) {
            return "country";
        }
        return "login";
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

    private static final class DialogRowDrawable extends Drawable {
        private final float[] mRadii;
        private final float mHairlinePx;
        private final Paint mPressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mDividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRectF = new RectF();
        private final boolean mDrawDivider;
        private final boolean mIsNight;
        private boolean mPressed = false;
        private int mLastWidth = -1;

        DialogRowDrawable(float rTop, float rBotL, float rBotR, int pressColor, boolean drawDivider, boolean isNight, float hairlinePx) {
            this.mRadii = new float[]{rTop, rTop, rTop, rTop, rBotR, rBotR, rBotL, rBotL};
            this.mDrawDivider = drawDivider;
            this.mIsNight = isNight;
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
                    int edge = mIsNight ? 0x00FFFFFF : 0x00182234;
                    int mid = mIsNight ? Color.argb(56, 255, 255, 255) : Color.argb(36, 24, 34, 52);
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
                canvas.drawRect(b.left, b.bottom - mHairlinePx, b.right, b.bottom, mDividerPaint);
            }
        }

        @Override public void setAlpha(int alpha) { mPressPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { mPressPaint.setColorFilter(colorFilter); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}