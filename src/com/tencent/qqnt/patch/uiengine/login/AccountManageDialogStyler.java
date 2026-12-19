package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 切换账号 / 账号管理弹窗 (relogin/dialog/y + adapter f + holder g) 液态玻璃适配器。
 */
final class AccountManageDialogStyler {

    private static final float HEADER_TITLE_SIZE_SP = 18.5f;

    private static final int FALLBACK_TITLE_TV = 0x7f0a85b6;
    private static final int FALLBACK_EDIT_TV = 0x7f0a82ac;
    private static final int FALLBACK_SCROLL_VIEW = 0x7f0a0c2b;
    private static final int FALLBACK_RECYCLER_VIEW = 0x7f0a6a24;
    private static final int FALLBACK_ADD_ACCOUNT = 0x7f0a3d22;
    private static final int FALLBACK_ADD_DIVIDER = 0x7f0a1a15;

    private static final int TAG_KEY_ROW_GUARD = 0x5A5A2001;
    private static final int TAG_KEY_ROW_BG = 0x5A5A2002;
    private static final int TAG_KEY_ROW_STATE = 0x5A5A2003;
    private static final int TAG_KEY_CHECK_ICON = 0x5A5A2004;
    private static final int TAG_KEY_MINUS_ICON = 0x5A5A2005;
    private static final int TAG_KEY_CLEAR_BTN_BG = 0x5A5A2006;
    private static final int TAG_KEY_DEL_BTN_BG = 0x5A5A2007;
    private static final int TAG_KEY_TITLE_GUARD = 0x5A5A2008;

    private static final class HolderMethods {
        Method mUinTv;       // n()
        Method mAvatar;      // o()
        Method mCheckIv;     // p()
        Method mContentView; // q()
        Method mMinusIv;     // r()
        Method mClearPwdBtn; // s()
        Method mNickTv;      // u()
        Method mNoPwdTv;     // v()
        Method mDeleteTv;    // w()
    }

    private static volatile HolderMethods sHolderMethods;

    private AccountManageDialogStyler() {}

    static void decorate(
            Context ctx,
            Dialog dialog,
            View searchRoot,
            View headerView,
            UiTheme theme
    ) {
        View root = findRealContentRoot(searchRoot, dialog);
        if (root == null) {
            if (headerView != null) {
                DialogHeaderStyler.decorateHeader(ctx, headerView, theme, "选择要登录的账号", null, HEADER_TITLE_SIZE_SP);
            }
            return;
        }

        View scrollV = resolveViewByIdOrType(root, FALLBACK_SCROLL_VIEW, "BounceScrollView");
        View recyclerV = resolveViewByIdOrType(root, FALLBACK_RECYCLER_VIEW, "RecyclerView");
        View addAccV = root.findViewById(FALLBACK_ADD_ACCOUNT);
        View dividerV = root.findViewById(FALLBACK_ADD_DIVIDER);

        TextView titleV = resolveTextViewById(root, FALLBACK_TITLE_TV);
        TextView editBtn = resolveTextViewById(root, FALLBACK_EDIT_TV);
        if (titleV == null || editBtn == null) {
            TextView[] fallbackTexts = findHeaderTitleAndEditBtn(root, scrollV);
            if (titleV == null) titleV = fallbackTexts[0];
            if (editBtn == null) editBtn = fallbackTexts[1];
        }

        String headerTitle = LoginViewFinder.extractTextAnyVisibility(titleV);
        if (headerTitle.isEmpty()) headerTitle = "选择要登录的账号";

        detachEditAndHideNativeTitle(root, scrollV, titleV, editBtn);

        if (headerView != null) {
            DialogHeaderStyler.decorateHeader(ctx, headerView, theme, headerTitle, editBtn, HEADER_TITLE_SIZE_SP);
        }

        root.setBackground(null);
        int navH = UiDsl.getNavigationBarHeight(ctx);
        int padH = UiDsl.dp(ctx, 16f);
        root.setPadding(padH, UiDsl.dp(ctx, 14f), padH, navH + UiDsl.dp(ctx, 20f));

        ViewGroup listCard = resolveListCard(root, scrollV, recyclerV);
        if (listCard != null) {
            listCard.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
            try {
                listCard.setClipToOutline(true);
            } catch (Throwable ignored) {}
        }
        if (scrollV != null) {
            scrollV.setBackground(null);
        }

        if (addAccV == null || dividerV == null) {
            View[] footerPair = findFooterDividerAndAddBtn(listCard, scrollV);
            if (dividerV == null) dividerV = footerPair[0];
            if (addAccV == null) addAccV = footerPair[1];
        }

        if (recyclerV instanceof ViewGroup) {
            recyclerV.setBackgroundColor(Color.TRANSPARENT);
            replaceAccountListDivider(ctx, recyclerV, theme);
            attachAccountRowThemeSync(ctx, (ViewGroup) recyclerV, addAccV, theme);
        }

        if (dividerV != null) {
            dividerV.setBackground(UiDsl.hairlineDividerDrawable(theme));
            ViewGroup.LayoutParams dlp = dividerV.getLayoutParams();
            if (dlp != null) {
                dlp.height = UiDsl.hairlinePx(ctx);
                if (dlp instanceof ViewGroup.MarginLayoutParams) {
                    int inset = UiDsl.dp(ctx, 16f);
                    ((ViewGroup.MarginLayoutParams) dlp).leftMargin = inset;
                    ((ViewGroup.MarginLayoutParams) dlp).rightMargin = inset;
                }
                dividerV.setLayoutParams(dlp);
            }
        }

        if (addAccV != null) {
            styleAddAccountRow(ctx, addAccV, theme);
        }
    }

    private static void detachEditAndHideNativeTitle(View root, View scrollV, TextView titleV, TextView editBtn) {
        if (editBtn != null && editBtn.getParent() instanceof ViewGroup) {
            ((ViewGroup) editBtn.getParent()).removeView(editBtn);
        }
        if (titleV == null) return;

        ViewParent tp = titleV.getParent();
        titleV.setVisibility(View.GONE);
        if (tp instanceof ViewGroup && tp != root && !isAncestor(tp, scrollV)) {
            // 隐藏整个原生标题行，防止退出管理态时 y.V(false) 把 titleV 重新设为 VISIBLE
            ((View) tp).setVisibility(View.GONE);
        } else {
            guardAlwaysGone(titleV);
        }
    }

    private static void guardAlwaysGone(final View v) {
        if (v == null || Boolean.TRUE.equals(v.getTag(TAG_KEY_TITLE_GUARD))) return;
        v.setTag(TAG_KEY_TITLE_GUARD, Boolean.TRUE);
        final ViewTreeObserver vto = v.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            if (v.getVisibility() != View.GONE) {
                v.setVisibility(View.GONE);
            }
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override
            public void onViewDetachedFromWindow(View view) {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else view.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                view.setTag(TAG_KEY_TITLE_GUARD, null);
                view.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private static void styleAddAccountRow(Context ctx, View addAccV, UiTheme theme) {
        addAccV.setBackground(DialogHeaderStyler.buildRowPressDrawable(ctx, theme, false, true));
        if (addAccV instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) addAccV;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c instanceof ImageView) {
                    ImageView iv = (ImageView) c;
                    iv.clearColorFilter();
                    iv.setBackground(null);
                    iv.setPadding(0, 0, 0, 0);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setImageDrawable(new PlusCircleDrawable(ctx, theme));
                } else if (c instanceof TextView && !(c instanceof Button)) {
                    ((TextView) c).setTextColor(theme.textPrimary);
                } else if (c instanceof ViewGroup) {
                    styleAddAccountNested(ctx, (ViewGroup) c, theme);
                }
            }
        }
    }

    private static void styleAddAccountNested(Context ctx, ViewGroup vg, UiTheme theme) {
        vg.setBackground(null);
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ImageView) {
                ImageView iv = (ImageView) c;
                iv.clearColorFilter();
                iv.setBackground(null);
                iv.setPadding(0, 0, 0, 0);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageDrawable(new PlusCircleDrawable(ctx, theme));
            } else if (c instanceof TextView && !(c instanceof Button)) {
                ((TextView) c).setTextColor(theme.textPrimary);
            } else if (c instanceof ViewGroup) {
                styleAddAccountNested(ctx, (ViewGroup) c, theme);
            }
        }
    }

    /**
     * 排除 BounceScrollView / RecyclerView 字段，定位 y 的真正根视图 T（0x7f0d17c5）。
     */
    private static View findRealContentRoot(View searchRoot, Dialog dialog) {
        View best = null;
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (!View.class.isAssignableFrom(f.getType())) continue;
                String tName = f.getType().getName();
                if (tName.endsWith("BounceScrollView")
                        || tName.endsWith("RecyclerView")
                        || tName.endsWith("QUSHalfScreenFloatingView")) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(dialog);
                    if (!(v instanceof ViewGroup)) continue;
                    ViewGroup vg = (ViewGroup) v;
                    if (LoginViewFinder.findViewByTypeSuffix(vg, "RecyclerView") == null) continue;
                    if (best == null || isAncestor(vg, best)) {
                        best = vg;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (best != null) return best;
        if (searchRoot != null && LoginViewFinder.findViewByTypeSuffix(searchRoot, "RecyclerView") != null) {
            return searchRoot;
        }
        return null;
    }

    private static View resolveViewByIdOrType(View root, int id, String suffix) {
        View byId = root.findViewById(id);
        if (byId != null) return byId;
        return LoginViewFinder.findViewByTypeSuffix(root, suffix);
    }

    private static TextView resolveTextViewById(View root, int id) {
        View v = root.findViewById(id);
        return (v instanceof TextView) ? (TextView) v : null;
    }

    private static TextView[] findHeaderTitleAndEditBtn(View root, View scrollV) {
        TextView[] out = new TextView[2];
        collectTopHeaderTexts(root, scrollV, out);
        return out;
    }

    private static void collectTopHeaderTexts(View v, View stopBranch, TextView[] out) {
        if (v == null || v == stopBranch || v.getClass().getName().endsWith("RecyclerView")) return;
        if (v instanceof TextView && !(v instanceof Button)) {
            TextView tv = (TextView) v;
            String s = LoginViewFinder.extractTextAnyVisibility(tv);
            if (tv.hasOnClickListeners() && out[1] == null && s.length() <= 6) {
                out[1] = tv;
            } else if (!tv.hasOnClickListeners() && out[0] == null && !s.isEmpty() && !s.contains("添加")) {
                out[0] = tv;
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTopHeaderTexts(vg.getChildAt(i), stopBranch, out);
            }
        }
    }

    private static ViewGroup resolveListCard(View root, View scrollV, View recyclerV) {
        View anchor = (scrollV != null) ? scrollV : recyclerV;
        if (anchor != null && anchor.getParent() instanceof ViewGroup && anchor.getParent() != root) {
            return (ViewGroup) anchor.getParent();
        }
        return null;
    }

    private static View[] findFooterDividerAndAddBtn(ViewGroup listCard, View scrollV) {
        View[] out = new View[2];
        if (listCard == null) return out;
        boolean passedScroll = (scrollV == null);
        for (int i = 0; i < listCard.getChildCount(); i++) {
            View c = listCard.getChildAt(i);
            if (c == scrollV) {
                passedScroll = true;
                continue;
            }
            if (!passedScroll) continue;
            if (c.hasOnClickListeners() && out[1] == null) {
                out[1] = c;
            } else if (!(c instanceof ViewGroup) && !c.hasOnClickListeners() && out[0] == null) {
                out[0] = c;
            }
        }
        return out;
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

    private static void replaceAccountListDivider(Context ctx, View recyclerView, UiTheme theme) {
        try {
            Drawable hairline = createInsetHairline(ctx, theme);
            boolean replaced = false;
            try {
                Method getCount = recyclerView.getClass().getMethod("getItemDecorationCount");
                Method getAt = recyclerView.getClass().getMethod("getItemDecorationAt", int.class);
                Object cntObj = getCount.invoke(recyclerView);
                int count = (cntObj instanceof Integer) ? (Integer) cntObj : 0;
                for (int i = 0; i < count; i++) {
                    Object deco = getAt.invoke(recyclerView, i);
                    if (deco != null && swapFirstDrawableField(deco, hairline)) {
                        replaced = true;
                    }
                }
            } catch (Throwable ignored) {}

            if (!replaced) {
                for (Class<?> cur = recyclerView.getClass(); cur != null && cur != ViewGroup.class; cur = cur.getSuperclass()) {
                    for (Field f : cur.getDeclaredFields()) {
                        if (List.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object listObj = f.get(recyclerView);
                            if (listObj instanceof List) {
                                for (Object item : (List<?>) listObj) {
                                    if (item != null && item.getClass().getName().contains(".relogin.dialog.")) {
                                        swapFirstDrawableField(item, hairline);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            try {
                recyclerView.getClass().getMethod("invalidateItemDecorations").invoke(recyclerView);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static boolean swapFirstDrawableField(Object target, Drawable replacement) {
        for (Class<?> cur = target.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (Drawable.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        f.set(target, replacement);
                        return true;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return false;
    }

    private static Drawable createInsetHairline(Context ctx, UiTheme theme) {
        GradientDrawable gd = UiDsl.hairlineDividerDrawable(theme);
        gd.setSize(-1, UiDsl.hairlinePx(ctx));
        int inset = UiDsl.dp(ctx, 16f);
        return new InsetDrawable(gd, inset, 0, inset, 0);
    }

    private static void attachAccountRowThemeSync(
            final Context ctx, final ViewGroup recyclerView, final View addAccV, final UiTheme theme) {
        for (int i = 0; i < recyclerView.getChildCount(); i++) {
            installAccountRowGuard(ctx, recyclerView, recyclerView.getChildAt(i), addAccV, theme);
        }
        recyclerView.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                installAccountRowGuard(ctx, recyclerView, child, addAccV, theme);
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        });
    }

    private static void installAccountRowGuard(
            final Context ctx,
            final ViewGroup recyclerView,
            final View row,
            final View addAccV,
            final UiTheme theme
    ) {
        if (!(row instanceof ViewGroup)) return;
        styleAccountRow(ctx, recyclerView, row, addAccV, theme, true);

        if (Boolean.TRUE.equals(row.getTag(TAG_KEY_ROW_GUARD))) {
            return;
        }
        row.setTag(TAG_KEY_ROW_GUARD, Boolean.TRUE);

        final ViewTreeObserver vto = row.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            styleAccountRow(ctx, recyclerView, row, addAccV, theme, false);
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                styleAccountRow(ctx, recyclerView, v, addAccV, theme, true);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                v.setTag(TAG_KEY_ROW_GUARD, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private static void styleAccountRow(
            Context ctx, ViewGroup recyclerView, View row, View addAccV, UiTheme theme, boolean force) {
        if (!(row instanceof ViewGroup)) return;

        int pos = getChildAdapterPosition(recyclerView, row);
        if (pos < 0) pos = recyclerView.indexOfChild(row);
        int count = getAdapterItemCount(recyclerView);
        if (count <= 0) count = Math.max(1, recyclerView.getChildCount());
        boolean addVisible = (addAccV != null && addAccV.getVisibility() == View.VISIBLE);
        boolean isFirst = (pos == 0);
        boolean isLast = (pos >= count - 1) && !addVisible;
        int stateKey = (pos << 16) ^ (count << 1) ^ (addVisible ? 1 : 0);

        Object expectedBg = row.getTag(TAG_KEY_ROW_BG);
        Object lastState = row.getTag(TAG_KEY_ROW_STATE);
        if (force || row.getBackground() != expectedBg
                || !(lastState instanceof Integer) || ((Integer) lastState) != stateKey) {
            Drawable rowBg = DialogHeaderStyler.buildRowPressDrawable(ctx, theme, isFirst, isLast);
            row.setTag(TAG_KEY_ROW_BG, rowBg);
            row.setTag(TAG_KEY_ROW_STATE, stateKey);
            row.setBackground(rowBg);
        }

        Object vh = getChildViewHolder(recyclerView, row);
        if (vh != null && styleFromViewHolder(ctx, vh, theme, force)) {
            return;
        }

        List<TextView> texts = new ArrayList<>();
        collectAccountRowTexts((ViewGroup) row, texts);
        for (int i = 0; i < texts.size(); i++) {
            TextView tv = texts.get(i);
            if (isSaturatedAccent(tv.getCurrentTextColor())) continue;
            int target = (i == 0) ? theme.textPrimary : theme.textSecondary;
            if (tv.getCurrentTextColor() != target) tv.setTextColor(target);
        }
    }

    private static boolean styleFromViewHolder(Context ctx, Object vh, UiTheme theme, boolean force) {
        HolderMethods hm = resolveHolderMethods(vh);
        if (hm == null) return false;
        try {
            View contentV = invokeView(hm.mContentView, vh);
            if (contentV != null && contentV.getBackground() != null) {
                contentV.setBackground(null);
            }

            View avatarV = invokeView(hm.mAvatar, vh);
            if (avatarV != null) {
                try {
                    avatarV.getClass().getMethod("setDrawAreaMode", int.class).invoke(avatarV, 0);
                } catch (Throwable ignored) {}
                try {
                    avatarV.getClass().getMethod("setEnableFrame", int.class, int.class).invoke(avatarV, 0, 0);
                } catch (Throwable ignored) {}
            }

            TextView nickTv = invokeCast(hm.mNickTv, vh, TextView.class);
            if (nickTv != null && nickTv.getCurrentTextColor() != theme.textPrimary) {
                nickTv.setTextColor(theme.textPrimary);
            }

            TextView uinTv = invokeCast(hm.mUinTv, vh, TextView.class);
            if (uinTv != null && uinTv.getCurrentTextColor() != theme.textSecondary) {
                uinTv.setTextColor(theme.textSecondary);
            }

            TextView noPwdTv = invokeCast(hm.mNoPwdTv, vh, TextView.class);
            if (noPwdTv != null && noPwdTv.getCurrentTextColor() != theme.textHint) {
                noPwdTv.setTextColor(theme.textHint);
            }

            ImageView checkIv = invokeCast(hm.mCheckIv, vh, ImageView.class);
            if (checkIv != null) {
                Object tag = checkIv.getTag(TAG_KEY_CHECK_ICON);
                if (force || !(tag instanceof Drawable) || checkIv.getDrawable() != tag) {
                    Drawable checkD = new CheckMarkDrawable(theme.accentTextColor, UiDsl.dp(ctx, 18f));
                    checkIv.clearColorFilter();
                    checkIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    checkIv.setImageDrawable(checkD);
                    checkIv.setTag(TAG_KEY_CHECK_ICON, checkD);
                }
            }

            ImageView minusIv = invokeCast(hm.mMinusIv, vh, ImageView.class);
            if (minusIv != null) {
                Object tag = minusIv.getTag(TAG_KEY_MINUS_ICON);
                if (force || !(tag instanceof Drawable) || minusIv.getDrawable() != tag) {
                    Drawable minusD = new MinusCircleDrawable(ctx, theme, UiDsl.dp(ctx, 22f));
                    minusIv.clearColorFilter();
                    minusIv.setBackground(null);
                    minusIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    minusIv.setImageDrawable(minusD);
                    minusIv.setTag(TAG_KEY_MINUS_ICON, minusD);
                }
            }

            Button clearBtn = invokeCast(hm.mClearPwdBtn, vh, Button.class);
            if (clearBtn != null) {
                Object tag = clearBtn.getTag(TAG_KEY_CLEAR_BTN_BG);
                if (force || !(tag instanceof Drawable) || clearBtn.getBackground() != tag) {
                    Drawable pillBg = buildClearPwdGlassPill(ctx, theme);
                    clearBtn.setBackground(pillBg);
                    clearBtn.setTag(TAG_KEY_CLEAR_BTN_BG, pillBg);
                }
                if (clearBtn.getCurrentTextColor() != theme.textPrimary) {
                    clearBtn.setTextColor(theme.textPrimary);
                }
            }

            TextView delTv = invokeCast(hm.mDeleteTv, vh, TextView.class);
            if (delTv != null) {
                Object tag = delTv.getTag(TAG_KEY_DEL_BTN_BG);
                if (force || !(tag instanceof Drawable) || delTv.getBackground() != tag) {
                    Drawable delBg = buildDangerDeleteBg(ctx, theme);
                    delTv.setBackground(delBg);
                    delTv.setTag(TAG_KEY_DEL_BTN_BG, delBg);
                }
                int targetDelText = theme.isNight ? Color.argb(245, 255, 240, 238) : Color.rgb(217, 48, 37);
                if (delTv.getCurrentTextColor() != targetDelText) {
                    delTv.setTextColor(targetDelText);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Drawable buildClearPwdGlassPill(Context ctx, UiTheme theme) {
        int normalFill = theme.isNight ? Color.argb(42, 255, 255, 255) : Color.argb(28, 24, 34, 52);
        int pressedFill = theme.isNight ? Color.argb(72, 255, 255, 255) : Color.argb(48, 24, 34, 52);

        GradientDrawable normal = UiDsl.roundedRect(ctx, normalFill, 999f, theme.glassEdgeColor, 0.9f);
        GradientDrawable pressed = UiDsl.roundedRect(ctx, pressedFill, 999f, theme.glassEdgeColor, 0.9f);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[0], normal);
        return sld;
    }

    private static Drawable buildDangerDeleteBg(Context ctx, UiTheme theme) {
        int normalFill = theme.isNight ? Color.argb(124, 232, 64, 54) : Color.argb(36, 232, 64, 54);
        int pressedFill = theme.isNight ? Color.argb(176, 255, 82, 70) : Color.argb(66, 232, 64, 54);
        int stroke = theme.isNight ? Color.argb(150, 255, 138, 128) : Color.argb(140, 224, 56, 48);

        GradientDrawable normal = UiDsl.roundedRect(ctx, normalFill, 12f, stroke, 0.9f);
        GradientDrawable pressed = UiDsl.roundedRect(ctx, pressedFill, 12f, stroke, 0.9f);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[0], normal);

        int insetH = UiDsl.dp(ctx, 8f);
        int insetV = UiDsl.dp(ctx, 12f);
        return new InsetDrawable(sld, insetH, insetV, insetH, insetV);
    }

    private static HolderMethods resolveHolderMethods(Object vh) {
        HolderMethods cached = sHolderMethods;
        if (cached != null) return cached;
        Class<?> clz = vh.getClass();
        if (!clz.getName().contains(".relogin.dialog.")) return null;
        try {
            HolderMethods hm = new HolderMethods();
            hm.mUinTv = clz.getMethod("n");
            hm.mAvatar = clz.getMethod("o");
            hm.mCheckIv = clz.getMethod("p");
            hm.mContentView = clz.getMethod("q");
            hm.mMinusIv = clz.getMethod("r");
            hm.mClearPwdBtn = clz.getMethod("s");
            hm.mNickTv = clz.getMethod("u");
            hm.mNoPwdTv = clz.getMethod("v");
            hm.mDeleteTv = clz.getMethod("w");
            sHolderMethods = hm;
            return hm;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View invokeView(Method m, Object target) {
        return invokeCast(m, target, View.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T invokeCast(Method m, Object target, Class<T> type) {
        if (m == null || target == null) return null;
        try {
            Object res = m.invoke(target);
            return type.isInstance(res) ? (T) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object getChildViewHolder(ViewGroup rv, View child) {
        try {
            Method m = rv.getClass().getMethod("getChildViewHolder", View.class);
            return m.invoke(rv, child);
        } catch (Throwable ignored) {
            return null;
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

    private static void collectAccountRowTexts(ViewGroup vg, List<TextView> out) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof Button) continue;
            if (c instanceof TextView) {
                TextView tv = (TextView) c;
                if (tv.getBackground() instanceof ColorDrawable) continue;
                out.add(tv);
            } else if (c instanceof ViewGroup && !c.getClass().getName().endsWith("QQProAvatarView")) {
                collectAccountRowTexts((ViewGroup) c, out);
            }
        }
    }

    private static boolean isSaturatedAccent(int color) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        return (max - min) > 45;
    }

    private static final class CheckMarkDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final int mSizePx;

        CheckMarkDrawable(int color, int sizePx) {
            this.mSizePx = Math.max(1, sizePx);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setColor(color);
        }

        @Override public int getIntrinsicWidth() { return mSizePx; }
        @Override public int getIntrinsicHeight() { return mSizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float ox = b.left + (w - s) * 0.5f;
            float oy = b.top + (h - s) * 0.5f;
            mPaint.setStrokeWidth(Math.max(2.4f, s * 0.135f));
            mPath.reset();
            mPath.moveTo(ox + s * 0.16f, oy + s * 0.52f);
            mPath.lineTo(ox + s * 0.40f, oy + s * 0.76f);
            mPath.lineTo(ox + s * 0.86f, oy + s * 0.26f);
            canvas.drawPath(mPath, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class MinusCircleDrawable extends Drawable {
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mSizePx;

        MinusCircleDrawable(Context ctx, UiTheme theme, int sizePx) {
            this.mSizePx = Math.max(1, sizePx);
            float edgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(theme.isNight ? Color.argb(92, 255, 76, 66) : Color.argb(36, 232, 64, 54));
            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeWidth(edgePx);
            mStrokePaint.setColor(theme.isNight ? Color.argb(150, 255, 138, 128) : Color.argb(140, 224, 56, 48));
            mBarPaint.setStyle(Paint.Style.STROKE);
            mBarPaint.setStrokeCap(Paint.Cap.ROUND);
            mBarPaint.setColor(theme.isNight ? Color.argb(245, 255, 240, 238) : Color.rgb(217, 48, 37));
        }

        @Override public int getIntrinsicWidth() { return mSizePx; }
        @Override public int getIntrinsicHeight() { return mSizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float r = s * 0.45f;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, r, mFillPaint);
            canvas.drawCircle(cx, cy, r - mStrokePaint.getStrokeWidth() * 0.5f, mStrokePaint);
            mBarPaint.setStrokeWidth(Math.max(2f, r * 0.20f));
            float halfBar = r * 0.44f;
            canvas.drawLine(cx - halfBar, cy, cx + halfBar, cy, mBarPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mFillPaint.setAlpha(alpha);
            mStrokePaint.setAlpha(alpha);
            mBarPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            mFillPaint.setColorFilter(cf);
            mStrokePaint.setColorFilter(cf);
            mBarPaint.setColorFilter(cf);
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
    
    private static final class PlusCircleDrawable extends Drawable {
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mPlusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        PlusCircleDrawable(Context ctx, UiTheme theme) {
            float edgePx = Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.9f);
            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(theme.isNight ? Color.argb(38, 255, 255, 255) : Color.argb(22, 24, 34, 52));
            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeWidth(edgePx);
            mStrokePaint.setColor(theme.glassEdgeColor);
            mPlusPaint.setStyle(Paint.Style.STROKE);
            mPlusPaint.setStrokeCap(Paint.Cap.ROUND);
            mPlusPaint.setColor(theme.textPrimary);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float r = s * 0.46f;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, r, mFillPaint);
            canvas.drawCircle(cx, cy, r - mStrokePaint.getStrokeWidth() * 0.5f, mStrokePaint);
            mPlusPaint.setStrokeWidth(Math.max(2f, r * 0.12f));
            float half = r * 0.40f;
            canvas.drawLine(cx - half, cy, cx + half, cy, mPlusPaint);
            canvas.drawLine(cx, cy - half, cx, cy + half, mPlusPaint);
        }

        @Override public void setAlpha(int alpha) { mFillPaint.setAlpha(alpha); mPlusPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mFillPaint.setColorFilter(cf); mPlusPaint.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}