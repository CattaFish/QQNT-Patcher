package com.tencent.qqnt.patch.uiengine.login;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.BackdropStageView;
import com.tencent.qqnt.patch.uiengine.widget.LiquidGlassDrawable;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 右侧悬浮液态玻璃字母快速索引胶囊：
 * 适配横竖屏矮屏字号缩放，触摸滑动实时回调展示字母气泡并跳转分组。
 */
final class CountryIndexBarView extends View {

    interface OnIndexListener {
        void onSelect(String rawKey, String displayLabel);
        void onRelease();
    }

    private static final class Slot {
        final String rawKey;
        final String displayLabel;

        Slot(String rawKey, String displayLabel) {
            this.rawKey = rawKey;
            this.displayLabel = displayLabel;
        }
    }

    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mActiveDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Slot> mSlots = new ArrayList<>();
    private final int mSlotH;
    private final int mPadV;
    private final float mMaxTextPx;
    private int mActiveTextColor = Color.WHITE;

    private int mActiveIdx = -1;
    private int mNormalColor = Color.GRAY;
    private OnIndexListener mListener;

    CountryIndexBarView(Context ctx) {
        super(ctx);
        this.mSlotH = UiDsl.dp(ctx, 15.5f);
        this.mPadV = UiDsl.dp(ctx, 7f);
        this.mMaxTextPx = UiDsl.dp(ctx, 10f);
        mTextPaint.setTextAlign(Paint.Align.CENTER);
        mTextPaint.setTextSize(mMaxTextPx);
        mTextPaint.setFakeBoldText(true);
        mActiveDotPaint.setStyle(Paint.Style.FILL);
    }

    void setOnIndexListener(OnIndexListener listener) {
        this.mListener = listener;
    }

    void applyTheme(Context ctx, BackdropStageView backdrop, UiTheme theme) {
        setBackground(new LiquidGlassDrawable(ctx, backdrop, this, theme, 999f, false));
        mNormalColor = theme.textSecondary;
        mActiveDotPaint.setColor(theme.accentTextColor);
        invalidate();
        int ac = theme.accentTextColor;
        double lum = (0.299 * Color.red(ac) + 0.587 * Color.green(ac) + 0.114 * Color.blue(ac)) / 255.0;
        mActiveTextColor = (lum > 0.62) ? Color.parseColor("#FF182438") : Color.WHITE;
    }

    boolean updateFromMap(LinkedHashMap<String, Integer> map) {
        mSlots.clear();
        mActiveIdx = -1;
        if (map != null) {
            for (String key : map.keySet()) {
                if (key == null || key.trim().isEmpty()) continue;
                String k = key.trim();
                String label = k.length() > 1 ? k.substring(0, 1) : k;
                mSlots.add(new Slot(k, label));
            }
        }
        boolean visible = mSlots.size() >= 2;
        setVisibility(visible ? VISIBLE : GONE);
        requestLayout();
        invalidate();
        return visible;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int maxH = MeasureSpec.getSize(heightMeasureSpec);
        int desiredH = mSlots.size() * mSlotH + mPadV * 2;
        int finalH = (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST && maxH > 0)
                ? Math.min(desiredH, maxH) : desiredH;
        setMeasuredDimension(w, Math.max(mPadV * 2, finalH));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int n = mSlots.size();
        if (n == 0) return;
        float usableH = Math.max(1f, getHeight() - mPadV * 2f);
        float step = usableH / n;
        mTextPaint.setTextSize(Math.min(mMaxTextPx, Math.max(6f, step * 0.72f)));

        float cx = getWidth() * 0.5f;
        float textOffset = -(mTextPaint.descent() + mTextPaint.ascent()) * 0.5f;
        float dotR = Math.min(getWidth(), step) * 0.42f;

        for (int i = 0; i < n; i++) {
            float cy = mPadV + step * (i + 0.5f);
            if (i == mActiveIdx) {
                canvas.drawCircle(cx, cy, dotR, mActiveDotPaint);
                mTextPaint.setColor(mActiveTextColor);
            } else {
                mTextPaint.setColor(mNormalColor);
            }
            canvas.drawText(mSlots.get(i).displayLabel, cx, cy + textOffset, mTextPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (mSlots.isEmpty() || ev == null) return false;
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
            float usableH = Math.max(1f, getHeight() - mPadV * 2f);
            int idx = (int) (((ev.getY() - mPadV) / usableH) * mSlots.size());
            idx = Math.max(0, Math.min(mSlots.size() - 1, idx));
            if (idx != mActiveIdx) {
                mActiveIdx = idx;
                invalidate();
                Slot slot = mSlots.get(idx);
                if (mListener != null) {
                    mListener.onSelect(slot.rawKey, slot.displayLabel);
                }
            }
            return true;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            mActiveIdx = -1;
            invalidate();
            if (mListener != null) {
                mListener.onRelease();
            }
            return true;
        }
        return super.onTouchEvent(ev);
    }
}