package com.tencent.qqnt.patch.uiengine.login;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.ScreenGlassSheetDrawable;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 注册头像选择半屏弹窗 (com.tencent.mobileqq.register.avatar.h) 液态玻璃适配器。
 */
public final class RegisterAvatarDialogStyler {

    private static final String TAG = "RegAvatarDlg";
    private static final int TAG_LAYOUT_GUARD = 0x5A5A4002;

    private static final int FALLBACK_TITLE_TV = 0x7f0a6ab7;
    private static final int FALLBACK_RECYCLER = 0x7f0a6ab8;
    private static final int FALLBACK_LIST_WRAP = 0x7f0a6ab9;
    private static final int FALLBACK_CAMERA_BTN = 0x7f0a5056;
    private static final int FALLBACK_ALBUM_BTN = 0x7f0a5057;

    private RegisterAvatarDialogStyler() {}

    public static void onDialogShown(Object dialogObj) {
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
            View contentContainer = resolveContentContainer(dialog, floatingView);
            if (contentContainer == null) return;

            ViewGroup sheetPanel = resolveSheetPanel(floatingView, contentContainer);
            if (sheetPanel != null) {
                clearIntermediateBackgrounds(sheetPanel, contentContainer);
                sheetPanel.setBackground(new ScreenGlassSheetDrawable(ctx, sheetPanel, theme, "login", 24f));
                DialogHeaderStyler.attachLiveRefractionTracker(sheetPanel);
                installSheetPositionGuard(ctx, floatingView, sheetPanel);
                sheetPanel.post(sheetPanel::invalidate);
                sheetPanel.postDelayed(() -> ensureSheetBottomAligned(ctx, floatingView, sheetPanel), 380L);
            }

            contentContainer.setBackground(null);
            int navH = UiDsl.getNavigationBarHeight(ctx);
            int padBottom = Math.max(contentContainer.getPaddingBottom(), navH + UiDsl.dp(ctx, 14f));
            contentContainer.setPadding(
                    contentContainer.getPaddingLeft(),
                    contentContainer.getPaddingTop(),
                    contentContainer.getPaddingRight(),
                    padBottom);

            View titleV = contentContainer.findViewById(FALLBACK_TITLE_TV);
            if (titleV instanceof TextView) {
                TextView tv = (TextView) titleV;
                tv.setTextColor(theme.textPrimary);
                tv.getPaint().setFakeBoldText(true);
            }

            View listWrap = contentContainer.findViewById(FALLBACK_LIST_WRAP);
            if (listWrap != null) {
                listWrap.setBackground(null);
                if (listWrap instanceof ViewGroup) {
                    styleEmptyStateIfPresent((ViewGroup) listWrap, theme);
                }
            }

            View rv = contentContainer.findViewById(FALLBACK_RECYCLER);
            if (rv != null) {
                rv.setBackground(null);
            }

            styleBottomActionBtn(ctx, contentContainer.findViewById(FALLBACK_CAMERA_BTN), theme);
            styleBottomActionBtn(ctx, contentContainer.findViewById(FALLBACK_ALBUM_BTN), theme);
        } catch (Throwable t) {
            PLog.w(TAG, "美化头像选择弹窗异常，保留原版: " + t.getMessage());
        }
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
        // 若底边悬空高于容器底边（横转竖后旧坐标残留），重新贴底对齐
        if (currentBottom < floatH - UiDsl.dp(ctx, 6f)) {
            sheetPanel.setY(floatH - panelH);
            sheetPanel.invalidate();
        }
    }

    private static View resolveContentContainer(Dialog dialog, View floatingView) {
        for (Class<?> cur = dialog.getClass(); cur != null && cur != Dialog.class && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == View.class) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(dialog);
                        if (v instanceof View && ((View) v).findViewById(FALLBACK_RECYCLER) != null) {
                            return (View) v;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (floatingView != null) {
            View rv = floatingView.findViewById(FALLBACK_RECYCLER);
            if (rv != null) {
                ViewParent p = rv.getParent();
                while (p instanceof View) {
                    View pv = (View) p;
                    if (pv.findViewById(FALLBACK_CAMERA_BTN) != null) return pv;
                    p = p.getParent();
                }
            }
        }
        return null;
    }

    private static ViewGroup resolveSheetPanel(View floatingView, View contentContainer) {
        if (contentContainer == null) return null;
        if (!(floatingView instanceof ViewGroup)) {
            return (contentContainer.getParent() instanceof ViewGroup) ? (ViewGroup) contentContainer.getParent() : null;
        }
        View cur = contentContainer;
        while (cur.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) cur.getParent();
            if (parent == floatingView) {
                return (cur instanceof ViewGroup) ? (ViewGroup) cur : parent;
            }
            cur = parent;
        }
        return null;
    }

    private static void clearIntermediateBackgrounds(ViewGroup sheetPanel, View stopChild) {
        sheetPanel.setBackground(null);
        for (int i = 0; i < sheetPanel.getChildCount(); i++) {
            View c = sheetPanel.getChildAt(i);
            if (c == null || c == stopChild) continue;
            if (c instanceof ViewGroup) {
                c.setBackground(null);
                clearChildContainersRecursive((ViewGroup) c, stopChild);
            }
        }
    }

    private static void clearChildContainersRecursive(ViewGroup vg, View stopChild) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null || c == stopChild) continue;
            if (c instanceof ViewGroup) {
                c.setBackground(null);
                clearChildContainersRecursive((ViewGroup) c, stopChild);
            }
        }
    }

    private static void styleEmptyStateIfPresent(ViewGroup listWrap, UiTheme theme) {
        for (int i = 0; i < listWrap.getChildCount(); i++) {
            View c = listWrap.getChildAt(i);
            if (c != null && c.getClass().getName().endsWith("QUIEmptyState")) {
                c.setBackgroundColor(Color.TRANSPARENT);
                tintViewsRecursive(c, theme.textSecondary);
            }
        }
    }

    private static void styleBottomActionBtn(Context ctx, View btn, UiTheme theme) {
        if (btn == null) return;
        btn.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        tintViewsRecursive(btn, theme.textPrimary);
        PressMotion.attach(btn, PressMotion.SCALE_PILL);
        if (btn instanceof LinearLayout) {
            ((LinearLayout) btn).setClipChildren(false);
        }
    }

    private static void tintViewsRecursive(View v, int color) {
        if (v instanceof TextView) {
            ((TextView) v).setTextColor(color);
            return;
        }
        if (v instanceof ImageView) {
            ((ImageView) v).setColorFilter(color);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintViewsRecursive(vg.getChildAt(i), color);
            }
        }
    }
}