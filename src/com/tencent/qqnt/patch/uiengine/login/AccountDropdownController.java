package com.tencent.qqnt.patch.uiengine.login;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.BackdropStageView;
import com.tencent.qqnt.patch.uiengine.widget.GlassSupport;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.uiengine.widget.ViewSnapshot;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 历史账号下拉面板独立控制器：
 * - 负责悬浮容器坐标对齐（首帧防跳）、液态玻璃材质与条目样式
 * - 负责展开/收起平滑动画、被遮挡行透明联动及外部点击关闭
 * - 反射调用 AccountLoginAccountDropdown 唯一 public void() 收起方法（免疫混淆改名）
 */
final class AccountDropdownController {

    private static final long OPEN_ANIM_MS = 220L;
    private static final long CLOSE_ANIM_MS = 170L;
    private static final long OVERLAP_FADE_MS = 140L;
    private static final long GHOST_TTL_MS = 900L;
    private static final float GHOST_MAX_DIM = 720f;

    private static final PathInterpolator OPEN_INTERP = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final PathInterpolator CLOSE_INTERP = new PathInterpolator(0.4f, 0f, 1f, 1f);

    private static final int TOUCH_NONE = 0;
    private static final int TOUCH_PANEL = 1;
    private static final int TOUCH_ANCHOR = 2;
    private static final int TOUCH_OUTSIDE = 3;

    private static final int TAG_ROW_GUARD = 0x5A5A9501;
    private static final int TAG_ROW_BG = 0x5A5A9502;
    private static final int TAG_ROW_STATE = 0x5A5A9503;
    private static final int TAG_DEL_ICON = 0x5A5A9504;

    private final Activity mActivity;
    private final WeakReference<Object> mFragmentRef;
    private final ViewGroup mPanel;
    private final ViewGroup mList;
    private final View mDivider;

    private BackdropStageView mBackdrop;
    private View mAnchorBox;
    private EditText mAccountEt;
    private View mPwdBox;
    private View mForgotRow;
    private View mForgotClickable;
    private View mPrivacyRow;

    private DropdownOverlayLayout mOverlay;
    private ImageView mGhostView;
    private ViewTreeObserver mOverlayVto;
    private ViewTreeObserver.OnPreDrawListener mPreDrawListener;
    private View.OnLayoutChangeListener mAnchorLayoutListener;
    private View.OnLayoutChangeListener mOverlayLayoutListener;
    private LiquidGlassDrawable mGlassDrawable;
    private UiTheme mTheme;

    private Object mNativeDropdownHelper;
    private Method mNativeDismissMethod;

    private boolean mDetached = false;
    private boolean mIsOpen = false;
    private boolean mClosingSelf = false;
    private boolean mLastOverlapHidden = false;
    private int mPreDrawCancelStreak = 0;
    private int mHeightWaitStreak = 0;

    private float mPwdTargetAlpha = 1f;
    private float mForgotTargetAlpha = 1f;
    private float mPrivacyTargetAlpha = 1f;

    private ValueAnimator mOpenAnim;
    private ValueAnimator mSelfCloseAnim;
    private ValueAnimator mGhostAnim;

    private Bitmap mGhostBmp;
    private boolean mGhostReady = false;
    private long mGhostTimestampMs = 0L;
    private int mGhostLeft = 0;
    private int mGhostTop = 0;
    private int mGhostW = 0;
    private int mGhostH = 0;

    private int mTouchMode = TOUCH_NONE;

    private final int[] mBoxWinLoc = new int[2];
    private final int[] mOverlayWinLoc = new int[2];
    private final int[] mTmpWinLoc = new int[2];
    private final int[] mHitLoc = new int[2];

    AccountDropdownController(
            Activity activity,
            Object fragment,
            ViewGroup panel,
            ViewGroup list,
            View divider,
            BackdropStageView backdrop
    ) {
        this.mActivity = activity;
        this.mFragmentRef = new WeakReference<>(fragment);
        this.mPanel = panel;
        this.mList = list;
        this.mDivider = divider;
        this.mBackdrop = backdrop;
        resolveNativeDropdownHelper(fragment);
    }

    void bindTargets(
            View anchorBox,
            EditText accountEt,
            View pwdBox,
            View forgotRow,
            View forgotClickable,
            View privacyRow
    ) {
        this.mAnchorBox = anchorBox;
        this.mAccountEt = accountEt;
        this.mPwdBox = pwdBox;
        this.mForgotRow = forgotRow;
        this.mForgotClickable = forgotClickable;
        this.mPrivacyRow = privacyRow;
    }

    View buildOverlay(Context ctx, ViewSnapshot snapshot) {
        mOverlay = new DropdownOverlayLayout(ctx);
        UiDsl.disableClipping(mOverlay);
        mOverlay.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mGhostView = new ImageView(ctx);
        mGhostView.setScaleType(ImageView.ScaleType.FIT_XY);
        mGhostView.setVisibility(View.GONE);
        mGhostView.setClickable(false);
        mGhostView.setFocusable(false);
        mOverlay.addView(mGhostView, new RelativeLayout.LayoutParams(0, 0));

        RelativeLayout.LayoutParams panelLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        snapshot.moveTo(mPanel, mOverlay, panelLp);

        final boolean origClipToOutline = mPanel.getClipToOutline();
        final boolean origClickable = mPanel.isClickable();
        final ViewOutlineProvider origProvider = mPanel.getOutlineProvider();
        mPanel.setClickable(true);
        mPanel.setClipToOutline(true);
        mPanel.setPadding(0, 0, 0, 0);
        snapshot.addCleanup(() -> {
            try {
                resetTransforms(mPanel);
                mPanel.setClickable(origClickable);
                mPanel.setClipToOutline(origClipToOutline);
                mPanel.setOutlineProvider(origProvider);
            } catch (Throwable ignored) {}
        });

        if (mDivider != null) {
            snapshot.recordStyleOnly(mDivider);
            mDivider.setBackgroundColor(Color.TRANSPARENT);
            mDivider.setVisibility(View.GONE);
        }

        if (mList != null) {
            snapshot.recordStyleOnly(mList);
            mList.setBackgroundColor(Color.TRANSPARENT);
            mList.setPadding(0, 0, 0, 0);
            attachRowSync(ctx, snapshot);
        }

        if (mAnchorBox != null) {
            mAnchorLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!mDetached) syncDropdownGeometry();
            };
            mAnchorBox.addOnLayoutChangeListener(mAnchorLayoutListener);
        }

        mOverlayLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (!mDetached && ((r - l) != (or - ol) || (b - t) != (ob - ot))) {
                discardGhost();
                syncDropdownGeometry();
            }
        };
        mOverlay.addOnLayoutChangeListener(mOverlayLayoutListener);

        mOverlayVto = mOverlay.getViewTreeObserver();
        mPreDrawListener = this::onOverlayPreDraw;
        mOverlayVto.addOnPreDrawListener(mPreDrawListener);

        return mOverlay;
    }

    void applyTheme(Context ctx, BackdropStageView backdrop, UiTheme theme) {
        if (mDetached || theme == null) return;
        this.mBackdrop = backdrop;
        this.mTheme = theme;
        discardGhost();

        final float radiusPx = UiDsl.dp(ctx, theme.inputRadiusDp);
        mPanel.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                if (view.getWidth() > 0 && view.getHeight() > 0) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                }
            }
        });
        mGlassDrawable = new LiquidGlassDrawable(
                ctx, mBackdrop, mPanel, theme, theme.inputRadiusDp, false)
                .setTintAlphaScale(theme.isNight ? 1.15f : 1.25f);
        mPanel.setBackground(mGlassDrawable);

        if (mList != null) {
            for (int i = 0; i < mList.getChildCount(); i++) {
                styleRow(ctx, mList.getChildAt(i), true);
            }
        }
        syncDropdownGeometry();
        mPanel.invalidate();
    }

    void onResume() {
        if (mDetached) return;
        syncDropdownGeometry();
        if (mPanel.getVisibility() == View.VISIBLE) {
            if (!mClosingSelf && mOpenAnim == null && mPanel.getAlpha() < 0.99f) {
                mPanel.setAlpha(1f);
            }
            mPanel.invalidate();
            syncOverlapFade(true);
        } else if (mLastOverlapHidden) {
            syncOverlapFade(false);
        }
    }

    void detach() {
        if (mDetached) return;
        mDetached = true;

        cancelOpenAnim();
        cancelSelfCloseAnim();
        cancelGhostAnim();
        discardGhost();

        if (mPreDrawListener != null) {
            try {
                if (mOverlayVto != null && mOverlayVto.isAlive()) {
                    mOverlayVto.removeOnPreDrawListener(mPreDrawListener);
                } else if (mOverlay != null) {
                    mOverlay.getViewTreeObserver().removeOnPreDrawListener(mPreDrawListener);
                }
            } catch (Throwable ignored) {}
            mPreDrawListener = null;
            mOverlayVto = null;
        }
        if (mAnchorBox != null && mAnchorLayoutListener != null) {
            mAnchorBox.removeOnLayoutChangeListener(mAnchorLayoutListener);
            mAnchorLayoutListener = null;
        }
        if (mOverlay != null && mOverlayLayoutListener != null) {
            mOverlay.removeOnLayoutChangeListener(mOverlayLayoutListener);
            mOverlayLayoutListener = null;
        }
        if (mList != null) {
            mList.setOnHierarchyChangeListener(null);
        }

        resetTransforms(mPanel);
        resetAlphaImmediate(mPwdBox);
        resetAlphaImmediate(mForgotRow);
        resetAlphaImmediate(mPrivacyRow);
        if (mForgotClickable != null) mForgotClickable.setClickable(true);

        mIsOpen = false;
        mClosingSelf = false;
        mLastOverlapHidden = false;
        mTouchMode = TOUCH_NONE;
        mNativeDropdownHelper = null;
        mNativeDismissMethod = null;
        mGlassDrawable = null;
        mTheme = null;
        mGhostView = null;
        mOverlay = null;
    }

    private boolean onOverlayPreDraw() {
        if (mDetached) return true;
        boolean visible = (mPanel.getVisibility() == View.VISIBLE);

        if (visible) {
            boolean geoChanged = syncDropdownGeometry();
            if (!mIsOpen) {
                cancelGhostAnim();
                mPanel.setAlpha(0f);
                if (geoChanged && mPreDrawCancelStreak < 3) {
                    mPreDrawCancelStreak++;
                    return false;
                }
                mPreDrawCancelStreak = 0;
                if (mPanel.getHeight() <= 0 && mHeightWaitStreak < 2) {
                    mHeightWaitStreak++;
                    mPanel.requestLayout();
                    return false;
                }
                mHeightWaitStreak = 0;
                mIsOpen = true;
                mClosingSelf = false;
                syncOverlapFade(true);
                startOpenAnim();
                return true;
            }
            if (geoChanged && mPreDrawCancelStreak < 3) {
                mPreDrawCancelStreak++;
                return false;
            }
            mPreDrawCancelStreak = 0;
            mHeightWaitStreak = 0;
            if (!mClosingSelf) {
                if (mOpenAnim == null && mPanel.getAlpha() < 0.99f) {
                    mPanel.setAlpha(1f);
                }
                syncOverlapFade(true);
            }
            return true;
        }

        mPreDrawCancelStreak = 0;
        mHeightWaitStreak = 0;
        if (mIsOpen) {
            boolean wasSelfClosing = mClosingSelf;
            mIsOpen = false;
            mClosingSelf = false;
            mTouchMode = TOUCH_NONE;
            cancelOpenAnim();
            cancelSelfCloseAnim();
            resetTransforms(mPanel);
            syncOverlapFade(false);
            if (!wasSelfClosing) {
                playGhostCloseIfAvailable();
            } else {
                discardGhost();
            }
        }
        return true;
    }

    private boolean syncDropdownGeometry() {
        if (mOverlay == null || mAnchorBox == null) return false;
        int boxW = mAnchorBox.getWidth();
        int boxH = mAnchorBox.getHeight();
        if (boxW <= 0 || boxH <= 0 || mOverlay.getWidth() <= 0) return false;

        mAnchorBox.getLocationInWindow(mBoxWinLoc);
        mOverlay.getLocationInWindow(mOverlayWinLoc);

        int targetLeft = mBoxWinLoc[0] - mOverlayWinLoc[0];
        int targetTop = mBoxWinLoc[1] - mOverlayWinLoc[1] + boxH + UiDsl.dp(mOverlay.getContext(), 6f);

        ViewGroup.LayoutParams lp = mPanel.getLayoutParams();
        if (!(lp instanceof RelativeLayout.LayoutParams)) return false;
        RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) lp;
        if (rlp.width != boxW || rlp.leftMargin != targetLeft || rlp.topMargin != targetTop || rlp.rightMargin != 0) {
            rlp.width = boxW;
            rlp.leftMargin = targetLeft;
            rlp.topMargin = targetTop;
            rlp.rightMargin = 0;
            mPanel.setLayoutParams(rlp);
            mPanel.invalidate();
            return true;
        }
        return false;
    }

    private void startOpenAnim() {
        cancelOpenAnim();
        cancelSelfCloseAnim();
        if (mDetached) return;

        mPanel.setPivotX(mPanel.getWidth() * 0.5f);
        mPanel.setPivotY(0f);

        final float startAlpha = mPanel.getAlpha();
        final float startScaleY = (startAlpha > 0.05f) ? mPanel.getScaleY() : 0.90f;
        final float startScaleX = (startAlpha > 0.05f) ? mPanel.getScaleX() : 0.97f;
        final float startTransY = (startAlpha > 0.05f) ? mPanel.getTranslationY() : -UiDsl.dp(mPanel.getContext(), 8f);

        mPanel.setScaleX(startScaleX);
        mPanel.setScaleY(startScaleY);
        mPanel.setTranslationY(startTransY);

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(OPEN_ANIM_MS);
        anim.setInterpolator(OPEN_INTERP);
        anim.addUpdateListener(a -> {
            if (mDetached) return;
            float t = (Float) a.getAnimatedValue();
            mPanel.setAlpha(startAlpha + (1f - startAlpha) * t);
            mPanel.setScaleX(startScaleX + (1f - startScaleX) * t);
            mPanel.setScaleY(startScaleY + (1f - startScaleY) * t);
            mPanel.setTranslationY(startTransY * (1f - t));
            mPanel.invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mOpenAnim == animation) {
                    mOpenAnim = null;
                    if (!mDetached && mIsOpen && !mClosingSelf) {
                        resetTransforms(mPanel);
                        mPanel.invalidate();
                    }
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (mOpenAnim == animation) {
                    mOpenAnim = null;
                }
            }
        });
        mOpenAnim = anim;
        anim.start();
    }

    private void triggerAnimatedDismiss() {
        if (mDetached || !mIsOpen || mClosingSelf) return;
        mClosingSelf = true;
        mTouchMode = TOUCH_NONE;
        cancelOpenAnim();
        discardGhost();
        syncOverlapFade(false);

        mPanel.setPivotX(mPanel.getWidth() * 0.5f);
        mPanel.setPivotY(0f);

        final float startAlpha = mPanel.getAlpha();
        final float startScaleX = mPanel.getScaleX();
        final float startScaleY = mPanel.getScaleY();
        final float startTransY = mPanel.getTranslationY();
        final float endTransY = -UiDsl.dp(mPanel.getContext(), 6f);

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(CLOSE_ANIM_MS);
        anim.setInterpolator(CLOSE_INTERP);
        anim.addUpdateListener(a -> {
            if (mDetached) return;
            float t = (Float) a.getAnimatedValue();
            mPanel.setAlpha(startAlpha * (1f - t));
            mPanel.setScaleX(startScaleX + (0.98f - startScaleX) * t);
            mPanel.setScaleY(startScaleY + (0.92f - startScaleY) * t);
            mPanel.setTranslationY(startTransY + (endTransY - startTransY) * t);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mSelfCloseAnim != animation) return;
                mSelfCloseAnim = null;
                if (mDetached || !mClosingSelf) return;
                invokeNativeDismiss();
                mIsOpen = (mPanel.getVisibility() == View.VISIBLE);
                mClosingSelf = false;
                resetTransforms(mPanel);
                clearFocusAndHideIme();
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (mSelfCloseAnim == animation) {
                    mSelfCloseAnim = null;
                }
            }
        });
        mSelfCloseAnim = anim;
        anim.start();
    }

    private void captureGhostSnapshot() {
        if (mDetached || mGhostView == null || mOpenAnim != null || mClosingSelf) return;
        if (mPanel.getVisibility() != View.VISIBLE || mPanel.getAlpha() < 0.85f) return;
        int w = mPanel.getWidth();
        int h = mPanel.getHeight();
        if (w <= 0 || h <= 0) return;

        ViewGroup.LayoutParams lp = mPanel.getLayoutParams();
        if (!(lp instanceof RelativeLayout.LayoutParams)) return;
        RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) lp;

        discardGhost();

        float scale = Math.min(1f, GHOST_MAX_DIM / Math.max(w, h));
        int bw = Math.max(1, Math.round(w * scale));
        int bh = Math.max(1, Math.round(h * scale));
        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.scale(scale, scale);
            float r = UiDsl.dp(mPanel.getContext(), mTheme != null ? mTheme.inputRadiusDp : 16f);
            Path clip = new Path();
            clip.addRoundRect(new RectF(0f, 0f, w, h), r, r, Path.Direction.CW);
            c.clipPath(clip);
            mPanel.draw(c);

            mGhostBmp = bmp;
            mGhostLeft = rlp.leftMargin;
            mGhostTop = rlp.topMargin;
            mGhostW = w;
            mGhostH = h;
            mGhostTimestampMs = SystemClock.uptimeMillis();
            mGhostReady = true;
        } catch (Throwable ignored) {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
            mGhostBmp = null;
            mGhostReady = false;
        }
    }

    private void playGhostCloseIfAvailable() {
        if (mDetached || mGhostView == null || !mGhostReady || mGhostBmp == null || mGhostBmp.isRecycled()) {
            discardGhost();
            return;
        }
        if ((SystemClock.uptimeMillis() - mGhostTimestampMs) > GHOST_TTL_MS) {
            discardGhost();
            return;
        }

        mGhostReady = false;
        RelativeLayout.LayoutParams glp = (RelativeLayout.LayoutParams) mGhostView.getLayoutParams();
        glp.width = mGhostW;
        glp.height = mGhostH;
        glp.leftMargin = mGhostLeft;
        glp.topMargin = mGhostTop;
        mGhostView.setLayoutParams(glp);
        mGhostView.setImageBitmap(mGhostBmp);
        resetTransforms(mGhostView);
        mGhostView.setPivotX(mGhostW * 0.5f);
        mGhostView.setPivotY(0f);
        mGhostView.setVisibility(View.VISIBLE);

        final float endTransY = -UiDsl.dp(mGhostView.getContext(), 6f);
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(CLOSE_ANIM_MS);
        anim.setInterpolator(CLOSE_INTERP);
        anim.addUpdateListener(a -> {
            if (mDetached || mGhostView == null) return;
            float t = (Float) a.getAnimatedValue();
            mGhostView.setAlpha(1f - t);
            mGhostView.setScaleX(1f - 0.02f * t);
            mGhostView.setScaleY(1f - 0.08f * t);
            mGhostView.setTranslationY(endTransY * t);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mGhostAnim == animation) {
                    mGhostAnim = null;
                    discardGhost();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (mGhostAnim == animation) {
                    mGhostAnim = null;
                }
            }
        });
        mGhostAnim = anim;
        anim.start();
    }

    private void cancelOpenAnim() {
        if (mOpenAnim != null) {
            ValueAnimator a = mOpenAnim;
            mOpenAnim = null;
            a.cancel();
        }
    }

    private void cancelSelfCloseAnim() {
        if (mSelfCloseAnim != null) {
            ValueAnimator a = mSelfCloseAnim;
            mSelfCloseAnim = null;
            a.cancel();
        }
    }

    private void cancelGhostAnim() {
        if (mGhostAnim != null) {
            ValueAnimator a = mGhostAnim;
            mGhostAnim = null;
            a.cancel();
        }
        discardGhost();
    }

    private void discardGhost() {
        mGhostReady = false;
        if (mGhostView != null) {
            mGhostView.setImageDrawable(null);
            mGhostView.setVisibility(View.GONE);
            resetTransforms(mGhostView);
        }
        if (mGhostBmp != null) {
            Bitmap old = mGhostBmp;
            mGhostBmp = null;
            if (!old.isRecycled()) {
                old.recycle();
            }
        }
    }

    private void syncOverlapFade(boolean open) {
        if (!open) {
            if (!mLastOverlapHidden) return;
            mLastOverlapHidden = false;
            mPwdTargetAlpha = animateAlphaIfChanged(mPwdBox, mPwdTargetAlpha, 1f);
            mForgotTargetAlpha = animateAlphaIfChanged(mForgotRow, mForgotTargetAlpha, 1f);
            mPrivacyTargetAlpha = animateAlphaIfChanged(mPrivacyRow, mPrivacyTargetAlpha, 1f);
            if (mForgotClickable != null && !mForgotClickable.isClickable()) {
                mForgotClickable.setClickable(true);
            }
            return;
        }

        mLastOverlapHidden = true;
        int dropBottom = 0;
        if (mPanel.getHeight() > 0) {
            mPanel.getLocationInWindow(mTmpWinLoc);
            dropBottom = mTmpWinLoc[1] + mPanel.getHeight();
        }
        if (dropBottom <= 0) {
            // 面板尚无有效高度时不隐藏下方控件，等下次布局完成后再精确判定
            mPwdTargetAlpha = animateAlphaIfChanged(mPwdBox, mPwdTargetAlpha, 1f);
            mForgotTargetAlpha = animateAlphaIfChanged(mForgotRow, mForgotTargetAlpha, 1f);
            mPrivacyTargetAlpha = animateAlphaIfChanged(mPrivacyRow, mPrivacyTargetAlpha, 1f);
            if (mForgotClickable != null && !mForgotClickable.isClickable()) {
                mForgotClickable.setClickable(true);
            }
            return;
        }

        int slop = UiDsl.dp(mPanel.getContext(), 2f);

        float pwdTarget = 1f;
        if (mPwdBox != null && mPwdBox.getHeight() > 0) {
            mPwdBox.getLocationInWindow(mTmpWinLoc);
            if (dropBottom > mTmpWinLoc[1] - slop) pwdTarget = 0f;
        }
        mPwdTargetAlpha = animateAlphaIfChanged(mPwdBox, mPwdTargetAlpha, pwdTarget);

        float forgotTarget = 1f;
        if (mForgotRow != null && mForgotRow.getHeight() > 0) {
            mForgotRow.getLocationInWindow(mTmpWinLoc);
            if (dropBottom > mTmpWinLoc[1] - slop) forgotTarget = 0f;
        }
        mForgotTargetAlpha = animateAlphaIfChanged(mForgotRow, mForgotTargetAlpha, forgotTarget);
        if (mForgotClickable != null) {
            boolean allowClick = forgotTarget > 0.5f;
            if (mForgotClickable.isClickable() != allowClick) {
                mForgotClickable.setClickable(allowClick);
            }
        }

        float privacyTarget = 1f;
        if (mPrivacyRow != null && mPrivacyRow.getHeight() > 0) {
            mPrivacyRow.getLocationInWindow(mTmpWinLoc);
            if (dropBottom > mTmpWinLoc[1] - slop) privacyTarget = 0f;
        }
        mPrivacyTargetAlpha = animateAlphaIfChanged(mPrivacyRow, mPrivacyTargetAlpha, privacyTarget);
    }

    private void resolveNativeDropdownHelper(Object fragment) {
        if (fragment == null) return;
        for (Class<?> cur = fragment.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (cur.getName().endsWith(".BaseLoginFragment")) break;
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(fragment);
                    if (val == null) continue;
                    String fn = f.getType().getName();
                    String rn = val.getClass().getName();
                    if (fn.endsWith("AccountLoginAccountDropdown") || rn.endsWith("AccountLoginAccountDropdown")) {
                        mNativeDropdownHelper = val;
                        for (Method m : val.getClass().getDeclaredMethods()) {
                            int mod = m.getModifiers();
                            if (Modifier.isPublic(mod) && !Modifier.isStatic(mod)
                                    && m.getParameterTypes().length == 0
                                    && m.getReturnType() == void.class) {
                                m.setAccessible(true);
                                mNativeDismissMethod = m;
                                break;
                            }
                        }
                        return;
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private void invokeNativeDismiss() {
        if (mNativeDropdownHelper == null) {
            resolveNativeDropdownHelper(mFragmentRef.get());
        }
        if (mNativeDropdownHelper != null && mNativeDismissMethod != null) {
            try {
                mNativeDismissMethod.invoke(mNativeDropdownHelper);
                return;
            } catch (Throwable ignored) {}
        }
        if (mPanel != null) {
            mPanel.setVisibility(View.GONE);
        }
    }

    private void clearFocusAndHideIme() {
        try {
            if (mAccountEt != null) {
                mAccountEt.clearFocus();
            }
            if (mActivity != null) {
                View focused = mActivity.getCurrentFocus();
                if (focused != null) focused.clearFocus();
                InputMethodManager imm = (InputMethodManager) mActivity.getSystemService(Context.INPUT_METHOD_SERVICE);
                View tokenView = (mAccountEt != null) ? mAccountEt : mOverlay;
                if (imm != null && tokenView != null) {
                    imm.hideSoftInputFromWindow(tokenView.getWindowToken(), 0);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void attachRowSync(final Context ctx, ViewSnapshot snapshot) {
        snapshot.addCleanup(() -> {
            if (mList != null) mList.setOnHierarchyChangeListener(null);
        });
        for (int i = 0; i < mList.getChildCount(); i++) {
            installRowGuard(ctx, mList.getChildAt(i));
        }
        mList.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override
            public void onChildViewAdded(View parent, View child) {
                installRowGuard(ctx, child);
            }

            @Override
            public void onChildViewRemoved(View parent, View child) {}
        });
    }

    private void installRowGuard(final Context ctx, final View row) {
        if (row == null) return;
        styleRow(ctx, row, true);
        if (Boolean.TRUE.equals(row.getTag(TAG_ROW_GUARD))) return;
        row.setTag(TAG_ROW_GUARD, Boolean.TRUE);

        final ViewTreeObserver vto = row.getViewTreeObserver();
        final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
            if (!mDetached) styleRow(ctx, row, false);
            return true;
        };
        vto.addOnPreDrawListener(preDraw);
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (!mDetached) styleRow(ctx, v, true);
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

    private void styleRow(Context ctx, View row, boolean force) {
        UiTheme theme = mTheme;
        if (row == null || theme == null || mList == null) return;

        int pos = getChildAdapterPosition(mList, row);
        if (pos < 0) pos = mList.indexOfChild(row);
        int count = getAdapterItemCount(mList);
        if (count <= 0) count = Math.max(1, mList.getChildCount());
        boolean drawDivider = (pos < count - 1);

        int ver = ThemeManager.getVersion();
        int stateKey = (ver << 8) ^ (pos << 1) ^ (drawDivider ? 1 : 0);

        Object expectedBg = row.getTag(TAG_ROW_BG);
        Object lastState = row.getTag(TAG_ROW_STATE);
        if (!force && row.getBackground() == expectedBg
                && lastState instanceof Integer && ((Integer) lastState) == stateKey) {
            return;
        }

        int pL = row.getPaddingLeft();
        int pT = row.getPaddingTop();
        int pR = row.getPaddingRight();
        int pB = row.getPaddingBottom();

        int pressFill = theme.isNight ? Color.argb(34, 255, 255, 255) : Color.argb(22, 24, 34, 52);
        Drawable rowBg = new DropdownRowDrawable(ctx, pressFill, drawDivider, theme.dividerColor);

        row.setTag(TAG_ROW_BG, rowBg);
        row.setTag(TAG_ROW_STATE, stateKey);
        row.setBackground(rowBg);
        row.setPadding(pL, pT, pR, pB);

        if (row instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) row;
            GlassSupport.normalizeAvatarViews(vg);
            List<TextView> texts = new ArrayList<>();
            List<ImageView> images = new ArrayList<>();
            collectRowChildren(vg, texts, images);
            for (int i = 0; i < texts.size(); i++) {
                int color = (i == 0) ? theme.textPrimary : theme.textSecondary;
                if (texts.get(i).getCurrentTextColor() != color) {
                    texts.get(i).setTextColor(color);
                }
            }
            for (ImageView iv : images) {
                Object delTag = iv.getTag(TAG_DEL_ICON);
                if (force || !(delTag instanceof Drawable) || iv.getDrawable() != delTag) {
                    Drawable chip = new CloseChipDrawable(ctx, theme, UiDsl.dp(ctx, 20f));
                    iv.clearColorFilter();
                    iv.setBackground(null);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setImageDrawable(chip);
                    iv.setTag(TAG_DEL_ICON, chip);
                }
            }
        }
    }

    private boolean hitView(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return false;
        }
        v.getLocationOnScreen(mHitLoc);
        return rawX >= mHitLoc[0] && rawX <= mHitLoc[0] + v.getWidth()
                && rawY >= mHitLoc[1] && rawY <= mHitLoc[1] + v.getHeight();
    }

    private final class DropdownOverlayLayout extends RelativeLayout {

        DropdownOverlayLayout(Context context) {
            super(context);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (ev == null || mDetached || !mIsOpen || mClosingSelf) {
                mTouchMode = TOUCH_NONE;
                return false;
            }

            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                float rx = ev.getRawX();
                float ry = ev.getRawY();
                if (hitView(mPanel, rx, ry)) {
                    mTouchMode = TOUCH_PANEL;
                    captureGhostSnapshot();
                } else if (hitView(mAnchorBox, rx, ry)) {
                    mTouchMode = TOUCH_ANCHOR;
                    captureGhostSnapshot();
                } else {
                    mTouchMode = TOUCH_OUTSIDE;
                }
            }

            boolean handled;
            if (mTouchMode == TOUCH_PANEL) {
                handled = super.dispatchTouchEvent(ev);
            } else if (mTouchMode == TOUCH_ANCHOR) {
                handled = false;
            } else if (mTouchMode == TOUCH_OUTSIDE) {
                if (act == MotionEvent.ACTION_UP) {
                    triggerAnimatedDismiss();
                }
                handled = true;
            } else {
                handled = false;
            }

            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                mTouchMode = TOUCH_NONE;
            }
            return handled;
        }
    }

    private static void collectRowChildren(ViewGroup vg, List<TextView> texts, List<ImageView> images) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c == null || c.getClass().getName().endsWith("QQProAvatarView")) continue;
            if (c instanceof ImageView) {
                images.add((ImageView) c);
            } else if (c instanceof TextView) {
                texts.add((TextView) c);
            } else if (c instanceof ViewGroup) {
                collectRowChildren((ViewGroup) c, texts, images);
            }
        }
    }

    private static float animateAlphaIfChanged(View v, float prevTarget, float target) {
        if (v == null || Math.abs(prevTarget - target) < 0.01f) return target;
        v.animate().cancel();
        v.animate().alpha(target).setDuration(OVERLAP_FADE_MS).start();
        return target;
    }

    private static void resetAlphaImmediate(View v) {
        if (v == null) return;
        v.animate().cancel();
        v.setAlpha(1f);
    }

    private static void resetTransforms(View v) {
        if (v == null) return;
        v.setAlpha(1f);
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.setTranslationY(0f);
    }

    private static int getChildAdapterPosition(ViewGroup rv, View child) {
        try {
            Method m = rv.getClass().getMethod("getChildAdapterPosition", View.class);
            Object res = m.invoke(rv, child);
            if (res instanceof Integer) return (Integer) res;
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int getAdapterItemCount(ViewGroup rv) {
        try {
            Object adapter = rv.getClass().getMethod("getAdapter").invoke(rv);
            if (adapter != null) {
                Object res = adapter.getClass().getMethod("getItemCount").invoke(adapter);
                if (res instanceof Integer) return (Integer) res;
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static final class DropdownRowDrawable extends Drawable {
        private final boolean mDrawDivider;
        private final float mHairlinePx;
        private final float mInsetPx;
        private final int mDividerMidColor;
        private final Paint mPressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mDividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean mPressed = false;
        private int mLastWidth = -1;

        DropdownRowDrawable(Context ctx, int pressColor, boolean drawDivider, int dividerColor) {
            this.mDrawDivider = drawDivider;
            this.mHairlinePx = UiDsl.hairlinePx(ctx);
            this.mInsetPx = UiDsl.dp(ctx, 14f);
            this.mDividerMidColor = dividerColor;
            mPressPaint.setStyle(Paint.Style.FILL);
            mPressPaint.setColor(pressColor);
            mDividerPaint.setStyle(Paint.Style.FILL);
        }

        @Override public boolean isStateful() { return true; }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean pressed = false;
            if (state != null) {
                for (int s : state) {
                    if (s == android.R.attr.state_pressed) {
                        pressed = true;
                        break;
                    }
                }
            }
            if (mPressed != pressed) {
                mPressed = pressed;
                invalidateSelf();
                return true;
            }
            return false;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            if (mDrawDivider && bounds != null && bounds.width() > 0 && mLastWidth != bounds.width()) {
                mLastWidth = bounds.width();
                int mid = mDividerMidColor;
                int edge = mid & 0x00FFFFFF;
                mDividerPaint.setShader(new LinearGradient(
                        bounds.left, 0f, bounds.right, 0f,
                        new int[]{edge, mid, mid, edge},
                        new float[]{0f, 0.08f, 0.92f, 1f},
                        Shader.TileMode.CLAMP));
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            if (mPressed) {
                canvas.drawRect(b, mPressPaint);
            }
            if (mDrawDivider) {
                canvas.drawRect(b.left + mInsetPx, b.bottom - mHairlinePx, b.right - mInsetPx, b.bottom, mDividerPaint);
            }
        }

        @Override public void setAlpha(int alpha) { mPressPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { mPressPaint.setColorFilter(colorFilter); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class CloseChipDrawable extends Drawable {
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mCrossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mSizePx;

        CloseChipDrawable(Context ctx, UiTheme theme, int sizePx) {
            this.mSizePx = Math.max(1, sizePx);
            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(theme.isNight ? Color.argb(38, 255, 255, 255) : Color.argb(20, 24, 34, 52));
            mCrossPaint.setStyle(Paint.Style.STROKE);
            mCrossPaint.setStrokeCap(Paint.Cap.ROUND);
            mCrossPaint.setColor(theme.textSecondary);
        }

        @Override public int getIntrinsicWidth() { return mSizePx; }
        @Override public int getIntrinsicHeight() { return mSizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, s * 0.45f, mFillPaint);
            mCrossPaint.setStrokeWidth(Math.max(1.8f, s * 0.085f));
            float r = s * 0.19f;
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, mCrossPaint);
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, mCrossPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mFillPaint.setAlpha(alpha);
            mCrossPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            mFillPaint.setColorFilter(colorFilter);
            mCrossPaint.setColorFilter(colorFilter);
        }

        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}