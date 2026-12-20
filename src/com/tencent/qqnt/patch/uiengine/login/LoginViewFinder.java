package com.tencent.qqnt.patch.uiengine.login;

import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录/注册页通用原生视图检索工具：
 * 优先按控件类型、归属容器、点击属性与文本特征定位，彻底摆脱对 0x7f0a 资源 ID 的强依赖。
 */
final class LoginViewFinder {

    private LoginViewFinder() {}

    static String extractVisibleText(TextView tv) {
        if (tv == null || tv.getVisibility() != View.VISIBLE) return "";
        CharSequence cs = tv.getText();
        return cs != null ? cs.toString().trim() : "";
    }

    static String extractTextAnyVisibility(TextView tv) {
        if (tv == null || tv.getText() == null) return "";
        return tv.getText().toString().trim();
    }

    static String extractActionLabel(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return "";
        return extractActionLabelAnyVisibility(v);
    }

    static String extractActionLabelAnyVisibility(View v) {
        if (v == null) return "";
        if (v instanceof TextView && !(v instanceof EditText)
                && !v.getClass().getName().endsWith("QUIBadge")) {
            return extractTextAnyVisibility((TextView) v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                String s = extractActionLabelAnyVisibility(vg.getChildAt(i));
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    static void setTextSizeSpIfNeeded(TextView tv, float targetSp) {
        if (tv == null) return;
        float targetPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, targetSp, tv.getResources().getDisplayMetrics());
        if (Math.abs(tv.getTextSize() - targetPx) > 1.0f) {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp);
        }
    }

    static boolean isUnderAny(View target, View... containers) {
        if (target == null || containers == null) return false;
        for (View c : containers) {
            if (c == null) continue;
            if (target == c) return true;
            if (c instanceof ViewGroup) {
                ViewParent p = target.getParent();
                while (p instanceof View) {
                    if (p == c) return true;
                    p = p.getParent();
                }
            }
        }
        return false;
    }

    static View findBackButton(View root, int fallbackId, View... excludedContainers) {
        if (root == null) return null;
        if (fallbackId != 0) {
            View byId = root.findViewById(fallbackId);
            if (byId instanceof ImageView && !isUnderAny(byId, excludedContainers)
                    && byId.hasOnClickListeners()) {
                return byId;
            }
        }
        return findFirstClickableImageView(root, excludedContainers);
    }

    private static ImageView findFirstClickableImageView(View v, View... excluded) {
        if (v == null || isUnderAny(v, excluded)) return null;
        if (v.getClass().getName().endsWith("QQProAvatarView")) return null;
        if (v instanceof ImageView) {
            if (v.hasOnClickListeners()) return (ImageView) v;
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ImageView hit = findFirstClickableImageView(vg.getChildAt(i), excluded);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    static View findTopRightAction(View root, View backBtn, int fallbackId, View... excludedViews) {
        if (root == null) return null;
        View helpBtn = findViewByTypeSuffix(root, "LoginNavHelpButton");
        if (helpBtn != null && !isUnderAny(helpBtn, excludedViews)
                && helpBtn.getVisibility() == View.VISIBLE) {
            return helpBtn;
        }
        if (backBtn != null && backBtn.getParent() instanceof ViewGroup) {
            ViewGroup bar = (ViewGroup) backBtn.getParent();
            for (int i = 0; i < bar.getChildCount(); i++) {
                View c = bar.getChildAt(i);
                if (c instanceof TextView && !(c instanceof EditText) && !(c instanceof Button)
                        && !isUnderAny(c, excludedViews)) {
                    TextView tv = (TextView) c;
                    if (tv.hasOnClickListeners() && tv.getMovementMethod() == null) {
                        return tv;
                    }
                }
            }
        }
        if (fallbackId != 0) {
            View byId = root.findViewById(fallbackId);
            if (byId instanceof TextView && !(byId instanceof EditText) && !(byId instanceof Button)
                    && !isUnderAny(byId, excludedViews) && byId.hasOnClickListeners()) {
                TextView tv = (TextView) byId;
                String txt = extractTextAnyVisibility(tv);
                if (tv.getMovementMethod() == null && !txt.isEmpty() && txt.length() <= 6) {
                    return tv;
                }
            }
        }
        return findTopRightTextFallback(root, excludedViews);
    }

    private static TextView findTopRightTextFallback(View v, View... excluded) {
        if (v == null || isUnderAny(v, excluded)) return null;
        if (v instanceof TextView && !(v instanceof EditText) && !(v instanceof Button)) {
            TextView tv = (TextView) v;
            if (tv.getVisibility() == View.VISIBLE && tv.hasOnClickListeners() && tv.getMovementMethod() == null) {
                String txt = extractTextAnyVisibility(tv);
                if (!txt.isEmpty() && txt.length() <= 6 && !txt.startsWith("+")) {
                    return tv;
                }
            }
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findTopRightTextFallback(vg.getChildAt(i), excluded);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    static TextView[] findTitlePair(View root, int titleFallbackId, int subTitleFallbackId, View... excluded) {
        TextView[] pair = new TextView[2];
        if (root == null) return pair;
        if (findHeaderTextPairRecursive(root, pair, excluded)) return pair;
        if (titleFallbackId != 0) {
            View t = root.findViewById(titleFallbackId);
            if (isPlainTitleTextView(t, excluded)) pair[0] = (TextView) t;
        }
        if (subTitleFallbackId != 0) {
            View s = root.findViewById(subTitleFallbackId);
            if (isPlainTitleTextView(s, excluded)) pair[1] = (TextView) s;
        }
        return pair;
    }

    private static boolean isPlainTitleTextView(View v, View... excluded) {
        if (!(v instanceof TextView) || v instanceof EditText || v instanceof Button) return false;
        if (isUnderAny(v, excluded)) return false;
        TextView tv = (TextView) v;
        return !tv.hasOnClickListeners() && tv.getMovementMethod() == null;
    }

    private static boolean findHeaderTextPairRecursive(View v, TextView[] out, View... excluded) {
        if (!(v instanceof ViewGroup) || isUnderAny(v, excluded)) return false;
        ViewGroup vg = (ViewGroup) v;
        boolean hasDirectLogo = false;
        List<TextView> texts = new ArrayList<>();
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ImageView && !c.hasOnClickListeners()) {
                hasDirectLogo = true;
            } else if (isPlainTitleTextView(c, excluded)) {
                texts.add((TextView) c);
            }
        }
        if (hasDirectLogo && !texts.isEmpty()) {
            out[0] = texts.get(0);
            if (texts.size() > 1) out[1] = texts.get(1);
            return true;
        }
        for (int i = 0; i < vg.getChildCount(); i++) {
            if (findHeaderTextPairRecursive(vg.getChildAt(i), out, excluded)) return true;
        }
        return false;
    }

    static View findViewByTypeSuffix(View root, String suffix) {
        if (root == null || TextUtils.isEmpty(suffix)) return null;
        if (root.getClass().getName().endsWith(suffix)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View hit = findViewByTypeSuffix(vg.getChildAt(i), suffix);
                if (hit != null) return hit;
            }
        }
        return null;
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