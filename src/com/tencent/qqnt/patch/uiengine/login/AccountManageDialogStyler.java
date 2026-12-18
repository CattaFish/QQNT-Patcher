package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 切换账号 / 账号管理弹窗液态玻璃适配器。
 */
final class AccountManageDialogStyler {

    private static final int TAG_KEY_ROW_GUARD = 0x5A5A2001;
    private static final int TAG_KEY_ROW_BG = 0x5A5A2002;

    private AccountManageDialogStyler() {}

    static void decorate(
            Context ctx,
            Dialog dialog,
            View searchRoot,
            View headerView,
            UiTheme theme
    ) {
        View root = findContentRoot(searchRoot, dialog);
        if (root == null) {
            if (headerView != null) {
                DialogHeaderStyler.decorateHeader(ctx, headerView, theme, "选择要登录的账号", null);
            }
            return;
        }

        View scrollV = LoginViewFinder.findViewByTypeSuffix(root, "BounceScrollView");
        View recyclerV = LoginViewFinder.findViewByTypeSuffix(root, "RecyclerView");

        TextView[] topTexts = findHeaderTitleAndEditBtn(root, scrollV);
        TextView titleV = topTexts[0];
        TextView editBtn = topTexts[1];

        String headerTitle = LoginViewFinder.extractTextAnyVisibility(titleV);
        if (headerTitle.isEmpty()) headerTitle = "选择要登录的账号";

        if (titleV != null) {
            ViewParent tp = titleV.getParent();
            if (tp instanceof ViewGroup && tp != root && !isAncestor(tp, scrollV)) {
                if (editBtn != null && editBtn.getParent() == tp) {
                    ((ViewGroup) tp).removeView(editBtn);
                }
                ((View) tp).setVisibility(View.GONE);
            } else {
                titleV.setVisibility(View.GONE);
                if (editBtn != null && editBtn.getParent() instanceof ViewGroup) {
                    ((ViewGroup) editBtn.getParent()).removeView(editBtn);
                }
            }
        } else if (editBtn != null && editBtn.getParent() instanceof ViewGroup) {
            ((ViewGroup) editBtn.getParent()).removeView(editBtn);
        }

        if (headerView != null) {
            DialogHeaderStyler.decorateHeader(ctx, headerView, theme, headerTitle, editBtn);
        }

        root.setBackground(null);
        int navH = UiDsl.getNavigationBarHeight(ctx);
        int padH = UiDsl.dp(ctx, 16f);
        root.setPadding(padH, UiDsl.dp(ctx, 14f), padH, navH + UiDsl.dp(ctx, 20f));

        ViewGroup listCard = resolveListCard(root, scrollV, recyclerV);
        if (listCard != null) {
            listCard.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
        }

        if (recyclerV instanceof ViewGroup) {
            replaceAccountListDivider(ctx, recyclerV, theme);
            attachAccountRowThemeSync(ctx, (ViewGroup) recyclerV, theme);
        }

        View[] footerPair = findFooterDividerAndAddBtn(listCard, scrollV);
        View dividerV = footerPair[0];
        View addAccV = footerPair[1];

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
            addAccV.setBackground(DialogHeaderStyler.buildRowPressDrawable(ctx, theme, false, true));
            if (addAccV instanceof ViewGroup) {
                tintPlainTexts((ViewGroup) addAccV, theme.textPrimary);
            }
        }
    }

    private static View findContentRoot(View searchRoot, Dialog dialog) {
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (View.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(dialog);
                        if (v instanceof View && LoginViewFinder.findViewByTypeSuffix((View) v, "RecyclerView") != null) {
                            return (View) v;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (searchRoot != null && LoginViewFinder.findViewByTypeSuffix(searchRoot, "RecyclerView") != null) {
            return searchRoot;
        }
        return null;
    }

    private static TextView[] findHeaderTitleAndEditBtn(View root, View scrollV) {
        TextView[] out = new TextView[2]; // [0]=title, [1]=editBtn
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
        View[] out = new View[2]; // [0]=divider, [1]=addAccountView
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

    private static void attachAccountRowThemeSync(final Context ctx, final ViewGroup recyclerView, final UiTheme theme) {
        for (int i = 0; i < recyclerView.getChildCount(); i++) {
            installAccountRowGuard(ctx, recyclerView, recyclerView.getChildAt(i), theme);
        }
        recyclerView.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                installAccountRowGuard(ctx, recyclerView, child, theme);
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        });
    }

    private static void installAccountRowGuard(
            final Context ctx,
            final ViewGroup recyclerView,
            final View row,
            final UiTheme theme
    ) {
        if (!(row instanceof ViewGroup)) return;
        styleAccountRow(ctx, recyclerView, row, theme);

        if (Boolean.TRUE.equals(row.getTag(TAG_KEY_ROW_GUARD))) {
            return;
        }
        row.setTag(TAG_KEY_ROW_GUARD, Boolean.TRUE);

        final ViewTreeObserver vto = row.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            Object expected = row.getTag(TAG_KEY_ROW_BG);
            if (expected != null && row.getBackground() != expected) {
                styleAccountRow(ctx, recyclerView, row, theme);
            }
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                styleAccountRow(ctx, recyclerView, v, theme);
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

    private static void styleAccountRow(Context ctx, ViewGroup recyclerView, View row, UiTheme theme) {
        if (!(row instanceof ViewGroup)) return;
        boolean isFirst = recyclerView.indexOfChild(row) == 0;
        Drawable rowBg = DialogHeaderStyler.buildRowPressDrawable(ctx, theme, isFirst, false);
        row.setTag(TAG_KEY_ROW_BG, rowBg);
        row.setBackground(rowBg);

        List<TextView> texts = new ArrayList<>();
        collectAccountRowTexts((ViewGroup) row, texts);
        for (int i = 0; i < texts.size(); i++) {
            TextView tv = texts.get(i);
            if (isSaturatedAccent(tv.getCurrentTextColor())) continue;
            tv.setTextColor(i == 0 ? theme.textPrimary : theme.textSecondary);
        }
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

    private static void tintPlainTexts(ViewGroup vg, int color) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof TextView && !(c instanceof Button)) {
                ((TextView) c).setTextColor(color);
            } else if (c instanceof ViewGroup) {
                tintPlainTexts((ViewGroup) c, color);
            }
        }
    }
}