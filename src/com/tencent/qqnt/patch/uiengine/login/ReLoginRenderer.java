package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 已有账号快捷重登页 (ReLoginFragment) 专属绑定与内容组装
 */
final class ReLoginRenderer extends LoginShellBase {

    private FrameLayout mAvatarRing;
    private TextView mSwitchAccountBtn;

    private View mNativeAvatar;
    private TextView mNativeNicknameTv;
    private View mNativeLoginBtn;
    private View mNativePrivacyCheckBox;
    private View mNativePrivacyRow;
    private View mNativeSwitchBtn;
    private View mNativeBottomActions;

    ReLoginRenderer() {
        super("zzz_custom_relogin_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null) return false;
        Object managePart = findFieldByTypeSuffix(fragment, "ReLoginAccountManagePart");
        if (managePart == null) return false;

        for (Field f : managePart.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object val = f.get(managePart);
                if (!(val instanceof View)) continue;
                View v = (View) val;
                String typeName = f.getType().getName();
                if (mNativeAvatar == null && typeName.endsWith("QQProAvatarView")) {
                    mNativeAvatar = v;
                } else if (mNativeLoginBtn == null && typeName.endsWith("QUIButton")) {
                    mNativeLoginBtn = v;
                } else if (mNativePrivacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                    mNativePrivacyCheckBox = v;
                } else if (mNativeNicknameTv == null && val instanceof TextView && !(val instanceof android.widget.Button)) {
                    mNativeNicknameTv = (TextView) val;
                }
            } catch (Throwable ignored) {}
        }
        if (mNativeAvatar == null || mNativeNicknameTv == null || mNativeLoginBtn == null) {
            return false;
        }
        if (mNativePrivacyCheckBox != null && mNativePrivacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) mNativePrivacyCheckBox.getParent();
            if (p != root && p.getChildCount() <= 5
                    && !isDescendant(p, mNativeAvatar) && !isDescendant(p, mNativeLoginBtn)) {
                mNativePrivacyRow = p;
            }
        }
        mNativeBottomActions = findViewByTypeSuffix(root, "LoginPageBottomMoreActionsView");
        mNativeSwitchBtn = root.findViewById(0x7f0a8168);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        card.setGravity(Gravity.CENTER_HORIZONTAL);

        int avatarBoxSize = UiDsl.dp(ctx, 88f);
        mAvatarRing = new FrameLayout(ctx);
        int ringPad = UiDsl.dp(ctx, 3f);
        mAvatarRing.setPadding(ringPad, ringPad, ringPad, ringPad);
        card.addView(mAvatarRing, UiDsl.linearLp(ctx, avatarBoxSize, avatarBoxSize, 4f, 12f));

        mSnapshot.moveTo(mNativeAvatar, mAvatarRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativeAvatar.setVisibility(View.VISIBLE);

        mSnapshot.moveTo(mNativeNicknameTv, card,
                UiDsl.linearLp(ctx, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8f));
        mNativeNicknameTv.setGravity(Gravity.CENTER);
        mNativeNicknameTv.setTextSize(19f);
        mNativeNicknameTv.setVisibility(View.VISIBLE);

        if (mNativeSwitchBtn != null) {
            mSwitchAccountBtn = UiDsl.createPillButton(ctx, "切换账号", Color.WHITE, Color.TRANSPARENT, 0);
            mSwitchAccountBtn.setOnClickListener(v -> {
                try { mNativeSwitchBtn.performClick(); } catch (Throwable ignored) {}
            });
            card.addView(mSwitchAccountBtn, UiDsl.linearLp(
                    ctx, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 8f));
        }

        if (mNativePrivacyRow != null) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mAvatarRing != null) {
            mAvatarRing.setBackground(UiDsl.roundedRect(ctx, Color.TRANSPARENT, 999f, theme.primaryStrokeColor, 1.5f));
        }
        if (mNativeNicknameTv != null) mNativeNicknameTv.setTextColor(theme.textPrimary);
        if (mSwitchAccountBtn != null) {
            mSwitchAccountBtn.setTextColor(theme.accentTextColor);
            mSwitchAccountBtn.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 999f, theme.inputStrokeColor, 1f));
        }
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);
        if (mRoundBtn != null) mRoundBtn.setActive(true);
    }

    private static Object findFieldByTypeSuffix(Object target, String suffix) {
        for (Class<?> cur = target.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType().getName().endsWith(suffix)) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(target);
                        if (v != null) return v;
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static View findViewByTypeSuffix(View root, String suffix) {
        if (root == null) return null;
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
}