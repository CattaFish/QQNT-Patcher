package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AutoCompleteTextView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LogoImageHelper;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 账密登录页 (AccountLoginFragment) 专属绑定与内容组装：
 * - 顶部 88dp 圆形头像（默认原生企鹅，输入 QQ 号防抖实时加载对应 QQ 高清头像）
 * - 隐藏账号输入框左侧原生小头像，保留右侧清空按钮
 * - 修复密码框小眼睛与清空叉叉压扁变形与文字垂直居中
 */
final class AccountLoginRenderer extends LoginShellBase {

    private static final long AVATAR_DEBOUNCE_MS = 280L;

    private FrameLayout mAvatarRing;
    private ImageView mAvatarIv;
    private FrameLayout mAccountBox;
    private FrameLayout mPwdBox;
    private TextView mForgotBtn;

    private View mNativeDropdownView;
    private View mNativeDropdownAvatarBox;
    private AutoCompleteTextView mNativeAccountEt;
    private EditText mNativePwdEt;
    private ViewGroup mNativePwdRow;
    private View mNativeLoginBtn;
    private View mNativePrivacyCheckBox;
    private View mNativePrivacyRow;
    private View mNativeBottomActions;
    private View mNativeForgotTv;
    private View mNativeBackBtn;

    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger mAvatarReqSeq = new AtomicInteger(0);
    private String mDisplayedUin = "";
    private Runnable mPendingAvatarTask = null;

    AccountLoginRenderer() {
        super("zzz_custom_account_login_shell");
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null) return false;
        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    String typeName = f.getType().getName();
                    if (mNativeDropdownView == null && typeName.endsWith("NewStyleDropdownView")) {
                        mNativeDropdownView = v;
                    } else if (mNativeAccountEt == null && val instanceof AutoCompleteTextView) {
                        mNativeAccountEt = (AutoCompleteTextView) val;
                    } else if (mNativePwdEt == null && typeName.endsWith("PastablePwdEditText") && val instanceof EditText) {
                        mNativePwdEt = (EditText) val;
                    } else if (mNativeLoginBtn == null && typeName.endsWith("QUIButton")) {
                        mNativeLoginBtn = v;
                    } else if (mNativePrivacyCheckBox == null && typeName.endsWith("QUICheckBox")) {
                        mNativePrivacyCheckBox = v;
                    } else if (mNativeBottomActions == null && typeName.endsWith("LoginPageBottomMoreActionsView")) {
                        mNativeBottomActions = v;
                    } else if (mNativeForgotTv == null && val instanceof TextView
                            && !(val instanceof EditText) && !(val instanceof android.widget.Button)) {
                        mNativeForgotTv = v;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativeDropdownView == null || mNativeAccountEt == null || mNativePwdEt == null || mNativeLoginBtn == null) {
            return false;
        }

        mNativeDropdownAvatarBox = findDropdownAvatarContainer(mNativeDropdownView);

        if (mNativePwdEt.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) mNativePwdEt.getParent();
            if (p != root && p.getChildCount() <= 6
                    && !isDescendant(p, mNativeDropdownView) && !isDescendant(p, mNativeLoginBtn)) {
                mNativePwdRow = p;
            }
        }
        if (mNativePrivacyCheckBox != null && mNativePrivacyCheckBox.getParent() instanceof ViewGroup) {
            ViewGroup p = (ViewGroup) mNativePrivacyCheckBox.getParent();
            if (p != root && p.getChildCount() <= 5
                    && !isDescendant(p, mNativeDropdownView) && !isDescendant(p, mNativePwdEt) && !isDescendant(p, mNativeLoginBtn)) {
                mNativePrivacyRow = p;
            }
        }
        mNativeBackBtn = root.findViewById(0x7f0a0943);
        return true;
    }

    @Override protected View getNativeLoginButton() { return mNativeLoginBtn; }
    @Override protected View getNativeBottomActions() { return mNativeBottomActions; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected View buildHeaderView(Context ctx, UiTheme theme) {
        int size = UiDsl.dp(ctx, 88f);
        mAvatarRing = new FrameLayout(ctx);
        int pad = UiDsl.dp(ctx, 2.5f);
        mAvatarRing.setPadding(pad, pad, pad, pad);

        mAvatarIv = new ImageView(ctx);
        mAvatarIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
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
        // 账号输入框
        mAccountBox = new FrameLayout(ctx);
        mAccountBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mAccountBox, UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 12f));

        mSnapshot.recordStyleOnly(mNativeAccountEt);
        mSnapshot.moveTo(mNativeDropdownView, mAccountBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mNativeDropdownView.setBackground(null);
        mNativeDropdownView.setPadding(mNativeDropdownView.getPaddingLeft(), 0, mNativeDropdownView.getPaddingRight(), 0);
        mNativeDropdownView.setVisibility(View.VISIBLE);
        mNativeAccountEt.setBackground(null);
        normalizeEditTextVerticalCenter(mNativeAccountEt);

        // 彻底隐藏输入框左侧原生小头像（即使原生 f(true, uin) 触发也不会闪现）
        suppressDropdownAvatar();

        // 密码输入框
        mPwdBox = new FrameLayout(ctx);
        mPwdBox.setPadding(UiDsl.dp(ctx, 6f), 0, UiDsl.dp(ctx, 6f), 0);
        card.addView(mPwdBox, UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.dp(ctx, 50f), 0f, 8f));

        mSnapshot.recordStyleOnly(mNativePwdEt);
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

        // 忘记密码
        if (mNativeForgotTv != null && mNativeForgotTv.getVisibility() == View.VISIBLE) {
            LinearLayout forgotRow = new LinearLayout(ctx);
            forgotRow.setOrientation(LinearLayout.HORIZONTAL);
            forgotRow.setGravity(Gravity.END);
            mForgotBtn = new TextView(ctx);
            mForgotBtn.setText("忘记密码");
            mForgotBtn.setTextSize(12.5f);
            mForgotBtn.setPadding(UiDsl.dp(ctx, 6f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f));
            mForgotBtn.setOnClickListener(v -> {
                try { mNativeForgotTv.performClick(); } catch (Throwable ignored) {}
            });
            forgotRow.addView(mForgotBtn);
            card.addView(forgotRow, UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 2f));
        }

        // 隐私协议行
        if (mNativePrivacyRow != null) {
            mSnapshot.moveTo(mNativePrivacyRow, card,
                    UiDsl.linearLp(ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8f, 2f));
            mNativePrivacyRow.setVisibility(View.VISIBLE);
        }

        // 账号框监听：同步登录按钮态 + 自动获取对应 QQ 头像 + 确保左侧小头像持续隐藏
        TextWatcher accountWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateRoundBtnActive();
                keepDropdownAvatarHidden();
                scheduleAvatarSync(s != null ? s.toString().trim() : "");
            }
        };
        TextWatcher pwdWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateRoundBtnActive();
            }
        };
        mSnapshot.addTextWatcher(mNativeAccountEt, accountWatcher);
        mSnapshot.addTextWatcher(mNativePwdEt, pwdWatcher);
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        if (mAvatarRing != null) {
            mAvatarRing.setBackground(UiDsl.roundedRect(ctx, Color.TRANSPARENT, 999f, theme.primaryStrokeColor, 1.5f));
        }
        if (mAccountBox != null) {
            mAccountBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
        }
        if (mPwdBox != null) {
            mPwdBox.setBackground(UiDsl.roundedRect(ctx, theme.inputBgColor, 16f, theme.inputStrokeColor, 1f));
        }
        if (mNativeAccountEt != null) {
            mNativeAccountEt.setTextColor(theme.textPrimary);
            mNativeAccountEt.setHintTextColor(theme.textHint);
        }
        if (mNativePwdEt != null) {
            mNativePwdEt.setTextColor(theme.textPrimary);
            mNativePwdEt.setHintTextColor(theme.textHint);
        }
        if (mForgotBtn != null) mForgotBtn.setTextColor(theme.accentTextColor);

        tintChildImageViews(mNativePwdRow, theme.textSecondary);
        tintChildTextViews(mNativePrivacyRow, theme.textSecondary);
        updateRoundBtnActive();

        // 首次挂载或预填了账号时立刻同步头像
        String initText = (mNativeAccountEt != null && mNativeAccountEt.getText() != null)
                ? mNativeAccountEt.getText().toString().trim() : "";
        if (LogoImageHelper.isValidQqNumber(initText)) {
            scheduleAvatarSync(initText);
        } else {
            showDefaultPenguin(ctx);
        }
    }

    @Override
    protected void onDetachChild() {
        mAvatarReqSeq.incrementAndGet();
        if (mPendingAvatarTask != null) {
            mUiHandler.removeCallbacks(mPendingAvatarTask);
            mPendingAvatarTask = null;
        }
        mDisplayedUin = "";
    }

    private void scheduleAvatarSync(final String rawInput) {
        if (mPendingAvatarTask != null) {
            mUiHandler.removeCallbacks(mPendingAvatarTask);
            mPendingAvatarTask = null;
        }
        if (mAvatarIv == null || mShellRoot == null) return;
        final Context ctx = mShellRoot.getContext();

        if (!LogoImageHelper.isValidQqNumber(rawInput)) {
            mAvatarReqSeq.incrementAndGet();
            if (!mDisplayedUin.isEmpty() || mAvatarIv.getDrawable() == null) {
                mDisplayedUin = "";
                showDefaultPenguin(ctx);
            }
            return;
        }

        if (rawInput.equals(mDisplayedUin)) {
            return;
        }

        // 命中内存缓存直接秒切，无需等待防抖
        Bitmap cached = LogoImageHelper.getCachedQqAvatar(rawInput);
        if (cached != null) {
            mAvatarReqSeq.incrementAndGet();
            mDisplayedUin = rawInput;
            setAvatarWithFade(cached);
            return;
        }

        final int seq = mAvatarReqSeq.incrementAndGet();
        mPendingAvatarTask = () -> {
            if (!mAttached || seq != mAvatarReqSeq.get()) return;
            LogoImageHelper.loadQqAvatarAsync(rawInput, (uin, bmp) -> {
                if (!mAttached || seq != mAvatarReqSeq.get() || mAvatarIv == null) return;
                if (bmp != null) {
                    mDisplayedUin = uin;
                    setAvatarWithFade(bmp);
                } else {
                    mDisplayedUin = "";
                    showDefaultPenguin(ctx);
                }
            });
        };
        mUiHandler.postDelayed(mPendingAvatarTask, AVATAR_DEBOUNCE_MS);
    }

    private void showDefaultPenguin(Context ctx) {
        if (mAvatarIv == null || ctx == null) return;
        Bitmap penguin = LogoImageHelper.loadDefaultPenguinAvatar(ctx);
        if (penguin != null) {
            setAvatarWithFade(penguin);
        }
    }

    private void setAvatarWithFade(Bitmap bmp) {
        if (mAvatarIv == null || bmp == null) return;
        mAvatarIv.animate().cancel();
        mAvatarIv.setAlpha(0.65f);
        mAvatarIv.setImageBitmap(bmp);
        mAvatarIv.animate().alpha(1.0f).setDuration(160L).start();
    }

    /**
     * 砍掉 NewStyleDropdownView 左侧小头像容器 h（设为 0x0 + alpha=0 + GONE，原版复用调用也不会闪出）
     */
    private void suppressDropdownAvatar() {
        View box = mNativeDropdownAvatarBox;
        if (box == null) return;
        mSnapshot.recordStyleOnly(box);
        final ViewGroup.LayoutParams origLp = box.getLayoutParams();
        final int origW = origLp != null ? origLp.width : ViewGroup.LayoutParams.WRAP_CONTENT;
        final int origH = origLp != null ? origLp.height : ViewGroup.LayoutParams.WRAP_CONTENT;
        mSnapshot.addCleanup(() -> {
            try {
                ViewGroup.LayoutParams lp = box.getLayoutParams();
                if (lp != null) {
                    lp.width = origW;
                    lp.height = origH;
                    box.setLayoutParams(lp);
                }
            } catch (Throwable ignored) {}
        });

        box.setAlpha(0f);
        box.setVisibility(View.GONE);
        if (origLp != null) {
            origLp.width = 0;
            origLp.height = 0;
            box.setLayoutParams(origLp);
        }
    }

    private void keepDropdownAvatarHidden() {
        final View box = mNativeDropdownAvatarBox;
        if (box == null) return;
        box.setVisibility(View.GONE);
        box.post(() -> {
            if (mAttached && box.getVisibility() != View.GONE) {
                box.setVisibility(View.GONE);
            }
        });
    }

    /**
     * 精准查找 NewStyleDropdownView 内部承载左侧小头像的 FrameLayout (字段 h，包含 QQProAvatarView)
     */
    private static View findDropdownAvatarContainer(View dropdownView) {
        if (dropdownView == null) return null;
        for (Class<?> cur = dropdownView.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (FrameLayout.class.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(dropdownView);
                        if (val instanceof FrameLayout && containsTypeSuffix((ViewGroup) val, "QQProAvatarView")) {
                            return (View) val;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return null;
    }

    private static boolean containsTypeSuffix(ViewGroup vg, String suffix) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null) continue;
            if (c.getClass().getName().endsWith(suffix)) return true;
            if (c instanceof ViewGroup && containsTypeSuffix((ViewGroup) c, suffix)) return true;
        }
        return false;
    }

    /**
     * 修复密码框小眼睛 (R) 与清空叉叉 (S) 被压扁的问题：
     * 保留原 LayoutParams 水平对齐规则，强制 FIT_CENTER + 38dp 正方热区 + 四边等比 9dp 内边距 + 垂直居中。
     */
    private void normalizePwdActionIcons(Context ctx, ViewGroup pwdRow) {
        if (pwdRow == null) return;
        int boxSize = UiDsl.dp(ctx, 38f);
        int pad = UiDsl.dp(ctx, 9f);

        for (int i = 0; i < pwdRow.getChildCount(); i++) {
            View child = pwdRow.getChildAt(i);
            if (!(child instanceof ImageView)) continue;
            final ImageView iv = (ImageView) child;
            mSnapshot.recordStyleOnly(iv);

            final ImageView.ScaleType origScale = iv.getScaleType();
            final ViewGroup.LayoutParams lp = iv.getLayoutParams();
            final int origW = lp != null ? lp.width : ViewGroup.LayoutParams.WRAP_CONTENT;
            final int origH = lp != null ? lp.height : ViewGroup.LayoutParams.WRAP_CONTENT;
            final int origTopM = (lp instanceof ViewGroup.MarginLayoutParams) ? ((ViewGroup.MarginLayoutParams) lp).topMargin : 0;
            final int origBotM = (lp instanceof ViewGroup.MarginLayoutParams) ? ((ViewGroup.MarginLayoutParams) lp).bottomMargin : 0;

            mSnapshot.addCleanup(() -> {
                try {
                    iv.setScaleType(origScale);
                    ViewGroup.LayoutParams curLp = iv.getLayoutParams();
                    if (curLp != null) {
                        curLp.width = origW;
                        curLp.height = origH;
                        if (curLp instanceof ViewGroup.MarginLayoutParams) {
                            ((ViewGroup.MarginLayoutParams) curLp).topMargin = origTopM;
                            ((ViewGroup.MarginLayoutParams) curLp).bottomMargin = origBotM;
                        }
                        iv.setLayoutParams(curLp);
                    }
                } catch (Throwable ignored) {}
            });

            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setPadding(pad, pad, pad, pad);
            if (lp != null) {
                lp.width = boxSize;
                lp.height = boxSize;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).topMargin = 0;
                    ((ViewGroup.MarginLayoutParams) lp).bottomMargin = 0;
                }
                if (lp instanceof RelativeLayout.LayoutParams) {
                    ((RelativeLayout.LayoutParams) lp).addRule(RelativeLayout.CENTER_VERTICAL);
                } else if (lp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
                } else if (lp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) lp).gravity |= Gravity.CENTER_VERTICAL;
                }
                iv.setLayoutParams(lp);
            }
        }
    }

    private void normalizeEditTextVerticalCenter(EditText et) {
        if (et == null) return;
        final int origGravity = et.getGravity();
        final ViewGroup.LayoutParams origLp = et.getLayoutParams();
        final int origTopMargin = (origLp instanceof ViewGroup.MarginLayoutParams)
                ? ((ViewGroup.MarginLayoutParams) origLp).topMargin : 0;
        final int origBottomMargin = (origLp instanceof ViewGroup.MarginLayoutParams)
                ? ((ViewGroup.MarginLayoutParams) origLp).bottomMargin : 0;
        final int origHeight = origLp != null ? origLp.height : ViewGroup.LayoutParams.WRAP_CONTENT;

        mSnapshot.addCleanup(() -> {
            try {
                et.setGravity(origGravity);
                ViewGroup.LayoutParams lp = et.getLayoutParams();
                if (lp != null) {
                    lp.height = origHeight;
                    if (lp instanceof ViewGroup.MarginLayoutParams) {
                        ((ViewGroup.MarginLayoutParams) lp).topMargin = origTopMargin;
                        ((ViewGroup.MarginLayoutParams) lp).bottomMargin = origBottomMargin;
                    }
                    et.setLayoutParams(lp);
                }
            } catch (Throwable ignored) {}
        });

        et.setPadding(et.getPaddingLeft(), 0, et.getPaddingRight(), 0);
        et.setGravity(Gravity.CENTER);
        if (origLp != null) {
            origLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (origLp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) origLp).topMargin = 0;
                ((ViewGroup.MarginLayoutParams) origLp).bottomMargin = 0;
            }
            if (origLp instanceof RelativeLayout.LayoutParams) {
                ((RelativeLayout.LayoutParams) origLp).addRule(RelativeLayout.CENTER_VERTICAL);
            } else if (origLp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) origLp).gravity = Gravity.CENTER;
            } else if (origLp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) origLp).gravity = Gravity.CENTER_VERTICAL;
            }
            et.setLayoutParams(origLp);
        }
    }

    private void updateRoundBtnActive() {
        if (mRoundBtn == null || mNativeAccountEt == null || mNativePwdEt == null) return;
        boolean ready = !TextUtils.isEmpty(mNativeAccountEt.getText()) && !TextUtils.isEmpty(mNativePwdEt.getText());
        mRoundBtn.setActive(ready);
    }

    private void tintChildImageViews(View root, int color) {
        if (!(root instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ImageView) {
                mSnapshot.recordStyleOnly(c);
                ((ImageView) c).setColorFilter(color);
            } else if (c instanceof ViewGroup) {
                tintChildImageViews(c, color);
            }
        }
    }
}