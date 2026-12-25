package com.tencent.qqnt.patch.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Button;

import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 原生 QQCustomDialog 调用封装（反射失败时自动回退系统 AlertDialog）。
 * 自动兼容宿主默认主题以及 custom_ui 对 QQCustomDialog 的样式处理。
 */
public final class NativeDialogHelper {

    private static final String TAG = "NativeDialogHelper";
    private static final String CLS_DIALOG_UTIL = "com.tencent.mobileqq.utils.DialogUtil";
    private static final int TYPE_ALERT_DIALOG = 230; // DialogUtil.ALERT_DIALOG (0xe6)

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static volatile DialogReflect sReflect;

    private static final class DialogReflect {
        final Class<?> dialogClass;
        final Method createCustomDialog;
        final Method setTitle;
        final Method setMessage;
        final Method setNegativeButton;
        final Method setNegativeButtonWithColor;
        final Method setPositiveButton;
        final Method setPositiveButtonWithColor;
        final Method setItems;

        DialogReflect(
                Class<?> dialogClass,
                Method createCustomDialog,
                Method setTitle,
                Method setMessage,
                Method setNegativeButton,
                Method setNegativeButtonWithColor,
                Method setPositiveButton,
                Method setPositiveButtonWithColor,
                Method setItems
        ) {
            this.dialogClass = dialogClass;
            this.createCustomDialog = createCustomDialog;
            this.setTitle = setTitle;
            this.setMessage = setMessage;
            this.setNegativeButton = setNegativeButton;
            this.setNegativeButtonWithColor = setNegativeButtonWithColor;
            this.setPositiveButton = setPositiveButton;
            this.setPositiveButtonWithColor = setPositiveButtonWithColor;
            this.setItems = setItems;
        }
    }

    private NativeDialogHelper() {}

    /**
     * 双按钮确认弹窗（默认按钮："取消" / "确定"）。
     */
    public static Dialog showConfirm(
            Activity activity,
            String title,
            CharSequence message,
            Runnable onConfirm
    ) {
        return showConfirm(activity, title, message, "取消", "确定", 0, true, null, onConfirm);
    }

    /**
     * 双按钮确认弹窗（自定义按钮文案与取消/确认回调）。
     */
    public static Dialog showConfirm(
            Activity activity,
            String title,
            CharSequence message,
            String negativeText,
            String positiveText,
            Runnable onNegative,
            Runnable onPositive
    ) {
        return showConfirm(activity, title, message, negativeText, positiveText, 0, true, onNegative, onPositive);
    }

    /**
     * 双按钮确认弹窗（支持危险按钮色值，positiveColor 传 0 保持宿主默认色；
     * negativeText 为空时退化为单按钮弹窗）。
     */
    public static Dialog showConfirm(
            Activity activity,
            String title,
            CharSequence message,
            String negativeText,
            String positiveText,
            int positiveColor,
            boolean cancelable,
            Runnable onNegative,
            Runnable onPositive
    ) {
        if (!isActivityAlive(activity)) return null;

        final String safePositiveText = TextUtils.isEmpty(positiveText) ? "确定" : positiveText;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return createAndShowConfirm(activity, title, message, negativeText,
                    safePositiveText, positiveColor, cancelable, onNegative, onPositive);
        }
        sMainHandler.post(() -> {
            if (!isActivityAlive(activity)) return;
            createAndShowConfirm(activity, title, message, negativeText,
                    safePositiveText, positiveColor, cancelable, onNegative, onPositive);
        });
        return null;
    }

    /**
     * 单按钮提示弹窗（默认按钮："我知道了"）。
     */
    public static Dialog showAlert(Activity activity, String title, CharSequence message) {
        return showAlert(activity, title, message, "我知道了", null);
    }

    /**
     * 单按钮提示弹窗。
     */
    public static Dialog showAlert(
            Activity activity,
            String title,
            CharSequence message,
            String positiveText,
            Runnable onClose
    ) {
        return showConfirm(activity, title, message, null, positiveText, 0, true, null, onClose);
    }

    /**
     * 列表选择弹窗。
     */
    public static Dialog showItems(
            Activity activity,
            String title,
            String[] items,
            DialogInterface.OnClickListener onItemClick
    ) {
        if (!isActivityAlive(activity) || items == null || items.length == 0) return null;

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return createAndShowItems(activity, title, items, onItemClick);
        }
        sMainHandler.post(() -> {
            if (!isActivityAlive(activity)) return;
            createAndShowItems(activity, title, items, onItemClick);
        });
        return null;
    }

    private static Dialog createAndShowConfirm(
            Activity activity,
            String title,
            CharSequence message,
            String negativeText,
            String positiveText,
            int positiveColor,
            boolean cancelable,
            Runnable onNegative,
            Runnable onPositive
    ) {
        final AtomicBoolean handled = new AtomicBoolean(false);
        // QQCustomDialog 传 null 监听器会直接隐藏按钮，因此可见按钮必须包裹非空监听器
        final DialogInterface.OnClickListener negListener = (d, which) -> {
            if (!handled.compareAndSet(false, true)) return;
            runCallback(onNegative, "否定按钮回调异常");
        };
        final DialogInterface.OnClickListener posListener = (d, which) -> {
            if (!handled.compareAndSet(false, true)) return;
            runCallback(onPositive, "确认按钮回调异常");
        };

        try {
            DialogReflect r = resolveReflect(activity);
            Object dlgObj = r.createCustomDialog.invoke(null, activity, TYPE_ALERT_DIALOG);
            if (!(dlgObj instanceof Dialog)) {
                throw new IllegalStateException("createCustomDialog 返回非 Dialog 对象");
            }
            Dialog dlg = (Dialog) dlgObj;
            r.setTitle.invoke(dlg, title);
            r.setMessage.invoke(dlg, message);

            if (!TextUtils.isEmpty(negativeText)) {
                r.setNegativeButton.invoke(dlg, negativeText, negListener);
            }
            if (positiveColor != 0 && r.setPositiveButtonWithColor != null) {
                r.setPositiveButtonWithColor.invoke(dlg, positiveText, positiveColor, posListener);
            } else {
                r.setPositiveButton.invoke(dlg, positiveText, posListener);
            }

            dlg.setCancelable(cancelable);
            dlg.setCanceledOnTouchOutside(false);
            dlg.show();
            return dlg;
        } catch (Throwable t) {
            PLog.w(TAG, "QQCustomDialog 调用失败，回退系统 AlertDialog: " + t.getMessage());
            return showFallbackConfirm(activity, title, message, negativeText, positiveText,
                    positiveColor, cancelable, negListener, posListener);
        }
    }

    private static Dialog createAndShowItems(
            Activity activity,
            String title,
            String[] items,
            DialogInterface.OnClickListener onItemClick
    ) {
        final DialogInterface.OnClickListener wrapped = (d, which) -> {
            try {
                if (onItemClick != null) {
                    onItemClick.onClick(d, which);
                }
            } catch (Throwable t) {
                PLog.e(TAG, "列表项点击回调异常", t);
            } finally {
                if (d instanceof Dialog) {
                    safeDismiss((Dialog) d);
                }
            }
        };

        try {
            DialogReflect r = resolveReflect(activity);
            if (r.setItems == null) {
                throw new NoSuchMethodException("未找到 QQCustomDialog.setItems");
            }
            Object dlgObj = r.createCustomDialog.invoke(null, activity, TYPE_ALERT_DIALOG);
            if (!(dlgObj instanceof Dialog)) {
                throw new IllegalStateException("createCustomDialog 返回非 Dialog 对象");
            }
            Dialog dlg = (Dialog) dlgObj;
            r.setTitle.invoke(dlg, title);
            r.setItems.invoke(dlg, (Object) items, wrapped);
            dlg.setCancelable(true);
            dlg.setCanceledOnTouchOutside(true);
            dlg.show();
            return dlg;
        } catch (Throwable t) {
            PLog.w(TAG, "QQCustomDialog 列表模式失败，回退系统 AlertDialog: " + t.getMessage());
            return showFallbackItems(activity, title, items, wrapped);
        }
    }

    private static Dialog showFallbackConfirm(
            Activity activity,
            String title,
            CharSequence message,
            String negativeText,
            String positiveText,
            int positiveColor,
            boolean cancelable,
            DialogInterface.OnClickListener negListener,
            DialogInterface.OnClickListener posListener
    ) {
        try {
            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            if (!TextUtils.isEmpty(title)) builder.setTitle(title);
            if (!TextUtils.isEmpty(message)) builder.setMessage(message);
            if (!TextUtils.isEmpty(negativeText)) {
                builder.setNegativeButton(negativeText, negListener);
            }
            builder.setPositiveButton(positiveText, posListener);
            builder.setCancelable(cancelable);

            AlertDialog dlg = builder.create();
            dlg.setCanceledOnTouchOutside(false);
            dlg.show();
            if (positiveColor != 0) {
                Button posBtn = dlg.getButton(DialogInterface.BUTTON_POSITIVE);
                if (posBtn != null) {
                    posBtn.setTextColor(positiveColor);
                }
            }
            return dlg;
        } catch (Throwable t) {
            PLog.e(TAG, "系统 AlertDialog 兜底弹窗失败", t);
            return null;
        }
    }

    private static Dialog showFallbackItems(
            Activity activity,
            String title,
            String[] items,
            DialogInterface.OnClickListener wrapped
    ) {
        try {
            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            if (!TextUtils.isEmpty(title)) builder.setTitle(title);
            builder.setItems(items, wrapped);
            AlertDialog dlg = builder.create();
            dlg.setCanceledOnTouchOutside(true);
            dlg.show();
            return dlg;
        } catch (Throwable t) {
            PLog.e(TAG, "系统列表弹窗兜底失败", t);
            return null;
        }
    }

    private static DialogReflect resolveReflect(Context context) throws Exception {
        DialogReflect cached = sReflect;
        if (cached != null) return cached;

        ClassLoader cl = context.getClassLoader();
        if (cl == null) cl = NativeDialogHelper.class.getClassLoader();

        Class<?> utilCls = Class.forName(CLS_DIALOG_UTIL, false, cl);
        Method createM = utilCls.getMethod("createCustomDialog", Context.class, int.class);
        Class<?> dlgCls = createM.getReturnType();

        Method setTitle = dlgCls.getMethod("setTitle", String.class);
        Method setMessage = dlgCls.getMethod("setMessage", CharSequence.class);
        Method setNeg = dlgCls.getMethod("setNegativeButton", String.class, DialogInterface.OnClickListener.class);
        Method setPos = dlgCls.getMethod("setPositiveButton", String.class, DialogInterface.OnClickListener.class);

        Method setNegColor = findOptionalMethod(dlgCls, "setNegativeButton",
                String.class, int.class, DialogInterface.OnClickListener.class);
        Method setPosColor = findOptionalMethod(dlgCls, "setPositiveButton",
                String.class, int.class, DialogInterface.OnClickListener.class);
        Method setItems = findOptionalMethod(dlgCls, "setItems",
                String[].class, DialogInterface.OnClickListener.class);

        DialogReflect created = new DialogReflect(
                dlgCls, createM, setTitle, setMessage,
                setNeg, setNegColor, setPos, setPosColor, setItems
        );
        sReflect = created;
        return created;
    }

    private static Method findOptionalMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static void runCallback(Runnable callback, String errMsg) {
        if (callback == null) return;
        try {
            callback.run();
        } catch (Throwable t) {
            PLog.e(TAG, errMsg, t);
        }
    }

    private static void safeDismiss(Dialog dialog) {
        try {
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isActivityAlive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }
}