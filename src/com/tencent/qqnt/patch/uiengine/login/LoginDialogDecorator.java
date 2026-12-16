package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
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

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 登录半屏弹窗 (LoginHalfScreenDialog) 统一调度器：
 * - 负责识别弹窗子类，并挂载透明窗口与液态玻璃面板
 * - 帮助 (dialog.f) 与其他登录方式 (dialog.r) 在此组装统一表单卡片
 * - 账号切换 (relogin.dialog.y) 委托给 AccountManageDialogStyler 处理
 */
public final class LoginDialogDecorator {

    private static final String TAG = "LoginDlgDeco";
    private static final int ID_ITEM_ICON = 0x7f0a0681;
    private static final int ID_ITEM_TEXT = 0x7f0a5bdb;

    private LoginDialogDecorator() {}

    public static void onDialogCreated(Object dialogObj) {
        if (!(dialogObj instanceof Dialog) || !CustomUiModule.isLoginUiActive()) return;
        final Dialog dialog = (Dialog) dialogObj;
        try {
            final Context ctx = dialog.getContext();
            if (ctx == null) return;
            final UiTheme theme = ThemeManager.loadActiveTheme(ctx);

            SystemBarsHelper.applyTransparentDialogWindow(dialog, theme.isNight);

            final View floatingView = DialogHeaderStyler.findFloatingView(dialog);
            final View headerView = DialogHeaderStyler.findHeaderView(dialog);
            final ViewGroup panelContainer = DialogHeaderStyler.resolvePanelContainer(headerView);

            if (panelContainer != null) {
                panelContainer.setBackground(new ScreenGlassSheetDrawable(ctx, panelContainer, theme, "login", 24f));
                DialogHeaderStyler.attachLiveRefractionTracker(panelContainer);
            }

            final String clsName = dialog.getClass().getName();
            final View searchRoot = (panelContainer != null) ? panelContainer : floatingView;

            if (clsName.endsWith(".relogin.dialog.y")) {
                AccountManageDialogStyler.decorate(ctx, dialog, searchRoot, headerView, theme);
                return;
            }

            boolean isHelpDialog = clsName.endsWith(".dialog.f");
            boolean isMoreLoginDialog = clsName.endsWith(".dialog.r");
            View dialogContent = findDialogContentView(dialog);

            String headerTitle = "";
            if (isHelpDialog) {
                headerTitle = "帮助";
            } else if (isMoreLoginDialog) {
                headerTitle = extractAndHideMoreLoginTitle(dialogContent, searchRoot);
            }

            if (headerView != null) {
                DialogHeaderStyler.decorateHeader(ctx, headerView, theme, headerTitle, null);
            }

            boolean decorated = (searchRoot != null) && decorateFormItemsCard(ctx, searchRoot, theme);
            if (!decorated && dialogContent != null) {
                decorated = decorateFormItemsCard(ctx, dialogContent, theme);
            }
            if (!decorated && searchRoot instanceof ViewGroup) {
                installSyncContentObserver(ctx, (ViewGroup) searchRoot, theme);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "美化半屏弹窗异常，保留原版: " + t.getMessage());
        }
    }

    private static String extractAndHideMoreLoginTitle(View dialogContent, View searchRoot) {
        View target = (dialogContent != null) ? dialogContent : searchRoot;
        if (target == null) return "其他登录方式";

        target.setBackground(null);
        target.setPadding(0, 0, 0, 0);

        TextView titleTv = findFirstNonFormItemTextView(target);
        if (titleTv != null) {
            CharSequence cs = titleTv.getText();
            String text = cs != null ? cs.toString().trim() : "";
            titleTv.setVisibility(View.GONE);
            if (!text.isEmpty()) return text;
        }
        return "其他登录方式";
    }

    private static TextView findFirstNonFormItemTextView(View v) {
        if (v == null || v.getClass().getName().endsWith("LoginFormItemRelativeLayout")) return null;
        if (v instanceof TextView) return (TextView) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findFirstNonFormItemTextView(vg.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static void installSyncContentObserver(final Context ctx, final ViewGroup root, final UiTheme theme) {
        final ViewGroup.OnHierarchyChangeListener listener = new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                if (decorateFormItemsCard(ctx, root, theme)) {
                    detachHierarchyListeners(root, this);
                } else if (child instanceof ViewGroup) {
                    attachHierarchyListeners((ViewGroup) child, this);
                }
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        };
        attachHierarchyListeners(root, listener);
    }

    private static void attachHierarchyListeners(ViewGroup vg, ViewGroup.OnHierarchyChangeListener l) {
        vg.setOnHierarchyChangeListener(l);
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ViewGroup) attachHierarchyListeners((ViewGroup) c, l);
        }
    }

    private static void detachHierarchyListeners(ViewGroup vg, ViewGroup.OnHierarchyChangeListener target) {
        vg.setOnHierarchyChangeListener(null);
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ViewGroup) detachHierarchyListeners((ViewGroup) c, target);
        }
    }

    private static boolean decorateFormItemsCard(Context ctx, View root, UiTheme theme) {
        List<ViewGroup> formItems = new ArrayList<>();
        collectFormItems(root, formItems);
        if (formItems.isEmpty()) return false;

        ViewParent parent = formItems.get(0).getParent();
        if (!(parent instanceof LinearLayout)) return false;
        LinearLayout listParent = (LinearLayout) parent;
        if (DialogHeaderStyler.TAG_DECORATED.equals(listParent.getTag())) return true;
        listParent.setTag(DialogHeaderStyler.TAG_DECORATED);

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
            item.setBackground(DialogHeaderStyler.buildRowPressDrawable(ctx, theme, i == 0, i == total - 1));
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
        return true;
    }

    private static View findDialogContentView(Dialog dialog) {
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (View.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(dialog);
                        if (v instanceof View && containsFormItem((View) v)) {
                            return (View) v;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static boolean containsFormItem(View v) {
        if (v == null) return false;
        if (v.getClass().getName().endsWith("LoginFormItemRelativeLayout")) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsFormItem(vg.getChildAt(i))) return true;
            }
        }
        return false;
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
}