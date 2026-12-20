package com.tencent.qqnt.patch.uiengine.login;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.PressMotion;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 账号问题帮助页 (LoginHelpFragment) 液态玻璃适配器：
 * - 列表由 LiveData 异步填充，进入时保留前页高度占位，待首帧列表行就绪后再平滑 morph 到完整高度（带超时兜底）。
 */
final class LoginHelpRenderer extends LoginShellBase {

    private static final int FALLBACK_BACK_BTN = 0x7f0a478d;
    private static final int TAG_ROW_GUARD = 0x5A5A8001;
    private static final int TAG_ROW_BG = 0x5A5A8002;
    private static final long HELP_WAIT_TIMEOUT_MS = 280L;
    private static final long ENTER_ANIM_DURATION_MS = 260L;

    private TextView mCardTitleTv;
    private View mTitleHairline;
    private TextView mFeedbackGlassBtn;

    private ViewGroup mNativeRecyclerView;
    private TextView mNativeFeedbackTv;
    private View mNativeBackBtn;
    private TextView mNativeTitleTv;

    private UiTheme mTheme;

    private boolean mWaitingForRows = false;
    private boolean mEnterTriggerPosted = false;
    private int mPendingStartCardH = -1;
    private ValueAnimator mEnterAnim;
    private final Runnable mWaitTimeoutTask = this::triggerDelayedEnterAnim;

    LoginHelpRenderer() {
        super("zzz_custom_login_help_shell");
    }

    @Override
    protected boolean useRoundActionButton() {
        return false;
    }

    @Override
    protected boolean allowEnterTransition() {
        return false;
    }

    @Override
    protected boolean centerVerticallyInLandscape() {
        return true;
    }

    @Override
    protected void onEnterSnapshotSkipped(LoginTransitionManager.Snapshot snap) {
        if (snap == null || snap.cardHeightPx <= 0 || mCardContainer == null || mNativeRecyclerView == null) {
            return;
        }
        mPendingStartCardH = snap.cardHeightPx;
        mWaitingForRows = true;
        mEnterTriggerPosted = false;

        mCardContainer.setClipChildren(true);
        mCardContainer.setClipToPadding(true);
        mCardContainer.setAnimatedHeight(mPendingStartCardH);
        setContentAlpha(0f);

        if (mNativeRecyclerView.getChildCount() > 0) {
            mEnterTriggerPosted = true;
            mNativeRecyclerView.post(this::triggerDelayedEnterAnim);
        } else {
            mNativeRecyclerView.postDelayed(mWaitTimeoutTask, HELP_WAIT_TIMEOUT_MS);
        }
    }

    @Override
    protected boolean bindNativeViews(Object fragment, ViewGroup root) {
        if (fragment == null || root == null) return false;

        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (!(val instanceof View)) continue;
                    View v = (View) val;
                    String typeName = f.getType().getName();
                    if (mNativeRecyclerView == null && v instanceof ViewGroup
                            && (typeName.endsWith("QUISettingsRecyclerView") || typeName.endsWith("RecyclerView"))) {
                        mNativeRecyclerView = (ViewGroup) v;
                    } else if (mNativeFeedbackTv == null && val instanceof TextView
                            && !(val instanceof android.widget.Button)) {
                        mNativeFeedbackTv = (TextView) val;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (mNativeRecyclerView == null) {
            View rv = LoginViewFinder.findViewByTypeSuffix(root, "QUISettingsRecyclerView");
            if (rv instanceof ViewGroup) mNativeRecyclerView = (ViewGroup) rv;
        }
        if (mNativeRecyclerView == null) return false;

        mNativeBackBtn = LoginViewFinder.findBackButton(
                root, FALLBACK_BACK_BTN, mNativeRecyclerView, mNativeFeedbackTv);
        mNativeTitleTv = findTitleTextView(root);
        return true;
    }

    private TextView findTitleTextView(View v) {
        if (v == null || v == mNativeRecyclerView || v == mNativeFeedbackTv || v == mNativeBackBtn) {
            return null;
        }
        if (v instanceof TextView && !(v instanceof android.widget.Button)) {
            TextView tv = (TextView) v;
            if (!tv.hasOnClickListeners() && !LoginViewFinder.extractTextAnyVisibility(tv).isEmpty()) {
                return tv;
            }
            return null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findTitleTextView(vg.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }

    @Override protected View getNativeLoginButton() { return null; }
    @Override protected View getNativeBottomActions() { return null; }
    @Override protected View getNativeBackButton() { return mNativeBackBtn; }

    @Override
    protected void populateCard(Context ctx, LinearLayout card, UiTheme theme) {
        String title = LoginViewFinder.extractVisibleText(mNativeTitleTv);
        if (title.isEmpty()) title = "账号问题帮助";

        mCardTitleTv = new TextView(ctx);
        mCardTitleTv.setText(title);
        mCardTitleTv.setTextSize(21f);
        mCardTitleTv.setLetterSpacing(0.05f);
        mCardTitleTv.getPaint().setFakeBoldText(true);
        mCardTitleTv.setGravity(Gravity.CENTER);
        card.addView(mCardTitleTv, UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 2f, 12f));

        mTitleHairline = new View(ctx);
        LinearLayout.LayoutParams lineLp = UiDsl.linearLp(
                ctx, ViewGroup.LayoutParams.MATCH_PARENT, UiDsl.hairlinePx(ctx), 0f, 14f);
        int sideInset = UiDsl.dp(ctx, 16f);
        lineLp.leftMargin = sideInset;
        lineLp.rightMargin = sideInset;
        card.addView(mTitleHairline, lineLp);

        mSnapshot.moveTo(mNativeRecyclerView, card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mNativeRecyclerView.setBackground(null);
        mNativeRecyclerView.setPadding(0, 0, 0, 0);
        mNativeRecyclerView.setVisibility(View.VISIBLE);

        final boolean origNested = mNativeRecyclerView.isNestedScrollingEnabled();
        mNativeRecyclerView.setNestedScrollingEnabled(false);
        mSnapshot.addCleanup(() -> {
            mNativeRecyclerView.setNestedScrollingEnabled(origNested);
            mNativeRecyclerView.setOnHierarchyChangeListener(null);
        });

        attachRowSync(ctx);
    }

    @Override
    protected View buildCustomBottomView(Context ctx, UiTheme theme) {
        if (mNativeFeedbackTv == null || mNativeFeedbackTv.getVisibility() != View.VISIBLE) {
            return null;
        }
        String label = LoginViewFinder.extractTextAnyVisibility(mNativeFeedbackTv);
        if (label.isEmpty()) label = "问题反馈";

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER);
        UiDsl.disableClipping(wrap);

        mFeedbackGlassBtn = new TextView(ctx);
        mFeedbackGlassBtn.setText(label);
        mFeedbackGlassBtn.setTextSize(13f);
        mFeedbackGlassBtn.setGravity(Gravity.CENTER);
        int ph = UiDsl.dp(ctx, 20f);
        mFeedbackGlassBtn.setPadding(ph, 0, ph, 0);
        PressMotion.attach(mFeedbackGlassBtn, PressMotion.SCALE_PILL);
        mFeedbackGlassBtn.setOnClickListener(v -> {
            try { mNativeFeedbackTv.performClick(); } catch (Throwable ignored) {}
        });

        wrap.addView(mFeedbackGlassBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, UiDsl.dp(ctx, 38f)));
        return wrap;
    }

    @Override
    protected void onApplyChildTheme(Context ctx, UiTheme theme) {
        mTheme = theme;
        if (mCardTitleTv != null) mCardTitleTv.setTextColor(theme.textPrimary);
        if (mTitleHairline != null) mTitleHairline.setBackground(UiDsl.hairlineDividerDrawable(theme));
        if (mFeedbackGlassBtn != null) {
            mFeedbackGlassBtn.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, mFeedbackGlassBtn, theme, 999f, false));
            mFeedbackGlassBtn.setTextColor(theme.textPrimary);
        }
        if (mNativeRecyclerView != null) {
            for (int i = 0; i < mNativeRecyclerView.getChildCount(); i++) {
                styleHelpRow(ctx, mNativeRecyclerView.getChildAt(i), true);
            }
        }
    }

    @Override
    protected void onDetachChild() {
        cancelEnterAnim();
        mTheme = null;
    }

    private void triggerDelayedEnterAnim() {
        if (!mWaitingForRows) return;
        mWaitingForRows = false;
        if (mNativeRecyclerView != null) {
            mNativeRecyclerView.removeCallbacks(mWaitTimeoutTask);
        }
        if (!mAttached || mCardContainer == null) {
            finishEnterVisualState();
            return;
        }

        final int startH = mPendingStartCardH;
        mPendingStartCardH = -1;
        int cardW = mCardContainer.getWidth();
        if (cardW <= 0) cardW = mCardContainer.getMeasuredWidth();
        if (startH <= 0 || cardW <= 0) {
            finishEnterVisualState();
            return;
        }

        mCardContainer.setAnimatedHeight(-1);
        int wSpec = View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        mCardContainer.measure(wSpec, hSpec);
        final int targetH = mCardContainer.getMeasuredHeight();
        if (targetH <= 0) {
            finishEnterVisualState();
            return;
        }

        final boolean animateHeight = Math.abs(targetH - startH) >= 2;
        if (animateHeight) {
            mCardContainer.setAnimatedHeight(startH);
        }

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(animateHeight ? ENTER_ANIM_DURATION_MS : 200L);
        anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        anim.addUpdateListener(a -> {
            if (!mAttached || mCardContainer == null) return;
            float t = (Float) a.getAnimatedValue();
            if (animateHeight) {
                int curH = Math.round(startH + (targetH - startH) * t);
                mCardContainer.setAnimatedHeight(curH);
            }
            float contentAlpha = animateHeight
                    ? Math.max(0f, Math.min(1f, (t - 0.14f) / 0.78f))
                    : t;
            setContentAlpha(contentAlpha);
            mCardContainer.invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mEnterAnim == animation) {
                    mEnterAnim = null;
                    finishEnterVisualState();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (mEnterAnim == animation) {
                    mEnterAnim = null;
                    finishEnterVisualState();
                }
            }
        });
        mEnterAnim = anim;
        anim.start();
    }

    private void cancelEnterAnim() {
        mWaitingForRows = false;
        mEnterTriggerPosted = false;
        mPendingStartCardH = -1;
        if (mNativeRecyclerView != null) {
            mNativeRecyclerView.removeCallbacks(mWaitTimeoutTask);
        }
        if (mEnterAnim != null) {
            ValueAnimator a = mEnterAnim;
            mEnterAnim = null;
            a.cancel();
        }
        finishEnterVisualState();
    }

    private void finishEnterVisualState() {
        if (mCardContainer != null) {
            mCardContainer.setAnimatedHeight(-1);
            UiDsl.disableClipping(mCardContainer);
            mCardContainer.invalidate();
        }
        setContentAlpha(1f);
    }

    private void setContentAlpha(float alpha) {
        if (mCardTitleTv != null) mCardTitleTv.setAlpha(alpha);
        if (mTitleHairline != null) mTitleHairline.setAlpha(alpha);
        if (mNativeRecyclerView != null) mNativeRecyclerView.setAlpha(alpha);
        if (mCustomBottomView != null) mCustomBottomView.setAlpha(alpha);
    }

    private void attachRowSync(final Context ctx) {
        for (int i = 0; i < mNativeRecyclerView.getChildCount(); i++) {
            installRowGuard(ctx, mNativeRecyclerView.getChildAt(i));
        }
        mNativeRecyclerView.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                installRowGuard(ctx, child);
                if (mWaitingForRows && !mEnterTriggerPosted) {
                    mEnterTriggerPosted = true;
                    mNativeRecyclerView.post(() -> triggerDelayedEnterAnim());
                }
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        });
    }

    private void installRowGuard(final Context ctx, final View row) {
        if (row == null) return;
        styleHelpRow(ctx, row, true);
        if (Boolean.TRUE.equals(row.getTag(TAG_ROW_GUARD))) return;
        row.setTag(TAG_ROW_GUARD, Boolean.TRUE);

        final ViewTreeObserver vto = row.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            if (mAttached) styleHelpRow(ctx, row, false);
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (mAttached) styleHelpRow(ctx, v, true);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (vto.isAlive()) vto.removeOnPreDrawListener(preDraw);
                    else v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {}
                v.setTag(TAG_ROW_GUARD, null);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private void styleHelpRow(Context ctx, View row, boolean force) {
        UiTheme theme = mTheme;
        if (row == null || theme == null) return;

        Object expectedBg = row.getTag(TAG_ROW_BG);
        if (force || row.getBackground() != expectedBg) {
            int pL = row.getPaddingLeft();
            int pT = row.getPaddingTop();
            int pR = row.getPaddingRight();
            int pB = row.getPaddingBottom();

            Drawable rowBg = buildRowGlassDrawable(ctx, theme);
            row.setTag(TAG_ROW_BG, rowBg);
            row.setBackground(rowBg);
            row.setPadding(pL, pT, pR, pB);
        }

        if (row instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) row;
            clearNestedBackgrounds(vg);
            List<TextView> texts = new ArrayList<>();
            List<ImageView> images = new ArrayList<>();
            collectRowContent(vg, texts, images);
            for (int i = 0; i < texts.size(); i++) {
                int color = (i == 0) ? theme.textPrimary : theme.textSecondary;
                if (texts.get(i).getCurrentTextColor() != color) {
                    texts.get(i).setTextColor(color);
                }
            }
            for (int i = 0; i < images.size(); i++) {
                int color = (i == 0) ? theme.textPrimary : theme.textSecondary;
                images.get(i).setColorFilter(color);
            }
        }
    }

    private static Drawable buildRowGlassDrawable(Context ctx, UiTheme theme) {
        int pressFill = theme.isNight
                ? Color.argb(56, 255, 255, 255)
                : Color.argb(32, 24, 34, 52);
        GradientDrawable normal = UiDsl.roundedRect(ctx, theme.inputBgColor, theme.inputRadiusDp, theme.inputStrokeColor, 1f);
        GradientDrawable pressed = UiDsl.roundedRect(ctx, blendOver(theme.inputBgColor, pressFill), theme.inputRadiusDp, theme.inputStrokeColor, 1f);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[0], normal);
        return sld;
    }

    private static int blendOver(int base, int overlay) {
        float oa = Color.alpha(overlay) / 255f;
        float inv = 1f - oa;
        int a = Math.min(255, Math.round(Color.alpha(base) + (255 - Color.alpha(base)) * oa));
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * oa);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * oa);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * oa);
        return Color.argb(a, r, g, b);
    }

    private static void clearNestedBackgrounds(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null || c.getClass().getName().endsWith("QUIBadge")) continue;
            if (c instanceof ViewGroup) {
                if (c.getBackground() != null) {
                    c.setBackground(null);
                }
                clearNestedBackgrounds((ViewGroup) c);
            }
        }
    }

    private static void collectRowContent(ViewGroup vg, List<TextView> texts, List<ImageView> images) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null || c.getClass().getName().endsWith("QUIBadge")) continue;
            if (c instanceof ImageView) {
                images.add((ImageView) c);
            } else if (c instanceof TextView) {
                texts.add((TextView) c);
            } else if (c instanceof ViewGroup) {
                collectRowContent((ViewGroup) c, texts, images);
            }
        }
    }
}