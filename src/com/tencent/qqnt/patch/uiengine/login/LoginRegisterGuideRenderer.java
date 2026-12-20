package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LogoImageHelper;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录/注册导流欢迎页 (LoginRegisterGuideFragment) 专属页面组装器。
 * 保留真实注册与登录按钮的视图 ID 与点击分发，不依赖成员变量反射。
 */
final class LoginRegisterGuideRenderer extends LoginShellBase {

    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;
    private static final int FALLBACK_REG_BTN = 0x7f0a0de9;
    private static final int FALLBACK_LOGIN_BTN = 0x7f0a0d96;

    private FrameLayout mAvatarRing;
    private ImageView mAvatarIv;
    private TextView mCardTitleTv;
    private TextView mCardSubTitleTv;
    private View mTitleHairline;
    private FrameLayout mLoginBtnHost;
    private TextView mLoginLabelTv;
    private FrameLayout mRegBtnHost;
    private TextView mRegLabelTv;

    private View mNativeBackBtn;
    private View mNativeLoginBtn;
    private View mNativeRegisterBtn;

    LoginRegisterGuideRenderer() {
        super("zzz_custom_guide_shell");
    }

    @Override
    protected boolean useRoundActionButton() {
        return false;
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (root == null) return false;

        View regCand = root.findViewById(FALLBACK_REG_BTN);
        if (isGuideButtonLike(regCand) && LoginViewFinder.extractActionLabelAnyVisibility(regCand).contains("注册")) {
            mNativeRegisterBtn = regCand;
        }
        View loginCand = root.findViewById(FALLBACK_LOGIN_BTN);
        if (isGuideButtonLike(loginCand) && LoginViewFinder.extractActionLabelAnyVisibility(loginCand).contains("登录")) {
            mNativeLoginBtn = loginCand;
        }

        if (mNativeRegisterBtn == null || mNativeLoginBtn == null) {
            List<TextView> buttons = new ArrayList<>();
            collectButtonCandidates(root, buttons);
            for (TextView btn : buttons) {
                String txt = LoginViewFinder.extractTextAnyVisibility(btn);
                if (mNativeLoginBtn == null && txt.contains("登录")) {
                    mNativeLoginBtn = btn;
                } else if (mNativeRegisterBtn == null && txt.contains("注册")) {
                    mNativeRegisterBtn = btn;
                }
            }
        }
        if (mNativeLoginBtn == null || mNativeRegisterBtn == null) {
            return false;
        }

        mNativeBackBtn = LoginViewFinder.findBackButton(root, FALLBACK_BACK_BTN, mNativeLoginBtn, mNativeRegisterBtn);
        return true;
    }

    private static boolean isGuideButtonLike(View v) {
        return v != null && (v instanceof Button || v.getClass().getName().endsWith("QUIButton"));
    }

    private static void collectButtonCandidates(View v, List<TextView> out) {
        if (v == null) return;
        if (v instanceof Button || v.getClass().getName().endsWith("QUIButton")) {
            out.add((TextView) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectButtonCandidates(vg.getChildAt(i), out);
            }
        }
    }

    @Override protected View getNativeLoginButton() { return null; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected View buildHeaderView(Context ctx, UiTheme theme) {
        int size = UiDsl.dp(ctx, 88f);
        mAvatarRing = new FrameLayout(ctx);
        int pad = UiDsl.dp(ctx, 2.5f);
        mAvatarRing.setPadding(pad, pad, pad, pad);

        mAvatarIv = new ImageView(ctx);
        mAvatarIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap logo = LogoImageHelper.loadDefaultLogoAvatar(ctx, theme);
        if (logo != null) {
            mAvatarIv.setImageBitmap(logo);
        }
        mAvatarRing.addView(mAvatarIv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mAvatarRing.setClickable(true);
        PressMotion.attach(mAvatarRing, PressMotion.SCALE_BOTTOM_BTN);

        LinearLayout.LayoutParams lp = UiDsl.linearLp(ctx, size, size, 0f, 18f);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        mAvatarRing.setLayoutParams(lp);
        return mAvatarRing;
    }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText("欢迎使用 QQ");
        mCardTitleTv.setTextSize(22f);
        mCardTitleTv.setLetterSpacing(0.06f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 4f));

        mCardSubTitleTv = new TextView(ctx);
        mCardSubTitleTv.setText("选择登录或注册新账号");
        mCardSubTitleTv.setTextSize(13f);
        mCardSubTitleTv.setGravity(Gravity.CENTER);
        card.addView(mCardSubTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 12f));

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 18f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        card.addView(mTitleHairline, lineLp);

        int btnH = UiDsl.dp(ctx, 48f);

        String loginLabel = resolveBtnLabel(mNativeLoginBtn, "登录");
        mLoginBtnHost = buildWrappedActionHost(ctx, mNativeLoginBtn);
        mLoginLabelTv = createCenteredActionLabel(ctx, loginLabel, true);
        mLoginBtnHost.addView(mLoginLabelTv, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.addView(mLoginBtnHost, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, btnH, 0f, 12f));

        String regLabel = resolveBtnLabel(mNativeRegisterBtn, "新用户注册");
        mRegBtnHost = buildWrappedActionHost(ctx, mNativeRegisterBtn);
        mRegLabelTv = createCenteredActionLabel(ctx, regLabel, false);
        mRegBtnHost.addView(mRegLabelTv, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.addView(mRegBtnHost, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, btnH, 0f, 4f));
    }

    private FrameLayout buildWrappedActionHost(Context ctx, View nativeBtn) {
        FrameLayout host = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                if (ev != null) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN) {
                        PressMotion.pressDown(this, PressMotion.SCALE_PILL);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        PressMotion.releaseUp(this);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        UiDsl.disableClipping(host);
        mSnapshot.moveTo(nativeBtn, host, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        nativeBtn.setVisibility(View.VISIBLE);
        nativeBtn.setAlpha(0f);
        return host;
    }

    private static TextView createCenteredActionLabel(Context ctx, String text, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(15.5f);
        tv.getPaint().setFakeBoldText(bold);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        return tv;
    }

    private static String resolveBtnLabel(View btn, String fallback) {
        if (btn instanceof TextView) {
            String s = LoginViewFinder.extractTextAnyVisibility((TextView) btn);
            if (!s.isEmpty()) return s;
        }
        return fallback;
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mAvatarRing != null) {
            mAvatarRing.setBackground(UiDsl.roundedRect(ctx, Color.TRANSPARENT, 999f, theme.primaryStrokeColor, 1.5f));
        }
        if (mAvatarIv != null) {
            Bitmap logo = LogoImageHelper.loadDefaultLogoAvatar(ctx, theme);
            if (logo != null) mAvatarIv.setImageBitmap(logo);
        }
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mCardSubTitleTv != null) mCardSubTitleTv.setTextColor(theme.textSecondary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        if (mLoginBtnHost != null) {
            GradientDrawable primaryBg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{ theme.primaryStartColor, theme.primaryEndColor }
            );
            primaryBg.setCornerRadius(UiDsl.dp(ctx, theme.inputRadiusDp));
            primaryBg.setStroke(Math.max(1, UiDsl.dp(ctx, 1f)), theme.primaryStrokeColor);
            mLoginBtnHost.setBackground(primaryBg);
        }
        if (mLoginLabelTv != null) {
            mLoginLabelTv.setTextColor(theme.primaryIconColor);
            mLoginLabelTv.setShadowLayer(0f, 0f, 0f, 0);
        }

        if (mRegBtnHost != null) {
            mRegBtnHost.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mRegLabelTv != null) mRegLabelTv.setTextColor(theme.textPrimary);
    }
}