package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.uiengine.widget.ViewSnapshot;

/**
 * 手机号输入行 (N) 独立绑定与几何守护器：
 * - 负责区号选择器 (M/Q/P)、居中手机号框 (R) 与清空键 (l0) 的规范化排版
 * - 兼容 RelativeLayout (旧版/PhoneNumLoginFragment) 与 LinearLayout (FusionPhoneLoginFragment)
 * - 动态计算左右对称安全内边距，保证输入与提示文字严格居中且不与区号/清空键冲突
 * - 自动抵御原生 nd()/Xd()/Ld()/Sd() 回调导致的边距、字号漂移
 */
final class PhoneInputRowBinder {

    private static final float PHONE_TEXT_SP = 16.5f;
    private static final float COUNTRY_CODE_SP = 15.5f;

    private final ViewSnapshot mSnapshot;
    private final ViewGroup mPhoneRow;
    private final boolean mIsLinearRow;
    private final LinearLayout mCountryBox;
    private final TextView mCountryCodeTv;
    private final ImageView mCountryArrowIv;
    private final EditText mPhoneEt;
    private final ImageView mClearIv;

    private final int[] mPadLR = new int[2];
    private Context mCtx;
    private boolean mActive = false;

    PhoneInputRowBinder(
            ViewSnapshot snapshot,
            ViewGroup phoneRow,
            LinearLayout countryBox,
            TextView countryCodeTv,
            ImageView countryArrowIv,
            EditText phoneEt,
            ImageView clearIv
    ) {
        this.mSnapshot = snapshot;
        this.mPhoneRow = phoneRow;
        this.mIsLinearRow = (phoneRow instanceof LinearLayout);
        this.mCountryBox = countryBox;
        this.mCountryCodeTv = countryCodeTv;
        this.mCountryArrowIv = countryArrowIv;
        this.mPhoneEt = phoneEt;
        this.mClearIv = clearIv;
    }

    void bind(Context ctx, Runnable onInputChanged) {
        this.mCtx = ctx;
        this.mActive = true;

        if (mIsLinearRow) {
            mSnapshot.recordStyleOnly(mPhoneRow);
            ((LinearLayout) mPhoneRow).setGravity(Gravity.CENTER_VERTICAL);
        }

        styleCountryBox(ctx);
        styleClearButton(ctx);
        stylePhoneEditText();
        attachGuards(onInputChanged);

        refreshGeometry();
        // 排在原生 N.post(nd) 之后再校准一次
        mPhoneRow.post(() -> {
            if (mActive) refreshGeometry();
        });
    }

    void applyTheme(UiTheme theme) {
        if (theme == null) return;
        if (mCountryCodeTv != null) mCountryCodeTv.setTextColor(theme.textPrimary);
        if (mCountryArrowIv != null) mCountryArrowIv.setColorFilter(theme.textSecondary);
        if (mClearIv != null) mClearIv.setColorFilter(theme.textSecondary);
        if (mPhoneEt != null) {
            mPhoneEt.setTextColor(theme.textPrimary);
            mPhoneEt.setHintTextColor(theme.textHint);
        }
        refreshGeometry();
    }

    void refreshGeometry() {
        if (!mActive || mCtx == null) return;
        enforceCountryCodeStyle();
        enforcePhoneInputGeometry();
    }

    boolean hasEnoughDigits() {
        return mPhoneEt != null && mPhoneEt.getText() != null
                && mPhoneEt.getText().toString().trim().length() >= 5;
    }

    void detach() {
        mActive = false;
    }

    private void styleCountryBox(Context ctx) {
        if (mCountryBox != null) {
            mSnapshot.recordStyleOnly(mCountryBox);
            mCountryBox.setGravity(Gravity.CENTER_VERTICAL);
            mCountryBox.setPadding(UiDsl.dp(ctx, 4f), 0, UiDsl.dp(ctx, 4f), 0);
            ViewGroup.LayoutParams lp = mCountryBox.getLayoutParams();
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).topMargin = 0;
                    ((ViewGroup.MarginLayoutParams) lp).bottomMargin = 0;
                }
                if (lp instanceof RelativeLayout.LayoutParams) {
                    RelativeLayout.LayoutParams rl = (RelativeLayout.LayoutParams) lp;
                    rl.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
                    rl.addRule(RelativeLayout.CENTER_VERTICAL);
                } else if (lp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
                }
                mCountryBox.setLayoutParams(lp);
            }
        }

        if (mCountryCodeTv != null) {
            mSnapshot.recordStyleOnly(mCountryCodeTv);
            mCountryCodeTv.setGravity(Gravity.CENTER_VERTICAL);
        }

        if (mCountryArrowIv != null) {
            mSnapshot.recordStyleOnly(mCountryArrowIv);
            mCountryArrowIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        }
    }

    private void styleClearButton(Context ctx) {
        if (mClearIv == null) return;
        mSnapshot.recordStyleOnly(mClearIv);
        int boxSize = UiDsl.dp(ctx, 36f);
        int pad = UiDsl.dp(ctx, 8f);
        mClearIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mClearIv.setPadding(pad, pad, pad, pad);

        ViewGroup.LayoutParams lp = mClearIv.getLayoutParams();
        if (lp != null) {
            lp.width = boxSize;
            lp.height = boxSize;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                mlp.topMargin = 0;
                mlp.bottomMargin = 0;
                mlp.rightMargin = UiDsl.dp(ctx, 2f);
            }
            if (lp instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams rl = (RelativeLayout.LayoutParams) lp;
                rl.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
                rl.addRule(RelativeLayout.CENTER_VERTICAL);
            } else if (lp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
            }
            mClearIv.setLayoutParams(lp);
        }
    }

    private void stylePhoneEditText() {
        mSnapshot.recordStyleOnly(mPhoneEt);
        mPhoneEt.setBackground(null);
        ViewGroup.LayoutParams lp = mPhoneEt.getLayoutParams();
        if (lp instanceof RelativeLayout.LayoutParams) {
            RelativeLayout.LayoutParams rl = (RelativeLayout.LayoutParams) lp;
            rl.removeRule(RelativeLayout.RIGHT_OF);
            rl.removeRule(RelativeLayout.LEFT_OF);
            rl.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
            rl.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
            rl.addRule(RelativeLayout.CENTER_VERTICAL);
        } else if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
            ll.width = 0;
            ll.height = ViewGroup.LayoutParams.MATCH_PARENT;
            ll.weight = 1f;
            ll.gravity = Gravity.CENTER_VERTICAL;
            ll.setMargins(0, 0, 0, 0);
            mPhoneEt.setLayoutParams(ll);
        }
    }

    private void attachGuards(final Runnable onInputChanged) {
        mSnapshot.addTextWatcher(mPhoneEt, new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                enforcePhoneInputGeometry();
                if (onInputChanged != null) onInputChanged.run();
            }
        });

        if (mCountryCodeTv != null) {
            mSnapshot.addTextWatcher(mCountryCodeTv, new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    refreshGeometry();
                    if (onInputChanged != null) onInputChanged.run();
                }
            });
        }

        final View.OnLayoutChangeListener phoneGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (mActive && needsPhoneGeometryRepair()) {
                mPhoneEt.post(() -> {
                    if (mActive) enforcePhoneInputGeometry();
                });
            }
        };
        mPhoneEt.addOnLayoutChangeListener(phoneGuard);
        mSnapshot.addCleanup(() -> mPhoneEt.removeOnLayoutChangeListener(phoneGuard));

        if (mCountryBox != null) {
            final View.OnLayoutChangeListener countryGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (mActive && (r - l) != (or - ol)) {
                    mPhoneEt.post(() -> {
                        if (mActive) enforcePhoneInputGeometry();
                    });
                }
            };
            mCountryBox.addOnLayoutChangeListener(countryGuard);
            mSnapshot.addCleanup(() -> mCountryBox.removeOnLayoutChangeListener(countryGuard));
        }

        if (mIsLinearRow && mClearIv != null) {
            final View.OnLayoutChangeListener clearGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (mActive && (r - l) != (or - ol)) {
                    mPhoneEt.post(() -> {
                        if (mActive) enforcePhoneInputGeometry();
                    });
                }
            };
            mClearIv.addOnLayoutChangeListener(clearGuard);
            mSnapshot.addCleanup(() -> mClearIv.removeOnLayoutChangeListener(clearGuard));
        }

        if (mCountryCodeTv != null) {
            final View.OnLayoutChangeListener codeGuard = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (mActive && mCtx != null && mCountryCodeTv.getPaddingLeft() != UiDsl.dp(mCtx, 4f)) {
                    mCountryCodeTv.post(() -> {
                        if (mActive) enforceCountryCodeStyle();
                    });
                }
            };
            mCountryCodeTv.addOnLayoutChangeListener(codeGuard);
            mSnapshot.addCleanup(() -> mCountryCodeTv.removeOnLayoutChangeListener(codeGuard));
        }
    }

    private void computeHorizontalPadding(int[] outLR) {
        if (mIsLinearRow) {
            int leftW = measureWidthWithMargins(mCountryBox, 0);
            int rightW = (mClearIv != null && mClearIv.getVisibility() != View.GONE)
                    ? measureWidthWithMargins(mClearIv, UiDsl.dp(mCtx, 38f))
                    : 0;
            int diff = leftW - rightW;
            int padL = diff < 0 ? -diff : 0;
            int padR = diff > 0 ? diff : 0;
            int etW = mPhoneEt.getWidth();
            int minCenterTextW = UiDsl.dp(mCtx, 130f);
            if (etW > 0) {
                int maxPad = Math.max(0, etW - minCenterTextW);
                if (padL > maxPad) padL = maxPad;
                if (padR > maxPad) padR = maxPad;
            }
            outLR[0] = padL;
            outLR[1] = padR;
            return;
        }

        int countryW = 0;
        if (mCountryBox != null) {
            countryW = mCountryBox.getWidth();
            if (countryW <= 0) countryW = mCountryBox.getMeasuredWidth();
        }
        int minLeft = (countryW > 0) ? (countryW + UiDsl.dp(mCtx, 4f)) : UiDsl.dp(mCtx, 60f);
        int minRight = (mClearIv != null) ? UiDsl.dp(mCtx, 38f) : UiDsl.dp(mCtx, 12f);

        int symPad = Math.max(minLeft, minRight);
        int rowW = mPhoneRow.getWidth();
        int minCenterTextW = UiDsl.dp(mCtx, 140f);

        if (rowW > 0 && (rowW - symPad * 2) < minCenterTextW) {
            outLR[0] = minLeft;
            outLR[1] = Math.max(minRight, rowW - minLeft - minCenterTextW);
        } else {
            outLR[0] = symPad;
            outLR[1] = symPad;
        }
    }

    private static int measureWidthWithMargins(View v, int fallbackW) {
        if (v == null || v.getVisibility() == View.GONE) return 0;
        int w = v.getWidth();
        if (w <= 0) w = v.getMeasuredWidth();
        if (w <= 0) w = fallbackW;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            w += mlp.leftMargin + mlp.rightMargin;
        }
        return Math.max(0, w);
    }

    private boolean needsPhoneGeometryRepair() {
        if (mCtx == null) return false;
        computeHorizontalPadding(mPadLR);
        if (mPhoneEt.getPaddingLeft() != mPadLR[0]
                || mPhoneEt.getPaddingRight() != mPadLR[1]
                || mPhoneEt.getPaddingTop() != 0
                || mPhoneEt.getPaddingBottom() != 0
                || mPhoneEt.getGravity() != Gravity.CENTER) {
            return true;
        }
        ViewGroup.LayoutParams lp = mPhoneEt.getLayoutParams();
        if (mIsLinearRow && lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
            if (ll.width != 0 || ll.height != ViewGroup.LayoutParams.MATCH_PARENT
                    || Math.abs(ll.weight - 1f) > 0.01f
                    || ll.gravity != Gravity.CENTER_VERTICAL) {
                return true;
            }
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            return mlp.leftMargin != 0 || mlp.rightMargin != 0 || mlp.topMargin != 0 || mlp.bottomMargin != 0;
        }
        return false;
    }

    private void enforceCountryCodeStyle() {
        if (mCountryCodeTv == null || mCtx == null) return;
        int padL = UiDsl.dp(mCtx, 4f);
        int padR = UiDsl.dp(mCtx, 2f);
        if (mCountryCodeTv.getPaddingLeft() != padL
                || mCountryCodeTv.getPaddingRight() != padR
                || mCountryCodeTv.getPaddingTop() != 0
                || mCountryCodeTv.getPaddingBottom() != 0) {
            mCountryCodeTv.setPadding(padL, 0, padR, 0);
        }
        LoginViewFinder.setTextSizeSpIfNeeded(mCountryCodeTv, COUNTRY_CODE_SP);
    }

    private void enforcePhoneInputGeometry() {
        if (mCtx == null) return;
        computeHorizontalPadding(mPadLR);
        if (mPhoneEt.getPaddingLeft() != mPadLR[0]
                || mPhoneEt.getPaddingRight() != mPadLR[1]
                || mPhoneEt.getPaddingTop() != 0
                || mPhoneEt.getPaddingBottom() != 0) {
            mPhoneEt.setPadding(mPadLR[0], 0, mPadLR[1], 0);
        }
        if (mPhoneEt.getGravity() != Gravity.CENTER) {
            mPhoneEt.setGravity(Gravity.CENTER);
        }
        LoginViewFinder.setTextSizeSpIfNeeded(mPhoneEt, PHONE_TEXT_SP);

        ViewGroup.LayoutParams lp = mPhoneEt.getLayoutParams();
        if (lp != null) {
            boolean changed = false;
            if (mIsLinearRow && lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
                if (ll.width != 0) { ll.width = 0; changed = true; }
                if (ll.height != ViewGroup.LayoutParams.MATCH_PARENT) { ll.height = ViewGroup.LayoutParams.MATCH_PARENT; changed = true; }
                if (Math.abs(ll.weight - 1f) > 0.01f) { ll.weight = 1f; changed = true; }
                if (ll.gravity != Gravity.CENTER_VERTICAL) { ll.gravity = Gravity.CENTER_VERTICAL; changed = true; }
            } else {
                if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
                if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
            }
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (mlp.leftMargin != 0 || mlp.rightMargin != 0 || mlp.topMargin != 0 || mlp.bottomMargin != 0) {
                    mlp.leftMargin = 0;
                    mlp.rightMargin = 0;
                    mlp.topMargin = 0;
                    mlp.bottomMargin = 0;
                    changed = true;
                }
            }
            if (changed) mPhoneEt.setLayoutParams(lp);
        }
    }
}