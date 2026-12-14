package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * 真·液态玻璃登录页底部操作栏：
 * 自动镜像原生 LoginPageBottomMoreActionsView 内可见入口，重绘为真实模糊液态玻璃圆 + 矢量图标 + 点到底强回弹。
 */
public class LoginBottomBarView extends LinearLayout {

    private static final int ROW_CONTAINER_ID = 0x7f0a47b7;

    private BackdropStageView mBackdrop;
    private ViewGroup mNativeActionsView;
    private LinearLayout mNativeRow;
    private UiTheme mTheme;
    private final List<View> mCircleViews = new ArrayList<>();

    private final ViewGroup.OnHierarchyChangeListener mHierarchyListener = new ViewGroup.OnHierarchyChangeListener() {
        @Override
        public void onChildViewAdded(View parent, View child) {
            post(LoginBottomBarView.this::rebuildItems);
        }

        @Override
        public void onChildViewRemoved(View parent, View child) {
            post(LoginBottomBarView.this::rebuildItems);
        }
    };

    public LoginBottomBarView(Context context) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setClipChildren(false);
        setClipToPadding(false);
    }

    public void bindBackdrop(BackdropStageView backdrop) {
        this.mBackdrop = backdrop;
        rebuildItems();
    }

    public void bindNativeActionsView(View nativeView, UiTheme theme) {
        this.mTheme = theme;
        if (nativeView instanceof ViewGroup) {
            this.mNativeActionsView = (ViewGroup) nativeView;
            this.mNativeRow = findButtonsRowContainer(mNativeActionsView);
            if (mNativeRow != null) {
                mNativeRow.setOnHierarchyChangeListener(mHierarchyListener);
            }
        }
        rebuildItems();
        postDelayed(this::rebuildItems, 120L);
    }

    public void applyTheme(UiTheme theme) {
        this.mTheme = theme;
        rebuildItems();
    }

    public void refreshGlass() {
        for (View c : mCircleViews) {
            if (c != null) c.invalidate();
        }
    }

    public void detach() {
        if (mNativeRow != null) {
            try {
                mNativeRow.setOnHierarchyChangeListener(null);
            } catch (Throwable ignored) {}
            mNativeRow = null;
        }
        mNativeActionsView = null;
        mBackdrop = null;
        mCircleViews.clear();
        removeAllViews();
    }

    public void rebuildItems() {
        if (mTheme == null || mNativeActionsView == null) return;
        if (mNativeRow == null) {
            mNativeRow = findButtonsRowContainer(mNativeActionsView);
            if (mNativeRow != null) {
                mNativeRow.setOnHierarchyChangeListener(mHierarchyListener);
            }
        }
        if (mNativeRow == null) return;

        List<SlotEntry> slots = collectVisibleSlots(mNativeRow);
        mCircleViews.clear();
        removeAllViews();
        if (slots.isEmpty()) return;

        Context ctx = getContext();
        int circleSize = UiDsl.dp(ctx, 48f);

        for (SlotEntry entry : slots) {
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setClipChildren(false);
            item.setClipToPadding(false);
            item.setPadding(UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f), UiDsl.dp(ctx, 4f), UiDsl.dp(ctx, 2f));

            FrameLayout circle = new FrameLayout(ctx);
            circle.setBackground(new LiquidGlassDrawable(ctx, mBackdrop, circle, mTheme.isNight, 0f, true));
            mCircleViews.add(circle);

            int iconPad = UiDsl.dp(ctx, 12f);
            circle.setPadding(iconPad, iconPad, iconPad, iconPad);

            GlyphView glyph = new GlyphView(ctx, resolveGlyphType(entry.label), mTheme.bottomIconColor);
            circle.addView(glyph, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            item.addView(circle, new LinearLayout.LayoutParams(circleSize, circleSize));

            TextView tv = new TextView(ctx);
            tv.setText(entry.label);
            tv.setTextSize(11.5f);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(mTheme.bottomLabelColor);
            tv.setShadowLayer(4f, 0f, 1f, mTheme.textShadowColor);

            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tvLp.topMargin = UiDsl.dp(ctx, 6f);
            item.addView(tv, tvLp);

            PressMotion.attach(item, PressMotion.SCALE_BOTTOM_BTN);

            final View targetSlot = entry.slotView;
            item.setOnClickListener(v -> triggerNativeSlotClick(targetSlot));

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            addView(item, itemLp);
        }
    }

    private static void triggerNativeSlotClick(View slot) {
        if (slot == null) return;
        try {
            if (slot.hasOnClickListeners() && slot.performClick()) return;
            if (slot instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) slot;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View c = vg.getChildAt(i);
                    if (c != null && c.hasOnClickListeners() && c.performClick()) return;
                }
            }
            slot.performClick();
        } catch (Throwable ignored) {}
    }

    private static final class SlotEntry {
        final View slotView;
        final String label;

        SlotEntry(View slotView, String label) {
            this.slotView = slotView;
            this.label = label;
        }
    }

    private static List<SlotEntry> collectVisibleSlots(LinearLayout row) {
        List<SlotEntry> out = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE || !(child instanceof ViewGroup)) continue;
            TextView tv = findFirstChildOfType((ViewGroup) child, TextView.class);
            if (tv == null) continue;
            CharSequence cs = tv.getText();
            String label = cs != null ? cs.toString().trim() : "";
            if (!label.isEmpty()) out.add(new SlotEntry(child, label));
        }
        return out;
    }

    private static LinearLayout findButtonsRowContainer(ViewGroup root) {
        View byId = root.findViewById(ROW_CONTAINER_ID);
        if (byId instanceof LinearLayout && countSlotChildren((LinearLayout) byId) >= 1) {
            return (LinearLayout) byId;
        }
        return findRowContainerRecursive(root);
    }

    private static LinearLayout findRowContainerRecursive(ViewGroup vg) {
        if (vg instanceof LinearLayout) {
            LinearLayout ll = (LinearLayout) vg;
            if (ll.getOrientation() == LinearLayout.HORIZONTAL && countSlotChildren(ll) >= 2) return ll;
        }
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof ViewGroup) {
                LinearLayout hit = findRowContainerRecursive((ViewGroup) c);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static int countSlotChildren(LinearLayout ll) {
        int slots = 0;
        for (int i = 0; i < ll.getChildCount(); i++) {
            View c = ll.getChildAt(i);
            if (c instanceof ViewGroup
                    && findFirstChildOfType((ViewGroup) c, ImageView.class) != null
                    && findFirstChildOfType((ViewGroup) c, TextView.class) != null) {
                slots++;
            }
        }
        return slots;
    }

    @SuppressWarnings("unchecked")
    private static <T extends View> T findFirstChildOfType(ViewGroup vg, Class<T> targetClass) {
        if (vg == null) return null;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (targetClass.isInstance(c)) return (T) c;
            if (c instanceof ViewGroup) {
                T nested = findFirstChildOfType((ViewGroup) c, targetClass);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static final int GLYPH_MORE = 0;
    private static final int GLYPH_PHONE = 1;
    private static final int GLYPH_PLUS = 2;
    private static final int GLYPH_ZZZ = 3;
    private static final int GLYPH_ACCOUNT = 4;
    private static final int GLYPH_QR = 5;

    private static int resolveGlyphType(String label) {
        if (label == null) return GLYPH_MORE;
        if ("Zzz".equalsIgnoreCase(label)) return GLYPH_ZZZ;
        if (label.contains("手机") || label.contains("短信")) return GLYPH_PHONE;
        if (label.contains("注册") || label.contains("添加")) return GLYPH_PLUS;
        if (label.contains("扫码") || label.contains("二维")) return GLYPH_QR;
        if (label.contains("QQ") || label.contains("账号") || label.contains("切换")) return GLYPH_ACCOUNT;
        return GLYPH_MORE;
    }

    private static final class GlyphView extends View {
        private final int mType;
        private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();

        GlyphView(Context context, int type, int color) {
            super(context);
            this.mType = type;
            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeCap(Paint.Cap.ROUND);
            mStrokePaint.setStrokeJoin(Paint.Join.ROUND);
            mStrokePaint.setColor(color);
            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float s = Math.min(w, h);
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float sw = Math.max(2f, s * 0.085f);
            mStrokePaint.setStrokeWidth(sw);

            if (mType == GLYPH_PHONE) {
                float rw = s * 0.27f;
                float rh = s * 0.40f;
                mRect.set(cx - rw, cy - rh, cx + rw, cy + rh);
                canvas.drawRoundRect(mRect, s * 0.10f, s * 0.10f, mStrokePaint);
                canvas.drawCircle(cx, cy + rh * 0.58f, sw * 0.55f, mFillPaint);
            } else if (mType == GLYPH_PLUS) {
                float r = s * 0.30f;
                canvas.drawLine(cx - r, cy, cx + r, cy, mStrokePaint);
                canvas.drawLine(cx, cy - r, cx, cy + r, mStrokePaint);
            } else if (mType == GLYPH_ZZZ) {
                float hw = s * 0.25f;
                float hh = s * 0.30f;
                mPath.reset();
                mPath.moveTo(cx - hw, cy - hh);
                mPath.lineTo(cx + hw, cy - hh);
                mPath.lineTo(cx - hw, cy + hh);
                mPath.lineTo(cx + hw, cy + hh);
                canvas.drawPath(mPath, mStrokePaint);
            } else if (mType == GLYPH_ACCOUNT) {
                float headR = s * 0.16f;
                canvas.drawCircle(cx, cy - s * 0.16f, headR, mStrokePaint);
                mRect.set(cx - s * 0.30f, cy + s * 0.06f, cx + s * 0.30f, cy + s * 0.48f);
                canvas.drawArc(mRect, 195f, 150f, false, mStrokePaint);
            } else if (mType == GLYPH_QR) {
                float r = s * 0.30f;
                float leg = s * 0.14f;
                mPath.reset();
                mPath.moveTo(cx - r, cy - r + leg); mPath.lineTo(cx - r, cy - r); mPath.lineTo(cx - r + leg, cy - r);
                mPath.moveTo(cx + r - leg, cy - r); mPath.lineTo(cx + r, cy - r); mPath.lineTo(cx + r, cy - r + leg);
                mPath.moveTo(cx - r, cy + r - leg); mPath.lineTo(cx - r, cy + r); mPath.lineTo(cx - r + leg, cy + r);
                mPath.moveTo(cx + r - leg, cy + r); mPath.lineTo(cx + r, cy + r); mPath.lineTo(cx + r, cy + r - leg);
                canvas.drawPath(mPath, mStrokePaint);
                canvas.drawLine(cx - r * 0.65f, cy, cx + r * 0.65f, cy, mStrokePaint);
            } else {
                float dotR = Math.max(2f, s * 0.065f);
                float gap = s * 0.23f;
                canvas.drawCircle(cx - gap, cy, dotR, mFillPaint);
                canvas.drawCircle(cx, cy, dotR, mFillPaint);
                canvas.drawCircle(cx + gap, cy, dotR, mFillPaint);
            }
        }
    }
}