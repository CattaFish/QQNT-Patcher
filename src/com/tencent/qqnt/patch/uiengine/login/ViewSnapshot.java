package com.tencent.qqnt.patch.uiengine.login;

import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 真控件搬运与样式快照管理器：
 * 关闭开关或点击“原版”时，按逆序将全部真控件无损归位到原版布局与样式。
 */
public final class ViewSnapshot {

    private static final class Entry {
        final View view;
        final boolean moved;
        final ViewGroup origParent;
        final int origIndex;
        final ViewGroup.LayoutParams origLp;
        final Drawable origBg;
        final int padL, padT, padR, padB;
        final float origAlpha;
        final int origVisibility;
        final ColorStateList origTextColors;
        final ColorStateList origHintColors;
        final float origTextSizePx;
        final boolean isTextView;
        final boolean isImageView;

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
            this.origBg = v.getBackground();
            this.padL = v.getPaddingLeft();
            this.padT = v.getPaddingTop();
            this.padR = v.getPaddingRight();
            this.padB = v.getPaddingBottom();
            this.origAlpha = v.getAlpha();
            this.origVisibility = v.getVisibility();
            this.isImageView = v instanceof ImageView;
            if (v instanceof TextView) {
                this.isTextView = true;
                TextView tv = (TextView) v;
                this.origTextColors = tv.getTextColors();
                this.origHintColors = tv.getHintTextColors();
                this.origTextSizePx = tv.getTextSize();
            } else {
                this.isTextView = false;
                this.origTextColors = null;
                this.origHintColors = null;
                this.origTextSizePx = 0f;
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

        // 逆序还原，保证父子层级与索引位置准确归位
        for (int i = mEntries.size() - 1; i >= 0; i--) {
            Entry e = mEntries.get(i);
            View v = e.view;
            try {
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
                    ((ImageView) v).clearColorFilter();
                }
                if (e.isTextView) {
                    TextView tv = (TextView) v;
                    if (e.origTextColors != null) tv.setTextColor(e.origTextColors);
                    if (e.origHintColors != null) tv.setHintTextColor(e.origHintColors);
                    if (e.origTextSizePx > 0f) tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, e.origTextSizePx);
                }
            } catch (Throwable ignored) {}
        }
        mEntries.clear();
    }
}