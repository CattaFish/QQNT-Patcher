package com.tencent.qqnt.patch.uiengine.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.theme.UiTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * 真·液态玻璃登录页底部操作栏：
 * - 自定义图标按 74% 同心内圆居中裁切，四周保留均匀玻璃呼吸环、消除方形硬角
 * - 支持跨页相同图标原地静止/横向平滑微移、变动图标淡入过渡；具备内容签名去重防止重建打断动画
 */
public class LoginBottomBarView extends LinearLayout {

    private static final int ROW_CONTAINER_ID = 0x7f0a47b7;
    private static final float ICON_INNER_RATIO = 0.74f;

    public static final class SlotLayoutInfo {
        public final int glyphType;
        public final String label;
        public final float centerX;
        public final float topY;

        SlotLayoutInfo(int glyphType, String label, float centerX, float topY) {
            this.glyphType = glyphType;
            this.label = label;
            this.centerX = centerX;
            this.topY = topY;
        }
    }

    private static final class BuiltSlot {
        final View view;
        final int glyphType;
        final String label;

        BuiltSlot(View view, int glyphType, String label) {
            this.view = view;
            this.glyphType = glyphType;
            this.label = label;
        }
    }

    private BackdropStageView mBackdrop;
    private ViewGroup mNativeActionsView;
    private LinearLayout mNativeRow;
    private UiTheme mTheme;
    private final List<View> mCircleViews = new ArrayList<>();
    private final List<BuiltSlot> mBuiltSlots = new ArrayList<>();
    private String mBuiltSignature = "";

    private final ViewGroup.OnHierarchyChangeListener mHierarchyListener = new ViewGroup.OnHierarchyChangeListener() {
        @Override
        public void onChildViewAdded(View parent, View child) {
            post(() -> rebuildItemsIfNeeded(false));
        }

        @Override
        public void onChildViewRemoved(View parent, View child) {
            post(() -> rebuildItemsIfNeeded(false));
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
        rebuildItemsIfNeeded(true);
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
        rebuildItemsIfNeeded(true);
        postDelayed(() -> rebuildItemsIfNeeded(false), 120L);
    }

    public void applyTheme(UiTheme theme) {
        this.mTheme = theme;
        rebuildItemsIfNeeded(true);
    }

    public void refreshGlass() {
        for (View c : mCircleViews) {
            if (c != null) c.invalidate();
        }
    }

    public List<SlotLayoutInfo> snapshotSlots() {
        List<SlotLayoutInfo> list = new ArrayList<>();
        int[] loc = new int[2];
        for (BuiltSlot bs : mBuiltSlots) {
            if (bs.view == null || bs.view.getVisibility() != View.VISIBLE || bs.view.getWidth() <= 0) continue;
            bs.view.getLocationOnScreen(loc);
            float cx = loc[0] + bs.view.getWidth() * 0.5f;
            float top = loc[1];
            list.add(new SlotLayoutInfo(bs.glyphType, bs.label, cx, top));
        }
        return list;
    }

    public void animateTransitionFrom(List<SlotLayoutInfo> prevSlots, long durationMs) {
        if (mBuiltSlots.isEmpty()) return;
        cancelTransitionAnim();

        PathInterpolator interp = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
        float samePosSlopPx = UiDsl.dp(getContext(), 2.5f);

        if (prevSlots == null || prevSlots.isEmpty()) {
            for (BuiltSlot bs : mBuiltSlots) {
                bs.view.setAlpha(0f);
                bs.view.setScaleX(0.92f);
                bs.view.setScaleY(0.92f);
                bs.view.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(durationMs)
                        .setInterpolator(interp)
                        .start();
            }
            return;
        }

        boolean[] used = new boolean[prevSlots.size()];
        int[] curLoc = new int[2];

        for (BuiltSlot bs : mBuiltSlots) {
            View item = bs.view;
            if (item == null || item.getWidth() <= 0) continue;

            int matchIdx = -1;
            for (int i = 0; i < prevSlots.size(); i++) {
                if (used[i]) continue;
                SlotLayoutInfo prev = prevSlots.get(i);
                if (prev.glyphType == bs.glyphType && TextUtils.equals(prev.label, bs.label)) {
                    matchIdx = i;
                    break;
                }
            }

            if (matchIdx >= 0) {
                used[matchIdx] = true;
                SlotLayoutInfo prev = prevSlots.get(matchIdx);
                item.getLocationOnScreen(curLoc);
                float curCx = curLoc[0] + item.getWidth() * 0.5f;
                float dx = prev.centerX - curCx;
                item.setAlpha(1f);
                item.setScaleX(1f);
                item.setScaleY(1f);
                if (Math.abs(dx) > samePosSlopPx) {
                    item.setTranslationX(dx);
                    item.animate()
                            .translationX(0f)
                            .setDuration(durationMs)
                            .setInterpolator(interp)
                            .start();
                } else {
                    item.setTranslationX(0f);
                }
            } else {
                item.setTranslationX(0f);
                item.setAlpha(0f);
                item.setScaleX(0.90f);
                item.setScaleY(0.90f);
                item.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(durationMs)
                        .setInterpolator(interp)
                        .start();
            }
        }
    }

    public void cancelTransitionAnim() {
        for (BuiltSlot bs : mBuiltSlots) {
            if (bs.view != null) {
                bs.view.animate().cancel();
                bs.view.setAlpha(1f);
                bs.view.setScaleX(1f);
                bs.view.setScaleY(1f);
                bs.view.setTranslationX(0f);
                bs.view.setTranslationY(0f);
            }
        }
    }

    public void detach() {
        cancelTransitionAnim();
        if (mNativeRow != null) {
            try {
                mNativeRow.setOnHierarchyChangeListener(null);
            } catch (Throwable ignored) {}
            mNativeRow = null;
        }
        mNativeActionsView = null;
        mBackdrop = null;
        mBuiltSignature = "";
        mBuiltSlots.clear();
        mCircleViews.clear();
        removeAllViews();
    }

    public void rebuildItems() {
        rebuildItemsIfNeeded(true);
    }

    private void rebuildItemsIfNeeded(boolean force) {
        if (mTheme == null || mNativeActionsView == null) return;
        if (mNativeRow == null) {
            mNativeRow = findButtonsRowContainer(mNativeActionsView);
            if (mNativeRow != null) {
                mNativeRow.setOnHierarchyChangeListener(mHierarchyListener);
            }
        }
        if (mNativeRow == null) return;

        List<SlotEntry> slots = collectVisibleSlots(mNativeRow);
        String sig = buildSignature(slots, mTheme);
        if (!force && sig.equals(mBuiltSignature) && !mBuiltSlots.isEmpty()) {
            return;
        }

        mBuiltSignature = sig;
        mCircleViews.clear();
        mBuiltSlots.clear();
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

            int glyphType = resolveGlyphType(entry.label);
            Bitmap customIcon = resolveCustomIcon(ctx, mTheme, glyphType, entry.label, circleSize);

            CircleSlotButtonView circleBtn = new CircleSlotButtonView(
                    ctx, mBackdrop, mTheme, glyphType, customIcon);
            mCircleViews.add(circleBtn);
            item.addView(circleBtn, new LinearLayout.LayoutParams(circleSize, circleSize));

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

            mBuiltSlots.add(new BuiltSlot(item, glyphType, entry.label));
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            addView(item, itemLp);
        }
    }

    private static String buildSignature(List<SlotEntry> slots, UiTheme theme) {
        StringBuilder sb = new StringBuilder();
        sb.append(ThemeManager.getVersion()).append('|')
                .append(theme.isNight ? 'N' : 'D').append('|')
                .append(theme.id).append('|');
        for (SlotEntry e : slots) {
            sb.append(resolveGlyphType(e.label)).append(':').append(e.label).append(',');
        }
        return sb.toString();
    }

    private static Bitmap resolveCustomIcon(Context ctx, UiTheme theme, int glyphType, String label, int circleSize) {
        if (glyphType == GLYPH_MORE) {
            if (label != null && (label.contains("其他") || label.contains("更多"))) {
                Bitmap other = theme.resolveIcon(ctx, "ic_other_login", circleSize);
                if (other != null) return other;
            }
            return theme.resolveIcon(ctx, "ic_more", circleSize);
        }
        return theme.resolveIcon(ctx, resolveIconKey(glyphType), circleSize);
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
        if (label.contains("其他") || label.contains("更多")) return GLYPH_MORE;
        if (label.contains("手机") || label.contains("短信")) return GLYPH_PHONE;
        if (label.contains("注册") || label.contains("添加")) return GLYPH_PLUS;
        if (label.contains("扫码") || label.contains("二维")) return GLYPH_QR;
        if (label.contains("QQ") || label.contains("账号") || label.contains("账密")
                || label.contains("帳密") || label.contains("密码") || label.contains("切换")) {
            return GLYPH_ACCOUNT;
        }
        return GLYPH_MORE;
    }

    private static String resolveIconKey(int glyphType) {
        if (glyphType == GLYPH_PHONE) return "ic_phone";
        if (glyphType == GLYPH_PLUS) return "ic_register";
        if (glyphType == GLYPH_ZZZ) return "ic_zzz";
        if (glyphType == GLYPH_ACCOUNT) return "ic_account";
        if (glyphType == GLYPH_QR) return "ic_qr";
        return "ic_more";
    }

    private static final class CircleSlotButtonView extends View {
        private final BackdropStageView mBackdrop;
        private final int mGlyphType;
        private final Bitmap mCustomIcon;

        private final Paint mTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mSpecularPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final Path mClipPath = new Path();
        private final Path mIconClipPath = new Path();
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();
        private final RectF mIconDstRect = new RectF();
        private final int mSpecularColor;

        CircleSlotButtonView(
                Context context,
                BackdropStageView backdrop,
                UiTheme theme,
                int glyphType,
                Bitmap customIcon
        ) {
            super(context);
            this.mBackdrop = backdrop;
            this.mGlyphType = glyphType;
            this.mCustomIcon = customIcon;
            this.mSpecularColor = theme.glassSpecularColor;

            float edgeW = Math.max(1f, context.getResources().getDisplayMetrics().density * 0.9f);
            mTintPaint.setStyle(Paint.Style.FILL);
            mTintPaint.setColor(theme.glassTintColor);

            mEdgePaint.setStyle(Paint.Style.STROKE);
            mEdgePaint.setStrokeWidth(edgeW);
            mEdgePaint.setColor(theme.glassEdgeColor);

            mSpecularPaint.setStyle(Paint.Style.STROKE);
            mSpecularPaint.setStrokeWidth(edgeW * 1.2f);

            if (theme.tintCustomIcons) {
                mBitmapPaint.setColorFilter(new PorterDuffColorFilter(theme.bottomIconColor, PorterDuff.Mode.SRC_IN));
            }

            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeCap(Paint.Cap.ROUND);
            mStrokePaint.setStrokeJoin(Paint.Join.ROUND);
            mStrokePaint.setColor(theme.bottomIconColor);

            mFillPaint.setStyle(Paint.Style.FILL);
            mFillPaint.setColor(theme.bottomIconColor);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            mClipPath.reset();
            mIconClipPath.reset();
            if (w > 0 && h > 0) {
                float cx = w * 0.5f;
                float cy = h * 0.5f;
                float r = Math.min(w, h) * 0.5f;
                float innerR = Math.max(1f, r - mEdgePaint.getStrokeWidth() * 0.5f);
                mClipPath.addCircle(cx, cy, r, Path.Direction.CW);
                mIconClipPath.addCircle(cx, cy, innerR * ICON_INNER_RATIO, Path.Direction.CW);
                mSpecularPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, h * 0.36f,
                        mSpecularColor, 0x00FFFFFF, Shader.TileMode.CLAMP
                ));
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (mBackdrop != null) {
                mBackdrop.drawBlurredRegion(canvas, this, mClipPath);
            }

            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float strokeW = mEdgePaint.getStrokeWidth();
            float radius = Math.min(w, h) * 0.5f - strokeW * 0.5f;

            canvas.drawCircle(cx, cy, radius, mTintPaint);

            if (mCustomIcon != null && !mCustomIcon.isRecycled()) {
                float bw = Math.max(1f, mCustomIcon.getWidth());
                float bh = Math.max(1f, mCustomIcon.getHeight());
                float box = radius * 2.0f * ICON_INNER_RATIO;
                float scale = Math.min(box / bw, box / bh);
                float dw = bw * scale;
                float dh = bh * scale;
                mIconDstRect.set(cx - dw * 0.5f, cy - dh * 0.5f, cx + dw * 0.5f, cy + dh * 0.5f);

                int save = canvas.save();
                canvas.clipPath(mIconClipPath);
                canvas.drawBitmap(mCustomIcon, null, mIconDstRect, mBitmapPaint);
                canvas.restoreToCount(save);
            } else {
                drawVectorGlyph(canvas, cx, cy, Math.min(w, h) * 0.50f);
            }

            canvas.drawCircle(cx, cy, radius, mEdgePaint);
            canvas.drawCircle(cx, cy, radius, mSpecularPaint);
        }

        private void drawVectorGlyph(Canvas canvas, float cx, float cy, float s) {
            float sw = Math.max(2f, s * 0.085f);
            mStrokePaint.setStrokeWidth(sw);

            if (mGlyphType == GLYPH_PHONE) {
                float rw = s * 0.27f;
                float rh = s * 0.40f;
                mRect.set(cx - rw, cy - rh, cx + rw, cy + rh);
                canvas.drawRoundRect(mRect, s * 0.10f, s * 0.10f, mStrokePaint);
                canvas.drawCircle(cx, cy + rh * 0.58f, sw * 0.55f, mFillPaint);
            } else if (mGlyphType == GLYPH_PLUS) {
                float r = s * 0.30f;
                canvas.drawLine(cx - r, cy, cx + r, cy, mStrokePaint);
                canvas.drawLine(cx, cy - r, cx, cy + r, mStrokePaint);
            } else if (mGlyphType == GLYPH_ZZZ) {
                float hw = s * 0.25f;
                float hh = s * 0.30f;
                mPath.reset();
                mPath.moveTo(cx - hw, cy - hh);
                mPath.lineTo(cx + hw, cy - hh);
                mPath.lineTo(cx - hw, cy + hh);
                mPath.lineTo(cx + hw, cy + hh);
                canvas.drawPath(mPath, mStrokePaint);
            } else if (mGlyphType == GLYPH_ACCOUNT) {
                float headR = s * 0.16f;
                canvas.drawCircle(cx, cy - s * 0.16f, headR, mStrokePaint);
                mRect.set(cx - s * 0.30f, cy + s * 0.06f, cx + s * 0.30f, cy + s * 0.48f);
                canvas.drawArc(mRect, 195f, 150f, false, mStrokePaint);
            } else if (mGlyphType == GLYPH_QR) {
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