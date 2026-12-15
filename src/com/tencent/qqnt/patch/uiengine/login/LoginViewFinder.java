package com.tencent.qqnt.patch.uiengine.login;

import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 登录页通用原生视图检索与文字辅助工具
 */
final class LoginViewFinder {

    private LoginViewFinder() {}

    static String extractVisibleText(TextView tv) {
        if (tv == null || tv.getVisibility() != View.VISIBLE) return "";
        CharSequence cs = tv.getText();
        return cs != null ? cs.toString().trim() : "";
    }

    static void setTextSizeSpIfNeeded(TextView tv, float targetSp) {
        if (tv == null) return;
        float targetPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, targetSp, tv.getResources().getDisplayMetrics());
        if (Math.abs(tv.getTextSize() - targetPx) > 1.0f) {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp);
        }
    }

    static LinearLayout findFirstLinearWithText(ViewGroup parent) {
        if (parent == null) return null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View c = parent.getChildAt(i);
            if (c instanceof LinearLayout && findFirstChildOfType((ViewGroup) c, TextView.class) != null) {
                return (LinearLayout) c;
            }
        }
        return null;
    }

    static ImageView findDirectChildImageView(ViewGroup parent) {
        if (parent == null) return null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View c = parent.getChildAt(i);
            if (c instanceof ImageView) return (ImageView) c;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static <T extends View> T findFirstChildOfType(ViewGroup vg, Class<T> clazz) {
        if (vg == null) return null;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (clazz.isInstance(c)) return (T) c;
            if (c instanceof ViewGroup) {
                T nested = findFirstChildOfType((ViewGroup) c, clazz);
                if (nested != null) return nested;
            }
        }
        return null;
    }
}