package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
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
import com.tencent.qqnt.patch.uiengine.widget.GlassIcons;
import com.tencent.qqnt.patch.uiengine.widget.GlassSupport;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 切换账号 / 账号管理弹窗 (relogin/dialog/*) 液态玻璃适配器：
 * - 弹窗控件优先扫描 Dialog 子类自身字段 + 语义校验，兼容添加账号在 BounceScrollView 内/外两种布局
 * - ViewHolder 优先按运行时控件类型、包含关系与交互状态解析字段，免疫 getter 方法名混淆偏移
 * - 兼容 9.5.0 (l..u)、9.3.85 (m..v) 与旧版 (n..w) 方法映射作为二级兜底
 */
final class AccountManageDialogStyler {

    private static final float HEADER_TITLE_SIZE_SP = 18.5f;

    private static final int TAG_KEY_ROW_GUARD = 0x5A5A2001;
    private static final int TAG_KEY_ROW_BG = 0x5A5A2002;
    private static final int TAG_KEY_ROW_STATE = 0x5A5A2003;
    private static final int TAG_KEY_CHECK_ICON = 0x5A5A2004;
    private static final int TAG_KEY_MINUS_ICON = 0x5A5A2005;
    private static final int TAG_KEY_CLEAR_BTN_BG = 0x5A5A2006;
    private static final int TAG_KEY_DEL_BTN_BG = 0x5A5A2007;
    private static final int TAG_KEY_TITLE_GUARD = 0x5A5A2008;

    private static final class DialogViews {
        View scrollV;
        View recyclerV;
        TextView titleV;
        TextView editBtn;
        View addAccV;
        View dividerV;
    }

    private static final class HolderBinding {
        Field fUinTv;
        Field fAvatar;
        Field fCheckIv;
        Field fContentView;
        Field fMinusIv;
        Field fClearPwdBtn;
        Field fNickTv;
        Field fNoPwdTv;
        Field fDeleteTv;

        Method mUinTv;
        Method mAvatar;
        Method mCheckIv;
        Method mContentView;
        Method mMinusIv;
        Method mClearPwdBtn;
        Method mNickTv;
        Method mNoPwdTv;
        Method mDeleteTv;

        boolean useFields;
    }

    private static volatile String sCachedHolderClassName;
    private static volatile HolderBinding sCachedHolderBinding;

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

        DialogViews dv = resolveDialogViews(dialog, root, headerView);
        View scrollV = dv.scrollV;
        View recyclerV = dv.recyclerV;
        ViewGroup listCard = resolveListCard(root, scrollV, recyclerV);

        if (dv.titleV == null || dv.editBtn == null) {
            TextView[] fallbackTexts = findHeaderTitleAndEditBtn(root, scrollV, listCard, dv.addAccV);
            if (dv.titleV == null) dv.titleV = fallbackTexts[0];
            if (dv.editBtn == null) dv.editBtn = fallbackTexts[1];
        }

        if (dv.addAccV == null || dv.dividerV == null) {
            ViewGroup rvParent = (recyclerV != null && recyclerV.getParent() instanceof ViewGroup
                    && recyclerV.getParent() != root)
                    ? (ViewGroup) recyclerV.getParent() : null;
            if (rvParent != null && rvParent != listCard) {
                View[] innerPair = findFooterDividerAndAddBtn(rvParent, null, recyclerV);
                if (dv.dividerV == null) dv.dividerV = innerPair[0];
                if (dv.addAccV == null) dv.addAccV = innerPair[1];
            }
            if (dv.addAccV == null || dv.dividerV == null) {
                View[] footerPair = findFooterDividerAndAddBtn(listCard, scrollV, recyclerV);
                if (dv.dividerV == null) dv.dividerV = footerPair[0];
                if (dv.addAccV == null) dv.addAccV = footerPair[1];
            }
        }
        if (dv.addAccV == null) {
            dv.addAccV = findAddAccountFallback(root, headerView, recyclerV);
        }

        String headerTitle = LoginViewFinder.extractTextAnyVisibility(dv.titleV);
        if (headerTitle.isEmpty()) headerTitle = "选择要登录的账号";

        detachEditAndHideNativeTitle(root, scrollV, dv.titleV, dv.editBtn);

        if (headerView != null) {
            DialogHeaderStyler.decorateHeader(ctx, headerView, theme, headerTitle, dv.editBtn, HEADER_TITLE_SIZE_SP);
        }

        root.setBackground(null);
        int navH = UiDsl.getNavigationBarHeight(ctx);
        int padH = UiDsl.dp(ctx, 16f);
        root.setPadding(padH, UiDsl.dp(ctx, 14f), padH, navH + UiDsl.dp(ctx, 20f));

        if (listCard != null) {
            listCard.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
            try {
                listCard.setClipToOutline(true);
            } catch (Throwable ignored) {}
        }
        if (scrollV != null) {
            scrollV.setBackground(null);
        }

        if (recyclerV instanceof ViewGroup) {
            recyclerV.setBackgroundColor(Color.TRANSPARENT);
            replaceAccountListDivider(ctx, recyclerV, theme);
            attachAccountRowThemeSync(ctx, (ViewGroup) recyclerV, dv.addAccV, theme);
        }

        ViewGroup clearLimit = (listCard != null) ? listCard : (root instanceof ViewGroup ? (ViewGroup) root : null);
        if (dv.dividerV != null) {
            clearAncestorsUpTo(clearLimit, dv.dividerV);
            dv.dividerV.setBackground(UiDsl.hairlineDividerDrawable(theme));
            ViewGroup.LayoutParams dlp = dv.dividerV.getLayoutParams();
            if (dlp != null) {
                dlp.height = UiDsl.hairlinePx(ctx);
                if (dlp instanceof ViewGroup.MarginLayoutParams) {
                    int inset = UiDsl.dp(ctx, 16f);
                    ((ViewGroup.MarginLayoutParams) dlp).leftMargin = inset;
                    ((ViewGroup.MarginLayoutParams) dlp).rightMargin = inset;
                }
                dv.dividerV.setLayoutParams(dlp);
            }
        }

        if (dv.addAccV != null) {
            clearAncestorsUpTo(clearLimit, dv.addAccV);
            styleAddAccountRow(ctx, dv.addAccV, theme);
        }
    }

    private static DialogViews resolveDialogViews(Dialog dialog, View root, View headerView) {
        DialogViews dv = new DialogViews();
        List<TextView> textFields = new ArrayList<>();
        List<View> clickableGroupFields = new ArrayList<>();
        List<View> plainDividerFields = new ArrayList<>();

        for (Class<?> cur = dialog.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            String cn = cur.getName();
            if (cn.endsWith(".LoginHalfScreenDialog") || cn.endsWith(".QUICompatDialog") || "android.app.Dialog".equals(cn)) {
                break;
            }
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(dialog);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    if (v == root || v == headerView || isAncestor(headerView, v)) continue;

                    String tName = v.getClass().getName();
                    if (dv.scrollV == null && tName.endsWith("BounceScrollView")) {
                        dv.scrollV = v;
                    } else if (dv.recyclerV == null && tName.endsWith("RecyclerView")) {
                        dv.recyclerV = v;
                    } else if (v instanceof TextView && !(v instanceof Button)) {
                        textFields.add((TextView) v);
                    } else if (v instanceof ViewGroup && v.hasOnClickListeners()) {
                        clickableGroupFields.add(v);
                    } else if (!(v instanceof ViewGroup) && !(v instanceof ImageView) && !v.hasOnClickListeners()) {
                        plainDividerFields.add(v);
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (dv.scrollV == null) dv.scrollV = LoginViewFinder.findViewByTypeSuffix(root, "BounceScrollView");
        if (dv.recyclerV == null) dv.recyclerV = LoginViewFinder.findViewByTypeSuffix(root, "RecyclerView");

        ViewGroup listCard = resolveListCard(root, dv.scrollV, dv.recyclerV);

        for (View v : clickableGroupFields) {
            if (v == dv.scrollV || v == dv.recyclerV
                    || isAncestor(v, dv.recyclerV) || isAncestor(dv.recyclerV, v)) {
                continue;
            }
            if (containsTextKeyword(v, "添加")) {
                dv.addAccV = v;
                break;
            }
            if (dv.addAccV == null && (listCard == null || isAncestor(listCard, v))) {
                dv.addAccV = v;
            }
        }

        for (View v : plainDividerFields) {
            if (isAncestor(dv.recyclerV, v) || isAncestor(dv.addAccV, v)) continue;
            if (listCard != null && isAncestor(listCard, v)) {
                dv.dividerV = v;
                break;
            }
            if (dv.dividerV == null) dv.dividerV = v;
        }

        for (TextView tv : textFields) {
            if (isAncestor(dv.recyclerV, tv) || isAncestor(dv.addAccV, tv)) continue;
            String s = LoginViewFinder.extractTextAnyVisibility(tv);
            if (tv.hasOnClickListeners()) {
                if (dv.editBtn == null && (s.contains("管理") || s.contains("完成") || s.length() <= 6)) {
                    dv.editBtn = tv;
                }
            } else if (!s.isEmpty() && !s.contains("添加")) {
                if (dv.titleV == null || s.contains("选择") || s.contains("账号")) {
                    dv.titleV = tv;
                }
            }
        }
        return dv;
    }

    private static void clearAncestorsUpTo(ViewGroup ancestor, View target) {
        if (ancestor == null || target == null || !isAncestor(ancestor, target)) return;
        ViewParent p = target.getParent();
        while (p instanceof View && p != ancestor) {
            ((View) p).setBackground(null);
            p = p.getParent();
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
        int pL = addAccV.getPaddingLeft();
        int pT = addAccV.getPaddingTop();
        int pR = addAccV.getPaddingRight();
        int pB = addAccV.getPaddingBottom();
        addAccV.setBackground(DialogHeaderStyler.buildRowPressDrawable(ctx, theme, false, true));
        addAccV.setPadding(pL, pT, pR, pB);

        if (addAccV instanceof TextView && !(addAccV instanceof Button)) {
            ((TextView) addAccV).setTextColor(theme.textPrimary);
            return;
        }
        if (addAccV instanceof ViewGroup) {
            styleAddAccountNested(ctx, (ViewGroup) addAccV, theme, false);
        }
    }

    private static void styleAddAccountNested(Context ctx, ViewGroup vg, UiTheme theme, boolean clearSelfBg) {
        if (clearSelfBg) {
            vg.setBackground(null);
        }
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ImageView) {
                ImageView iv = (ImageView) c;
                iv.clearColorFilter();
                iv.setBackground(null);
                iv.setPadding(0, 0, 0, 0);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageDrawable(new GlassIcons.PlusCircleDrawable(ctx, theme, UiDsl.dp(ctx, 32f)));
            } else if (c instanceof TextView && !(c instanceof Button)) {
                ((TextView) c).setTextColor(theme.textPrimary);
            } else if (c instanceof ViewGroup) {
                styleAddAccountNested(ctx, (ViewGroup) c, theme, true);
            }
        }
    }

    private static View findRealContentRoot(View searchRoot, Dialog dialog) {
        View best = null;
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            String cn = cur.getName();
            if (cn.endsWith(".LoginHalfScreenDialog") || cn.endsWith(".QUICompatDialog") || "android.app.Dialog".equals(cn)) {
                break;
            }
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (!View.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(dialog);
                    if (!(v instanceof ViewGroup)) continue;
                    String tName = v.getClass().getName();
                    if (tName.endsWith("BounceScrollView")
                            || tName.endsWith("RecyclerView")
                            || tName.endsWith("QUSHalfScreenFloatingView")) {
                        continue;
                    }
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

    private static TextView[] findHeaderTitleAndEditBtn(View root, View scrollV, ViewGroup listCard, View addAccV) {
        TextView[] out = new TextView[2];
        collectTopHeaderTexts(root, scrollV, listCard, addAccV, out);
        return out;
    }

    private static void collectTopHeaderTexts(View v, View stop1, View stop2, View stop3, TextView[] out) {
        if (v == null || v == stop1 || v == stop2 || v == stop3
                || v.getClass().getName().endsWith("RecyclerView")) {
            return;
        }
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
                collectTopHeaderTexts(vg.getChildAt(i), stop1, stop2, stop3, out);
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

    private static View[] findFooterDividerAndAddBtn(ViewGroup listCard, View scrollV, View recyclerV) {
        View[] out = new View[2];
        if (listCard == null) return out;
        boolean passedScroll = (scrollV == null && recyclerV == null);
        for (int i = 0; i < listCard.getChildCount(); i++) {
            View c = listCard.getChildAt(i);
            if (c == scrollV || c == recyclerV || isAncestor(c, recyclerV)) {
                passedScroll = true;
                continue;
            }
            if (!passedScroll) continue;
            searchFooterRecursive(c, out);
        }
        return out;
    }

    private static void searchFooterRecursive(View v, View[] out) {
        if (v == null) return;
        if (v.hasOnClickListeners() && out[1] == null) {
            out[1] = v;
            return;
        }
        if (!(v instanceof ViewGroup) && !(v instanceof TextView) && !(v instanceof ImageView) && out[0] == null) {
            out[0] = v;
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                searchFooterRecursive(vg.getChildAt(i), out);
            }
        }
    }

    private static View findAddAccountFallback(View root, View headerView, View recyclerV) {
        if (!(root instanceof ViewGroup)) return null;
        return searchAddAccountRecursive((ViewGroup) root, headerView, recyclerV);
    }

    private static View searchAddAccountRecursive(ViewGroup vg, View headerView, View recyclerV) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null || c == headerView || c == recyclerV) continue;
            if (isAncestor(c, recyclerV)) {
                if (c instanceof ViewGroup) {
                    View hit = searchAddAccountRecursive((ViewGroup) c, headerView, recyclerV);
                    if (hit != null) return hit;
                }
                continue;
            }
            if (c.hasOnClickListeners() && containsTextKeyword(c, "添加")) {
                return c;
            }
            if (c instanceof ViewGroup) {
                View hit = searchAddAccountRecursive((ViewGroup) c, headerView, recyclerV);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static boolean containsTextKeyword(View v, String keyword) {
        if (v == null) return false;
        if (v instanceof TextView) {
            return LoginViewFinder.extractTextAnyVisibility((TextView) v).contains(keyword);
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsTextKeyword(vg.getChildAt(i), keyword)) return true;
            }
        }
        return false;
    }

    private static boolean isAncestor(Object candidate, View target) {
        if (!(candidate instanceof ViewParent) || target == null) return false;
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
        if (vh != null && styleFromViewHolder(ctx, vh, row, theme, force)) {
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

    private static boolean styleFromViewHolder(Context ctx, Object vh, View itemView, UiTheme theme, boolean force) {
        HolderBinding hb = resolveHolderBinding(vh, itemView);
        if (hb == null) return false;
        try {
            View contentV = hb.useFields ? readViewField(hb.fContentView, vh) : invokeView(hb.mContentView, vh);
            if (contentV != null && contentV.getBackground() != null) {
                contentV.setBackground(null);
            }

            View avatarV = hb.useFields ? readViewField(hb.fAvatar, vh) : invokeView(hb.mAvatar, vh);
            GlassSupport.normalizeAvatarView(avatarV);

            TextView nickTv = hb.useFields ? readCastField(hb.fNickTv, vh, TextView.class) : invokeCast(hb.mNickTv, vh, TextView.class);
            if (nickTv != null && nickTv.getCurrentTextColor() != theme.textPrimary) {
                nickTv.setTextColor(theme.textPrimary);
            }

            TextView uinTv = hb.useFields ? readCastField(hb.fUinTv, vh, TextView.class) : invokeCast(hb.mUinTv, vh, TextView.class);
            if (uinTv != null && uinTv.getCurrentTextColor() != theme.textSecondary) {
                uinTv.setTextColor(theme.textSecondary);
            }

            TextView noPwdTv = hb.useFields ? readCastField(hb.fNoPwdTv, vh, TextView.class) : invokeCast(hb.mNoPwdTv, vh, TextView.class);
            if (noPwdTv != null && noPwdTv.getCurrentTextColor() != theme.textHint) {
                noPwdTv.setTextColor(theme.textHint);
            }

            ImageView checkIv = hb.useFields ? readCastField(hb.fCheckIv, vh, ImageView.class) : invokeCast(hb.mCheckIv, vh, ImageView.class);
            if (checkIv != null) {
                Object tag = checkIv.getTag(TAG_KEY_CHECK_ICON);
                if (force || !(tag instanceof Drawable) || checkIv.getDrawable() != tag) {
                    Drawable checkD = new GlassIcons.CheckMarkDrawable(theme.accentTextColor, UiDsl.dp(ctx, 18f));
                    checkIv.clearColorFilter();
                    checkIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    checkIv.setImageDrawable(checkD);
                    checkIv.setTag(TAG_KEY_CHECK_ICON, checkD);
                }
            }

            ImageView minusIv = hb.useFields ? readCastField(hb.fMinusIv, vh, ImageView.class) : invokeCast(hb.mMinusIv, vh, ImageView.class);
            if (minusIv != null) {
                Object tag = minusIv.getTag(TAG_KEY_MINUS_ICON);
                if (force || !(tag instanceof Drawable) || minusIv.getDrawable() != tag) {
                    Drawable minusD = new GlassIcons.MinusCircleDrawable(ctx, theme, UiDsl.dp(ctx, 22f));
                    minusIv.clearColorFilter();
                    minusIv.setBackground(null);
                    minusIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    minusIv.setImageDrawable(minusD);
                    minusIv.setTag(TAG_KEY_MINUS_ICON, minusD);
                }
            }

            Button clearBtn = hb.useFields ? readCastField(hb.fClearPwdBtn, vh, Button.class) : invokeCast(hb.mClearPwdBtn, vh, Button.class);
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

            TextView delTv = hb.useFields ? readCastField(hb.fDeleteTv, vh, TextView.class) : invokeCast(hb.mDeleteTv, vh, TextView.class);
            if (delTv != null) {
                Object tag = delTv.getTag(TAG_KEY_DEL_BTN_BG);
                if (force || !(tag instanceof Drawable) || delTv.getBackground() != tag) {
                    Drawable delBg = buildDangerDeleteBg(ctx, theme);
                    delTv.setBackground(delBg);
                    delTv.setTag(TAG_KEY_DEL_BTN_BG, delBg);
                }
                int targetDelText = theme.isNight ? Color.argb(245, 255, 240, 238) : theme.dangerColor;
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
        int dc = theme.dangerColor;
        int r = Color.red(dc);
        int g = Color.green(dc);
        int b = Color.blue(dc);
        int normalFill = Color.argb(theme.isNight ? 124 : 36, r, g, b);
        int pressedFill = Color.argb(theme.isNight ? 176 : 66,
                Math.min(255, r + 20), Math.min(255, g + 18), Math.min(255, b + 16));
        int stroke = Color.argb(theme.isNight ? 150 : 140,
                Math.min(255, r + 23), Math.min(255, g + 74), Math.min(255, b + 74));

        GradientDrawable normal = UiDsl.roundedRect(ctx, normalFill, 12f, stroke, 0.9f);
        GradientDrawable pressed = UiDsl.roundedRect(ctx, pressedFill, 12f, stroke, 0.9f);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[0], normal);

        int insetH = UiDsl.dp(ctx, 8f);
        int insetV = UiDsl.dp(ctx, 12f);
        return new InsetDrawable(sld, insetH, insetV, insetH, insetV);
    }

    private static HolderBinding resolveHolderBinding(Object vh, View itemView) {
        Class<?> clz = vh.getClass();
        String clsName = clz.getName();
        if (clsName.equals(sCachedHolderClassName) && sCachedHolderBinding != null) {
            return sCachedHolderBinding;
        }
        if (!clsName.contains(".relogin.dialog.")) return null;

        HolderBinding hb = resolveHolderByFields(clz, vh, itemView);
        if (hb == null) {
            hb = tryBindHolderMethods(clz, "l", "m", "n", "o", "p", "q", "s", "t", "u");
            if (hb == null) {
                hb = tryBindHolderMethods(clz, "m", "n", "o", "p", "q", "r", "t", "u", "v");
            }
            if (hb == null) {
                hb = tryBindHolderMethods(clz, "n", "o", "p", "q", "r", "s", "u", "v", "w");
            }
        }
        if (hb != null) {
            sCachedHolderClassName = clsName;
            sCachedHolderBinding = hb;
        }
        return hb;
    }

    private static HolderBinding resolveHolderByFields(Class<?> clz, Object vh, View itemView) {
        Field fAvatar = null;
        View avatarV = null;
        Field fClearBtn = null;
        View clearBtnV = null;

        List<Field> groupFields = new ArrayList<>();
        List<View> groupViews = new ArrayList<>();
        List<Field> imageFields = new ArrayList<>();
        List<ImageView> imageViews = new ArrayList<>();
        List<Field> textFields = new ArrayList<>();
        List<TextView> textViews = new ArrayList<>();

        for (Field f : clz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (!View.class.isAssignableFrom(f.getType())) continue;
            try {
                f.setAccessible(true);
                Object val = f.get(vh);
                if (!(val instanceof View)) continue;
                View v = (View) val;
                if (v == itemView) continue;

                String rtName = v.getClass().getName();
                if (fAvatar == null && rtName.endsWith("QQProAvatarView")) {
                    fAvatar = f;
                    avatarV = v;
                } else if (fClearBtn == null && v instanceof Button) {
                    fClearBtn = f;
                    clearBtnV = v;
                } else if (v instanceof ImageView) {
                    imageFields.add(f);
                    imageViews.add((ImageView) v);
                } else if (v instanceof TextView) {
                    textFields.add(f);
                    textViews.add((TextView) v);
                } else if (v instanceof ViewGroup) {
                    groupFields.add(f);
                    groupViews.add(v);
                }
            } catch (Throwable ignored) {}
        }

        if (fAvatar == null || fClearBtn == null || imageFields.size() < 2 || textFields.size() < 3) {
            return null;
        }

        Field fContent = null;
        View contentV = null;
        Field fRightAction = null;
        View rightActionV = null;
        for (int i = 0; i < groupFields.size(); i++) {
            View gv = groupViews.get(i);
            if (isAncestor(gv, avatarV)) {
                if (contentV == null || isAncestor(gv, contentV)) {
                    fContent = groupFields.get(i);
                    contentV = gv;
                }
            } else if (isAncestor(gv, clearBtnV)) {
                if (rightActionV == null || isAncestor(rightActionV, gv)) {
                    fRightAction = groupFields.get(i);
                    rightActionV = gv;
                }
            }
        }
        if (fContent == null) return null;

        Field fDelete = null;
        Field fNoPwd = null;
        List<Field> mainTextFields = new ArrayList<>();
        List<TextView> mainTextViews = new ArrayList<>();

        for (int i = 0; i < textFields.size(); i++) {
            Field tf = textFields.get(i);
            TextView tv = textViews.get(i);
            boolean insideContent = isAncestor(contentV, tv);
            boolean insideRight = (rightActionV != null && isAncestor(rightActionV, tv))
                    || (tv.getParent() == clearBtnV.getParent());
            String txt = LoginViewFinder.extractTextAnyVisibility(tv);

            if (fDelete == null && (tv.hasOnClickListeners() || !insideContent || "删除".equals(txt))) {
                fDelete = tf;
            } else if (fNoPwd == null && insideRight) {
                fNoPwd = tf;
            } else {
                mainTextFields.add(tf);
                mainTextViews.add(tv);
            }
        }
        if (fDelete == null || mainTextFields.size() < 2) {
            return null;
        }

        Field fNick = mainTextFields.get(0);
        Field fUin = mainTextFields.get(1);
        TextView tv0 = mainTextViews.get(0);
        TextView tv1 = mainTextViews.get(1);
        if (Math.abs(tv0.getTextSize() - tv1.getTextSize()) > 0.5f) {
            if (tv1.getTextSize() > tv0.getTextSize()) {
                fNick = mainTextFields.get(1);
                fUin = mainTextFields.get(0);
            }
        } else if (tv0.getTop() != tv1.getTop()) {
            if (tv1.getTop() < tv0.getTop()) {
                fNick = mainTextFields.get(1);
                fUin = mainTextFields.get(0);
            }
        } else {
            boolean d0 = isDigitsOrMasked(LoginViewFinder.extractTextAnyVisibility(tv0));
            boolean d1 = isDigitsOrMasked(LoginViewFinder.extractTextAnyVisibility(tv1));
            if (d0 && !d1) {
                fNick = mainTextFields.get(1);
                fUin = mainTextFields.get(0);
            }
        }

        Field fMinus = null;
        Field fCheck = null;
        boolean editing = (rightActionV != null && rightActionV.getVisibility() == View.VISIBLE);
        if (imageFields.size() == 2) {
            ImageView iv0 = imageViews.get(0);
            ImageView iv1 = imageViews.get(1);
            boolean in0 = isAncestor(contentV, iv0);
            boolean in1 = isAncestor(contentV, iv1);

            if (!in0 && in1) {
                fMinus = imageFields.get(0);
                fCheck = imageFields.get(1);
            } else if (in0 && !in1) {
                fMinus = imageFields.get(1);
                fCheck = imageFields.get(0);
            } else if (iv0.hasOnClickListeners() != iv1.hasOnClickListeners()) {
                fMinus = iv0.hasOnClickListeners() ? imageFields.get(0) : imageFields.get(1);
                fCheck = iv0.hasOnClickListeners() ? imageFields.get(1) : imageFields.get(0);
            } else if (editing) {
                if (iv0.getVisibility() == View.VISIBLE && iv1.getVisibility() == View.GONE) {
                    fMinus = imageFields.get(0);
                    fCheck = imageFields.get(1);
                } else if (iv1.getVisibility() == View.VISIBLE && iv0.getVisibility() == View.GONE) {
                    fMinus = imageFields.get(1);
                    fCheck = imageFields.get(0);
                }
            } else {
                if (iv0.getVisibility() == View.GONE && iv1.getVisibility() != View.GONE) {
                    fMinus = imageFields.get(0);
                    fCheck = imageFields.get(1);
                } else if (iv1.getVisibility() == View.GONE && iv0.getVisibility() != View.GONE) {
                    fMinus = imageFields.get(1);
                    fCheck = imageFields.get(0);
                }
            }
        }
        if (fMinus == null || fCheck == null) {
            return null;
        }

        HolderBinding hb = new HolderBinding();
        hb.useFields = true;
        hb.fContentView = fContent;
        hb.fAvatar = fAvatar;
        hb.fClearPwdBtn = fClearBtn;
        hb.fDeleteTv = fDelete;
        hb.fNoPwdTv = fNoPwd;
        hb.fNickTv = fNick;
        hb.fUinTv = fUin;
        hb.fMinusIv = fMinus;
        hb.fCheckIv = fCheck;
        return hb;
    }

    private static boolean isDigitsOrMasked(String s) {
        if (s == null || s.isEmpty()) return false;
        boolean hasDigit = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') hasDigit = true;
            else if (c != '*' && c != ' ') return false;
        }
        return hasDigit;
    }

    private static HolderBinding tryBindHolderMethods(
            Class<?> clz,
            String uinTv, String avatar, String checkIv, String contentView,
            String minusIv, String clearPwdBtn, String nickTv, String noPwdTv, String deleteTv
    ) {
        try {
            Method mUin = clz.getMethod(uinTv);
            Method mAvatar = clz.getMethod(avatar);
            Method mCheck = clz.getMethod(checkIv);
            Method mContent = clz.getMethod(contentView);
            Method mMinus = clz.getMethod(minusIv);
            Method mClear = clz.getMethod(clearPwdBtn);
            Method mNick = clz.getMethod(nickTv);
            Method mNoPwd = clz.getMethod(noPwdTv);
            Method mDel = clz.getMethod(deleteTv);

            if (!mAvatar.getReturnType().getName().endsWith("QQProAvatarView")) return null;
            if (!Button.class.isAssignableFrom(mClear.getReturnType())) return null;
            if (!TextView.class.isAssignableFrom(mDel.getReturnType())) return null;
            if (!TextView.class.isAssignableFrom(mNick.getReturnType())) return null;
            if (!TextView.class.isAssignableFrom(mUin.getReturnType())) return null;
            if (!ImageView.class.isAssignableFrom(mCheck.getReturnType())) return null;
            if (!ImageView.class.isAssignableFrom(mMinus.getReturnType())) return null;

            HolderBinding hb = new HolderBinding();
            hb.useFields = false;
            hb.mUinTv = mUin;
            hb.mAvatar = mAvatar;
            hb.mCheckIv = mCheck;
            hb.mContentView = mContent;
            hb.mMinusIv = mMinus;
            hb.mClearPwdBtn = mClear;
            hb.mNickTv = mNick;
            hb.mNoPwdTv = mNoPwd;
            hb.mDeleteTv = mDel;
            return hb;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View readViewField(Field f, Object target) {
        return readCastField(f, target, View.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T readCastField(Field f, Object target, Class<T> type) {
        if (f == null || target == null) return null;
        try {
            Object res = f.get(target);
            return type.isInstance(res) ? (T) res : null;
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
}