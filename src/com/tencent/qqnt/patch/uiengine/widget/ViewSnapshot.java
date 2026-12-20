package com.tencent.qqnt.patch.uiengine.widget;

import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 真控件搬运与完整样式/几何快照管理器：
 * 关闭开关或切回原版时，按逆序将全部真控件的层级、几何参数与视觉样式无损归位。
 */
public final class ViewSnapshot {

    private static final class Entry {
        final View view;
        final boolean moved;
        final ViewGroup origParent;
        final int origIndex;
        final ViewGroup.LayoutParams origLp;

        // LayoutParams 值快照（防止对原 LayoutParams 就地修改后无法还原）
        final int origWidth;
        final int origHeight;
        final boolean hasMargins;
        final int origMarginL, origMarginT, origMarginR, origMarginB;
        final int[] origRelativeRules;
        final int origLinearLpGravity;
        final float origLinearWeight;
        final int origFrameLpGravity;

        final Drawable origBg;
        final int padL, padT, padR, padB;
        final float origAlpha;
        final int origVisibility;

        final boolean isTextView;
        final ColorStateList origTextColors;
        final ColorStateList origHintColors;
        final float origTextSizePx;
        final int origTextGravity;

        final boolean isImageView;
        final ImageView.ScaleType origScaleType;

        final boolean hasLinearGravity;
        final int origLinearGravity;

        Entry(View v, boolean moved) {
            this.view = v;
            this.moved = moved;
            if (v.getParent() instanceof ViewGroup) {
                this.origParent = (ViewGroup) v.getParent();
                this.origIndex = origParent.indexOfChild(v);
            } else {
                this.origParent = null;
                this.origIndex = -1;
            }
            this.origLp = v.getLayoutParams();
            if (origLp != null) {
                this.origWidth = origLp.width;
                this.origHeight = origLp.height;
                if (origLp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) origLp;
                    this.hasMargins = true;
                    this.origMarginL = mlp.leftMargin;
                    this.origMarginT = mlp.topMargin;
                    this.origMarginR = mlp.rightMargin;
                    this.origMarginB = mlp.bottomMargin;
                } else {
                    this.hasMargins = false;
                    this.origMarginL = this.origMarginT = this.origMarginR = this.origMarginB = 0;
                }
                if (origLp instanceof RelativeLayout.LayoutParams) {
                    int[] rules = ((RelativeLayout.LayoutParams) origLp).getRules();
                    this.origRelativeRules = (rules != null) ? rules.clone() : null;
                } else {
                    this.origRelativeRules = null;
                }
                if (origLp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) origLp;
                    this.origLinearLpGravity = llp.gravity;
                    this.origLinearWeight = llp.weight;
                } else {
                    this.origLinearLpGravity = -1;
                    this.origLinearWeight = 0f;
                }
                this.origFrameLpGravity = (origLp instanceof FrameLayout.LayoutParams)
                        ? ((FrameLayout.LayoutParams) origLp).gravity : -1;
            } else {
                this.origWidth = ViewGroup.LayoutParams.WRAP_CONTENT;
                this.origHeight = ViewGroup.LayoutParams.WRAP_CONTENT;
                this.hasMargins = false;
                this.origMarginL = this.origMarginT = this.origMarginR = this.origMarginB = 0;
                this.origRelativeRules = null;
                this.origLinearLpGravity = -1;
                this.origLinearWeight = 0f;
                this.origFrameLpGravity = -1;
            }

            this.origBg = v.getBackground();
            this.padL = v.getPaddingLeft();
            this.padT = v.getPaddingTop();
            this.padR = v.getPaddingRight();
            this.padB = v.getPaddingBottom();
            this.origAlpha = v.getAlpha();
            this.origVisibility = v.getVisibility();

            if (v instanceof ImageView) {
                this.isImageView = true;
                this.origScaleType = ((ImageView) v).getScaleType();
            } else {
                this.isImageView = false;
                this.origScaleType = null;
            }

            if (v instanceof TextView) {
                this.isTextView = true;
                TextView tv = (TextView) v;
                this.origTextColors = tv.getTextColors();
                this.origHintColors = tv.getHintTextColors();
                this.origTextSizePx = tv.getTextSize();
                this.origTextGravity = tv.getGravity();
            } else {
                this.isTextView = false;
                this.origTextColors = null;
                this.origHintColors = null;
                this.origTextSizePx = 0f;
                this.origTextGravity = 0;
            }

            if (v instanceof LinearLayout && Build.VERSION.SDK_INT >= 24) {
                this.hasLinearGravity = true;
                this.origLinearGravity = ((LinearLayout) v).getGravity();
            } else {
                this.hasLinearGravity = false;
                this.origLinearGravity = 0;
            }
        }

        void restoreLayoutParamsValues() {
            if (origLp == null) return;
            origLp.width = origWidth;
            origLp.height = origHeight;
            if (hasMargins && origLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) origLp;
                mlp.leftMargin = origMarginL;
                mlp.topMargin = origMarginT;
                mlp.rightMargin = origMarginR;
                mlp.bottomMargin = origMarginB;
            }
            if (origRelativeRules != null && origLp instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams rl = (RelativeLayout.LayoutParams) origLp;
                for (int verb = 0; verb < origRelativeRules.length; verb++) {
                    rl.addRule(verb, origRelativeRules[verb]);
                }
            }
            if (origLp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) origLp;
                llp.gravity = origLinearLpGravity;
                llp.weight = origLinearWeight;
            } else if (origLp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) origLp).gravity = origFrameLpGravity;
            }
        }
    }

    private static final class WatcherRecord {
        final TextView tv;
        final TextWatcher watcher;

        WatcherRecord(TextView tv, TextWatcher watcher) {
            this.tv = tv;
            this.watcher = watcher;
        }
    }

    private final List<Entry> mEntries = new ArrayList<>();
    private final List<WatcherRecord> mWatchers = new ArrayList<>();
    private final List<Runnable> mCleanups = new ArrayList<>();

    public void recordStyleOnly(View v) {
        if (v == null || containsView(v)) return;
        mEntries.add(new Entry(v, false));
    }

    public void moveTo(View v, ViewGroup newParent, ViewGroup.LayoutParams newLp) {
        if (v == null || newParent == null) return;
        if (!containsView(v)) {
            mEntries.add(new Entry(v, true));
        }
        if (v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
        if (newLp != null) {
            newParent.addView(v, newLp);
        } else {
            newParent.addView(v);
        }
    }

    public void recordMovedOutside(View v) {
        if (v == null || containsView(v)) return;
        mEntries.add(new Entry(v, true));
    }

    public void addTextWatcher(TextView tv, TextWatcher watcher) {
        if (tv == null || watcher == null) return;
        tv.addTextChangedListener(watcher);
        mWatchers.add(new WatcherRecord(tv, watcher));
    }

    public void addCleanup(Runnable r) {
        if (r != null) mCleanups.add(r);
    }

    private boolean containsView(View v) {
        for (Entry e : mEntries) {
            if (e.view == v) return true;
        }
        return false;
    }

    public void restoreAll() {
        for (Runnable r : mCleanups) {
            try { r.run(); } catch (Throwable ignored) {}
        }
        mCleanups.clear();

        for (WatcherRecord wr : mWatchers) {
            try { wr.tv.removeTextChangedListener(wr.watcher); } catch (Throwable ignored) {}
        }
        mWatchers.clear();

        for (int i = mEntries.size() - 1; i >= 0; i--) {
            Entry e = mEntries.get(i);
            View v = e.view;
            try {
                e.restoreLayoutParamsValues();

                if (e.moved && e.origParent != null) {
                    if (v.getParent() instanceof ViewGroup) {
                        ((ViewGroup) v.getParent()).removeView(v);
                    }
                    int idx = Math.max(0, Math.min(e.origIndex, e.origParent.getChildCount()));
                    if (e.origLp != null) {
                        e.origParent.addView(v, idx, e.origLp);
                    } else {
                        e.origParent.addView(v, idx);
                    }
                } else if (e.origLp != null) {
                    v.setLayoutParams(e.origLp);
                }

                v.setBackground(e.origBg);
                v.setPadding(e.padL, e.padT, e.padR, e.padB);
                v.setAlpha(e.origAlpha);
                v.setVisibility(e.origVisibility);
                if (e.isImageView) {
                    ImageView iv = (ImageView) v;
                    iv.clearColorFilter();
                    if (e.origScaleType != null) iv.setScaleType(e.origScaleType);
                }
                if (e.isTextView) {
                    TextView tv = (TextView) v;
                    tv.setGravity(e.origTextGravity);
                    if (e.origTextColors != null) tv.setTextColor(e.origTextColors);
                    if (e.origHintColors != null) tv.setHintTextColor(e.origHintColors);
                    if (e.origTextSizePx > 0f) tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, e.origTextSizePx);
                }
                if (e.hasLinearGravity && v instanceof LinearLayout) {
                    ((LinearLayout) v).setGravity(e.origLinearGravity);
                }
            } catch (Throwable ignored) {}
        }
        mEntries.clear();
    }
}