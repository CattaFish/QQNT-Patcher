package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 注册设置头像、昵称与密码页 (RegisterNickAndPwdFragment) 专属页面组装器。
 */
final class RegisterNickAndPwdRenderer extends LoginShellBase {

    private static final int FALLBACK_AVATAR_GROUP = 0x7f0a08da;
    private static final int FALLBACK_NICK_ET = 0x7f0a4abf;
    private static final int FALLBACK_PWD_ET = 0x7f0a4e3a;
    private static final int FALLBACK_REG_BTN = 0x7f0a0dea;
    private static final int FALLBACK_LOGIN_BTN = 0x7f0a418c;
    private static final int FALLBACK_BACK_BTN = 0x7f0a0943;
    private static final int FALLBACK_RULE1 = 0x7f0a542d;
    private static final int FALLBACK_RULE2 = 0x7f0a5430;
    private static final int FALLBACK_RULE3 = 0x7f0a5433;

    private FrameLayout mAvatarRing;
    private TextView mAvatarTipTv;
    private TextView mCardTitleTv;
    private View mTitleHairline;
    private FrameLayout mNickBox;
    private FrameLayout mPwdBox;

    private ViewGroup mNativeAvatarGroup;
    private EditText mNativeNickEt;
    private EditText mNativePwdEt;
    private ViewGroup mNativeNickRow;
    private ViewGroup mNativePwdRow;
    private View mNativeRule1;
    private View mNativeRule2;
    private View mNativeRule3;
    private View mNativeRegisterBtn;
    private View mNativeLoginBtn;
    private View mNativeBackBtn;

    private UiTheme mTheme;
    private boolean mSwitchedToLoginBtn = false;
    private boolean mAvatarCleanupRegistered = false;

    RegisterNickAndPwdRenderer() {
        super("zzz_custom_reg_nick_pwd_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null || root == null) return false;

        List<EditText> edits = new ArrayList<>();
        List<Button> buttons = new ArrayList<>();

        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    if (mNativeAvatarGroup == null && v instanceof RelativeLayout
                            && LoginViewFinder.findViewByTypeSuffix(v, "QQProAvatarView") != null) {
                        mNativeAvatarGroup = (ViewGroup) v;
                    } else if (val instanceof EditText) {
                        edits.add((EditText) val);
                    } else if (val instanceof Button) {
                        buttons.add((Button) val);
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (mNativeAvatarGroup == null) {
            View byId = root.findViewById(FALLBACK_AVATAR_GROUP);
            if (byId instanceof ViewGroup) mNativeAvatarGroup = (ViewGroup) byId;
        }

        for (EditText et : edits) {
            int id = et.getId();
            if (mNativeNickEt == null && id == FALLBACK_NICK_ET) {
                mNativeNickEt = et;
            } else if (mNativePwdEt == null && id == FALLBACK_PWD_ET) {
                mNativePwdEt = et;
            }
        }
        if (mNativeNickEt == null || mNativePwdEt == null) {
            for (EditText et : edits) {
                boolean isPwd = (et.getTransformationMethod() instanceof PasswordTransformationMethod)
                        || (et.getHint() != null && et.getHint().toString().contains("密码"));
                if (isPwd && mNativePwdEt == null) {
                    mNativePwdEt = et;
                } else if (!isPwd && mNativeNickEt == null) {
                    mNativeNickEt = et;
                }
            }
            if (mNativeNickEt == null && edits.size() >= 1) mNativeNickEt = edits.get(0);
            if (mNativePwdEt == null && edits.size() >= 2) mNativePwdEt = edits.get(1);
        }

        for (Button btn : buttons) {
            int id = btn.getId();
            String txt = LoginViewFinder.extractTextAnyVisibility(btn);
            if (mNativeRegisterBtn == null && (id == FALLBACK_REG_BTN || txt.contains("注册"))) {
                mNativeRegisterBtn = btn;
            } else if (mNativeLoginBtn == null && (id == FALLBACK_LOGIN_BTN || txt.contains("登录"))) {
                mNativeLoginBtn = btn;
            }
        }
        if (mNativeRegisterBtn == null && !buttons.isEmpty()) {
            mNativeRegisterBtn = buttons.get(0);
        }

        if (mNativeNickEt == null || mNativePwdEt == null || mNativeRegisterBtn == null) {
            return false;
        }

        if (mNativeNickEt.getParent() instanceof ViewGroup && mNativeNickEt.getParent() != root) {
            mNativeNickRow = (ViewGroup) mNativeNickEt.getParent();
        }
        if (mNativePwdEt.getParent() instanceof ViewGroup && mNativePwdEt.getParent() != root) {
            mNativePwdRow = (ViewGroup) mNativePwdEt.getParent();
        }

        mNativeRule1 = root.findViewById(FALLBACK_RULE1);
        mNativeRule2 = root.findViewById(FALLBACK_RULE2);
        mNativeRule3 = root.findViewById(FALLBACK_RULE3);

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN,
                mNativeAvatarGroup, mNativeNickRow, mNativePwdRow, mNativeRegisterBtn, mNativeLoginBtn);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeRegisterBtn; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected View buildHeaderView(Context ctx, UiTheme theme) {
        if (mNativeAvatarGroup == null) return null;

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        UiDsl.disableClipping(wrap);

        int size = UiDsl.dp(ctx, 88f);
        mAvatarRing = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                if (ev != null) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN) {
                        PressMotion.pressDown(this, PressMotion.SCALE_BOTTOM_BTN);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        PressMotion.releaseUp(this);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        int pad = UiDsl.dp(ctx, 2.5f);
        mAvatarRing.setPadding(pad, pad, pad, pad);

        mSnapshot.moveTo(mNativeAvatarGroup, mAvatarRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativeAvatarGroup.setVisibility(View.VISIBLE);
        mNativeAvatarGroup.setPadding(0, 0, 0, 0);

        prepareAvatarGroupChildren();
        enforceAvatarFullBleed();
        guardAvatarGroupTranslation();

        LinearLayout.LayoutParams ringLp = new LinearLayout.LayoutParams(size, size);
        ringLp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(mAvatarRing, ringLp);

        mAvatarTipTv = new TextView(ctx);
        mAvatarTipTv.setText("点击编辑头像");
        mAvatarTipTv.setTextSize(12f);
        mAvatarTipTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tipLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6f, 0f);
        tipLp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(mAvatarTipTv, tipLp);

        LinearLayout.LayoutParams lp = UiDsl.linearLp(
                ctx, UiDsl.dp(ctx, 112f), ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 14f);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.setLayoutParams(lp);
        return wrap;
    }

    private void prepareAvatarGroupChildren() {
        if (mNativeAvatarGroup == null) return;
        processAvatarSubtree(mNativeAvatarGroup, false);
    }

    private void processAvatarSubtree(ViewGroup parent, boolean insideAvatarView) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View c = parent.getChildAt(i);
            if (c == null) continue;
            mSnapshot.recordStyleOnly(c);
            if (c.getClass().getName().endsWith("QQProAvatarView")) {
                c.setVisibility(View.VISIBLE);
                c.setPadding(0, 0, 0, 0);
                expandMatchParentCentered(c);
            } else if (!insideAvatarView && LoginViewFinder.findViewByTypeSuffix(c, "QQProAvatarView") != null) {
                c.setVisibility(View.VISIBLE);
                c.setPadding(0, 0, 0, 0);
                expandMatchParentCentered(c);
                if (c instanceof ViewGroup) {
                    processAvatarSubtree((ViewGroup) c, false);
                }
            } else if (!insideAvatarView) {
                // 仅隐藏不含 QQProAvatarView 的角标节点（如右下角小相机）
                c.setVisibility(View.GONE);
            }
        }
    }

    private static void expandMatchParentCentered(View v) {
        ViewGroup.LayoutParams origLp = v.getLayoutParams();
        if (origLp instanceof RelativeLayout.LayoutParams) {
            RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) origLp;
            rlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            rlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            rlp.setMargins(0, 0, 0, 0);
            rlp.addRule(RelativeLayout.CENTER_IN_PARENT);
            v.setLayoutParams(rlp);
        } else if (origLp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) origLp;
            flp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            flp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            flp.setMargins(0, 0, 0, 0);
            flp.gravity = Gravity.CENTER;
            v.setLayoutParams(flp);
        } else if (origLp != null) {
            origLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            origLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            v.setLayoutParams(origLp);
        }
    }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText("设置头像与昵称");
        mCardTitleTv.setTextSize(20.5f);
        mCardTitleTv.setLetterSpacing(0.05f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 10f));

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 14f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        card.addView(mTitleHairline, lineLp);

        mNickBox = new FrameLayout(ctx);
        mNickBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mNickBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 48f), 0f, 10f));

        if (mNativeNickRow != null) {
            mSnapshot.moveTo(mNativeNickRow, mNickBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mNativeNickRow.setBackground(null);
            mNativeNickRow.setPadding(mNativeNickRow.getPaddingLeft(), 0, mNativeNickRow.getPaddingRight(), 0);
            mNativeNickRow.setVisibility(View.VISIBLE);
            normalizePwdActionIcons(ctx, mNativeNickRow);
        } else {
            mSnapshot.moveTo(mNativeNickEt, mNickBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        mNativeNickEt.setBackground(null);
        mNativeNickEt.setVisibility(View.VISIBLE);
        normalizeEditTextVerticalCenter(mNativeNickEt);

        mPwdBox = new FrameLayout(ctx);
        mPwdBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mPwdBox, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 48f), 0f, 8f));

        if (mNativePwdRow != null) {
            mSnapshot.moveTo(mNativePwdRow, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mNativePwdRow.setBackground(null);
            mNativePwdRow.setPadding(mNativePwdRow.getPaddingLeft(), 0, mNativePwdRow.getPaddingRight(), 0);
            mNativePwdRow.setVisibility(View.VISIBLE);
            normalizePwdActionIcons(ctx, mNativePwdRow);
        } else {
            mSnapshot.moveTo(mNativePwdEt, mPwdBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        mNativePwdEt.setBackground(null);
        mNativePwdEt.setVisibility(View.VISIBLE);
        normalizeEditTextVerticalCenter(mNativePwdEt);

        moveRuleRow(ctx, card, mNativeRule1);
        moveRuleRow(ctx, card, mNativeRule2);
        moveRuleRow(ctx, card, mNativeRule3);

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                syncRuleRowColors();
                updateRoundBtnActive();
            }
        };
        mSnapshot.addTextWatcher(mNativeNickEt, watcher);
        mSnapshot.addTextWatcher(mNativePwdEt, watcher);

        if (mNativeLoginBtn != null) {
            mSnapshot.recordMovedOutside(mNativeLoginBtn);
            View.OnLayoutChangeListener switchWatcher = (v, l, t, r, b, ol, ot, or, ob) -> checkLoginButtonSwitch();
            mNativeLoginBtn.addOnLayoutChangeListener(switchWatcher);
            mSnapshot.addCleanup(() -> mNativeLoginBtn.removeOnLayoutChangeListener(switchWatcher));
        }
    }

    private void moveRuleRow(Context ctx, LinearLayout card, View ruleView) {
        if (ruleView == null) return;
        LinearLayout.LayoutParams lp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 3f, 2f);
        lp.leftMargin = UiDsl.dp(ctx, 4f);
        lp.rightMargin = UiDsl.dp(ctx, 4f);
        mSnapshot.moveTo(ruleView, card, lp);
        if (ruleView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) ruleView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c instanceof TextView) {
                    mSnapshot.recordStyleOnly(c);
                }
            }
        }
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        mTheme = theme;
        enforceAvatarFullBleed();
        if (mAvatarRing != null) {
            mAvatarRing.setBackground(UiDsl.roundedRect(ctx, Color.TRANSPARENT, 999f, theme.primaryStrokeColor, 1.5f));
        }
        if (mAvatarTipTv != null) {
            mAvatarTipTv.setTextColor(theme.bottomLabelColor);
            mAvatarTipTv.setShadowLayer(4f, 0f, 1f, theme.textShadowColor);
        }
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));

        if (mNickBox != null) {
            mNickBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mPwdBox != null) {
            mPwdBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f));
        }
        if (mNativeNickEt != null) {
            mNativeNickEt.setTextColor(theme.textPrimary);
            mNativeNickEt.setHintTextColor(theme.textHint);
        }
        if (mNativePwdEt != null) {
            mNativePwdEt.setTextColor(theme.textPrimary);
            mNativePwdEt.setHintTextColor(theme.textHint);
        }
        tintChildImageViews(mNativeNickRow, theme.textSecondary);
        tintChildImageViews(mNativePwdRow, theme.textSecondary);
        syncRuleRowColors();
        updateRoundBtnActive();
    }

    @Override
    protected void onResumeChild() {
        enforceAvatarFullBleed();
        if (mNativeAvatarGroup != null) {
            mNativeAvatarGroup.setTranslationY(0f);
        }
        checkLoginButtonSwitch();
        updateRoundBtnActive();
    }

    private void syncRuleRowColors() {
        if (mTheme == null) return;
        syncSingleRuleRow(mNativeRule1);
        syncSingleRuleRow(mNativeRule2);
        syncSingleRuleRow(mNativeRule3);
    }

    private void syncSingleRuleRow(View ruleView) {
        if (!(ruleView instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) ruleView;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof TextView) {
                TextView tv = (TextView) c;
                int cur = tv.getCurrentTextColor();
                int r = Color.red(cur);
                int g = Color.green(cur);
                int b = Color.blue(cur);
                boolean isChromaticAccent = (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b))) > 40;
                if (!isChromaticAccent) {
                    tv.setTextColor(mTheme.textSecondary);
                }
            }
        }
    }

    private void checkLoginButtonSwitch() {
        if (!mSwitchedToLoginBtn && mNativeLoginBtn != null && mNativeLoginBtn.getVisibility() == View.VISIBLE && mRoundBtn != null) {
            mSwitchedToLoginBtn = true;
            mRoundBtn.attachNativeButton(mNativeLoginBtn);
            mRoundBtn.setActive(true);
        }
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null) return;
        if (mSwitchedToLoginBtn) {
            mRoundBtn.setActive(true);
            return;
        }
        boolean hasNick = mNativeNickEt != null && !TextUtils.isEmpty(mNativeNickEt.getText());
        boolean hasPwd = mNativePwdEt != null && mNativePwdEt.getText() != null && mNativePwdEt.getText().length() >= 8;
        boolean enabled = mNativeRegisterBtn != null && mNativeRegisterBtn.isEnabled();
        mRoundBtn.setActive(enabled && hasNick && hasPwd);
    }

    private void guardAvatarGroupTranslation() {
        if (mNativeAvatarGroup == null) return;
        final ViewGroup group = mNativeAvatarGroup;
        final ViewTreeObserver vto = group.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            if (Math.abs(group.getTranslationY()) > 0.5f) {
                group.setTranslationY(0f);
            }
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        mSnapshot.addCleanup(() -> {
            try {
                if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                else group.getViewTreeObserver().removeOnPreDrawListener(preDraw);
            } catch (Throwable ignored) {}
            group.setTranslationY(0f);
        });
    }

    private void enforceAvatarFullBleed() {
        if (mNativeAvatarGroup == null) return;
        boolean registerCleanup = !mAvatarCleanupRegistered;
        mAvatarCleanupRegistered = true;
        applyFullBleedRecursive(mNativeAvatarGroup, registerCleanup);
    }

    private void applyFullBleedRecursive(ViewGroup vg, boolean registerCleanup) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c.getClass().getName().endsWith("QQProAvatarView")) {
                setAvatarDrawAreaMode(c, 0);
                clearAvatarNativeFrame(c);
                if (registerCleanup) {
                    mSnapshot.addCleanup(() -> setAvatarDrawAreaMode(c, 1));
                }
            } else if (c instanceof ViewGroup) {
                applyFullBleedRecursive((ViewGroup) c, registerCleanup);
            }
        }
    }

    private static void setAvatarDrawAreaMode(View avatarView, int mode) {
        try {
            Method m = avatarView.getClass().getMethod("setDrawAreaMode", int.class);
            m.invoke(avatarView, mode);
        } catch (Throwable ignored) {}
    }

    private static void clearAvatarNativeFrame(View avatarView) {
        try {
            Method m = avatarView.getClass().getMethod("setEnableFrame", int.class, int.class);
            m.invoke(avatarView, 0, 0);
        } catch (Throwable ignored) {}
    }
}