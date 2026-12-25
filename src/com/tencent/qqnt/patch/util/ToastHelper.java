package com.tencent.qqnt.patch.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

public class ToastHelper {
    private static final String TAG = "ToastHelper";
    private static final String CLS_QQ_TOAST = "com.tencent.mobileqq.widget.QQToast";

    public static final int ICON_NONE = -1;
    public static final int ICON_DEFAULT = 0;
    public static final int ICON_ERROR = 1;
    public static final int ICON_SUCCESS = 2;
    public static final int ICON_SEND_SUCCESS = 3;
    public static final int ICON_DELETE_SUCCESS = 4;
    public static final int ICON_FAVORITE_SUCCESS = 5;
    public static final int ICON_VOLUME_UP = 6;

    public static final int LENGTH_SHORT = 0;
    public static final int LENGTH_LONG = 1;

    private static final int MAX_LINES = 4;
    private static final float MAX_WIDTH_SCALE = 1.6f;
    private static final float MAX_SCREEN_WIDTH_RATIO = 0.72f;
    private static final float VERTICAL_PADDING_RATIO = 9f / 44f; // 对齐原 44dp 高度的等比上下内边距

    private static final class ToastReflect {
        final Method makeText;
        final Method create;
        final Method show;

        ToastReflect(Method makeText, Method create, Method show) {
            this.makeText = makeText;
            this.create = create;
            this.show = show;
        }
    }

    private static final class ToastViewIds {
        final int blurWrapperId;
        final int containerId;
        final int tvPlainTextId;

        ToastViewIds(int blurWrapperId, int containerId, int tvPlainTextId) {
            this.blurWrapperId = blurWrapperId;
            this.containerId = containerId;
            this.tvPlainTextId = tvPlainTextId;
        }
    }

    private static volatile ToastReflect sReflect;
    private static volatile ToastViewIds sViewIds;
    private static WeakReference<Toast> sLastToastRef;
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    public static void show(Context context, CharSequence text) {
        show(context, ICON_DEFAULT, text, LENGTH_SHORT);
    }

    public static void showSuccess(Context context, CharSequence text) {
        show(context, ICON_SUCCESS, text, LENGTH_SHORT);
    }

    public static void showError(Context context, CharSequence text) {
        show(context, ICON_ERROR, text, LENGTH_SHORT);
    }

    public static void show(Context context, int iconType, CharSequence text) {
        show(context, iconType, text, LENGTH_SHORT);
    }

    public static void show(Context context, int iconType, CharSequence text, int duration) {
        if (context == null || text == null) return;

        final Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        final int safeDuration = (duration == LENGTH_LONG) ? LENGTH_LONG : LENGTH_SHORT;

        Runnable task = () -> {
            cancelLastToast();
            Toast shown = showNativeQQToast(appCtx, iconType, text, safeDuration);
            if (shown == null) {
                shown = showSystemToast(appCtx, text, safeDuration);
            }
            if (shown != null) {
                sLastToastRef = new WeakReference<>(shown);
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            sMainHandler.post(task);
        }
    }

    private static void cancelLastToast() {
        WeakReference<Toast> ref = sLastToastRef;
        sLastToastRef = null;
        if (ref == null) return;
        Toast last = ref.get();
        if (last != null) {
            try {
                last.cancel();
            } catch (Throwable ignored) {}
        }
    }

    private static Toast showNativeQQToast(Context appCtx, int iconType, CharSequence text, int duration) {
        try {
            ToastReflect reflect = resolveReflect(appCtx);
            Object qqToast = reflect.makeText.invoke(null, appCtx, iconType, text, duration);
            if (qqToast == null) return null;

            if (reflect.create != null) {
                Object toastObj = reflect.create.invoke(qqToast, 0);
                if (toastObj instanceof Toast) {
                    Toast toast = (Toast) toastObj;
                    relaxToastLayoutLimit(appCtx, toast);
                    toast.show();
                    return toast;
                }
            }

            Object result = reflect.show.invoke(qqToast);
            return (result instanceof Toast) ? (Toast) result : null;
        } catch (Throwable t) {
            PLog.once(TAG, "qqtoast_fallback", "QQToast 调用失败，回退系统 Toast: " + t.getMessage());
            return null;
        }
    }

    /**
     * 突破 QQToast 默认 256dp 宽度、单行省略以及 blur_wrapper/toast_content_container 固定 44dp 高度限制；
     * 仅修改当前 Toast 实例，不影响宿主 QQ 原有提示。
     */
    private static void relaxToastLayoutLimit(Context appCtx, Toast toast) {
        try {
            View root = toast.getView();
            if (root == null) return;

            ToastViewIds ids = resolveViewIds(appCtx);
            TextView tv = findByIdOrType(root, ids.tvPlainTextId, TextView.class);
            if (tv == null) {
                tv = findFirstTextView(root);
            }
            if (tv == null) return;

            View container = (ids.containerId > 0) ? root.findViewById(ids.containerId) : null;
            if (container == null && tv.getParent() instanceof ViewGroup) {
                View p = (View) tv.getParent();
                if (p != root) container = p;
            }

            View blurWrapper = (ids.blurWrapperId > 0) ? root.findViewById(ids.blurWrapperId) : null;
            if (blurWrapper == null && container != null && container.getParent() instanceof ViewGroup) {
                View gp = (View) container.getParent();
                if (gp != root) blurWrapper = gp;
            }

            // 1. 解除外层 blur_wrapper 与内层 toast_content_container 的固定 44dp 高度，保留原高度作为 minHeight
            relaxFixedHeight(blurWrapper, false, appCtx);
            relaxFixedHeight(container, true, appCtx);

            // 2. 放宽 TextView 最大宽度（沿用 QQ 已缩放好的 maxWidth 基准，兼容平板/自定义 DPI）
            int curMaxW = tv.getMaxWidth();
            int screenW = appCtx.getResources().getDisplayMetrics().widthPixels;
            if (screenW > 0 && curMaxW > 0 && curMaxW < screenW) {
                int safeMaxW = Math.min(
                        (int) (curMaxW * MAX_WIDTH_SCALE),
                        (int) (screenW * MAX_SCREEN_WIDTH_RATIO)
                );
                if (safeMaxW > curMaxW) {
                    tv.setMaxWidth(safeMaxW);
                }
            }

            // 3. 按正确顺序解除单行并允许最多 4 行自动换行
            tv.setSingleLine(false);
            tv.setMaxLines(MAX_LINES);
            tv.setEllipsize(TextUtils.TruncateAt.END);
        } catch (Throwable ignored) {}
    }

    private static void relaxFixedHeight(View view, boolean ensureVerticalPadding, Context appCtx) {
        if (view == null) return;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null || lp.height <= 0) return;

        int origHeight = lp.height;
        view.setMinimumHeight(origHeight);
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        view.setLayoutParams(lp);

        if (ensureVerticalPadding && view.getPaddingTop() == 0 && view.getPaddingBottom() == 0) {
            int padV = Math.round(origHeight * VERTICAL_PADDING_RATIO);
            if (padV <= 0) {
                padV = Math.round(9f * appCtx.getResources().getDisplayMetrics().density);
            }
            view.setPadding(view.getPaddingLeft(), padV, view.getPaddingRight(), padV);
        }
    }

    private static ToastViewIds resolveViewIds(Context appCtx) {
        ToastViewIds cached = sViewIds;
        if (cached != null) return cached;

        int blurId = 0;
        int containerId = 0;
        int tvId = 0;
        try {
            String pkg = appCtx.getPackageName();
            blurId = appCtx.getResources().getIdentifier("blur_wrapper", "id", pkg);
            containerId = appCtx.getResources().getIdentifier("toast_content_container", "id", pkg);
            tvId = appCtx.getResources().getIdentifier("tv_plain_text", "id", pkg);
        } catch (Throwable ignored) {}

        ToastViewIds created = new ToastViewIds(blurId, containerId, tvId);
        sViewIds = created;
        return created;
    }

    @SuppressWarnings("unchecked")
    private static <T extends View> T findByIdOrType(View root, int id, Class<T> type) {
        if (id <= 0) return null;
        View v = root.findViewById(id);
        return type.isInstance(v) ? (T) v : null;
    }

    private static TextView findFirstTextView(View view) {
        if (view instanceof TextView) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                TextView found = findFirstTextView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Toast showSystemToast(Context appCtx, CharSequence text, int duration) {
        try {
            int sysDuration = (duration == LENGTH_LONG) ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT;
            Toast toast = Toast.makeText(appCtx, text, sysDuration);
            toast.show();
            return toast;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ToastReflect resolveReflect(Context context) throws Exception {
        ToastReflect cached = sReflect;
        if (cached != null) return cached;

        ClassLoader cl = context.getClassLoader();
        if (cl == null) cl = ToastHelper.class.getClassLoader();

        Class<?> cls = Class.forName(CLS_QQ_TOAST, false, cl);
        Method makeText = cls.getMethod("makeText", Context.class, int.class, CharSequence.class, int.class);
        Method create = null;
        try {
            create = cls.getMethod("create", int.class);
        } catch (NoSuchMethodException ignored) {}
        Method show = cls.getMethod("show");

        ToastReflect created = new ToastReflect(makeText, create, show);
        sReflect = created;
        return created;
    }
}