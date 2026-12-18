package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.uiengine.theme.UiTheme;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * 国家/区号列表数据反射、实时搜索过滤、行卡片重绘与分组吸顶样式助手。
 */
final class CountryListHelper {

    private static final String TAG = "CountryListHelper";
    private static final int TAG_ROW_HOLDER_CACHE = 0x5A5A3001;
    private static final int TAG_ROW_POS_TYPE = 0x5A5A3002;

    private static final class AdapterItemHolder {
        Field fItemLayout;
        Field fNameTv;
        Field fCodeTv;
        Field fCheckIv;
        Field fBean;
        boolean valid;
    }

    private final Activity mActivity;
    private final View mListView;
    private final View mFloatingDivider;
    private final BaseAdapter mAdapter;
    private final String mSelectedCode;
    private final String mSelectedName;

    private final Field mFieldItemsList;
    private final Field mFieldIndexMap;
    private final Field mFieldCountryCode;
    private final ArrayList<Object> mOrigItems;
    private final LinkedHashMap<String, Integer> mOrigIndexMap;
    private final Method mMethodSetSelection;
    private final Method mMethodGetHeaderCount;

    private Field mBeanGroup;
    private Field mBeanIsDivider;
    private Field mBeanName;
    private Field mBeanCode;
    private Field mBeanEnName;
    private boolean mBeanValid = false;

    private CountryListHelper(
            Activity activity,
            View listView,
            View floatingDivider,
            BaseAdapter adapter,
            String selectedCode,
            String selectedName,
            Field fItemsList,
            Field fIndexMap,
            Field fCountryCode,
            ArrayList<Object> origItems,
            LinkedHashMap<String, Integer> origIndexMap,
            Method setSelection,
            Method getHeaderCount
    ) {
        this.mActivity = activity;
        this.mListView = listView;
        this.mFloatingDivider = floatingDivider;
        this.mAdapter = adapter;
        this.mSelectedCode = selectedCode;
        this.mSelectedName = selectedName;
        this.mFieldItemsList = fItemsList;
        this.mFieldIndexMap = fIndexMap;
        this.mFieldCountryCode = fCountryCode;
        this.mOrigItems = origItems;
        this.mOrigIndexMap = origIndexMap;
        this.mMethodSetSelection = setSelection;
        this.mMethodGetHeaderCount = getHeaderCount;
        resolveBeanReflect(origItems.get(0));
    }

    static CountryListHelper create(Activity activity, View listView, String selectedCode, String selectedName) {
        if (activity == null || listView == null) return null;
        try {
            Field fList = null;
            Field fMap = null;
            ArrayList<Object> origItems = null;
            LinkedHashMap<String, Integer> origMap = null;

            Class<?> actClz = activity.getClass();
            for (Field f : actClz.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                if (ArrayList.class.isAssignableFrom(f.getType())) {
                    Object val = f.get(activity);
                    if (val instanceof ArrayList) {
                        fList = f;
                        @SuppressWarnings("unchecked")
                        ArrayList<Object> raw = (ArrayList<Object>) val;
                        origItems = new ArrayList<>(raw);
                    }
                } else if (LinkedHashMap.class.isAssignableFrom(f.getType())) {
                    Object val = f.get(activity);
                    if (val instanceof LinkedHashMap) {
                        fMap = f;
                        @SuppressWarnings("unchecked")
                        LinkedHashMap<String, Integer> raw = (LinkedHashMap<String, Integer>) val;
                        origMap = new LinkedHashMap<>(raw);
                    }
                }
            }

            Field fCountryCode = null;
            for (Class<?> cur = actClz.getSuperclass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                try {
                    Field f = cur.getDeclaredField("countryCode");
                    f.setAccessible(true);
                    fCountryCode = f;
                    break;
                } catch (NoSuchFieldException ignored) {}
            }

            Object adapterObj = listView.getClass().getMethod("getAdapter").invoke(listView);
            BaseAdapter adapter = (adapterObj instanceof BaseAdapter) ? (BaseAdapter) adapterObj : null;
            Method setSelection = listView.getClass().getMethod("setSelection", int.class);
            Method getHeaderCount = listView.getClass().getMethod("getHeaderViewsCount");

            View floatingDivider = null;
            for (Field f : listView.getClass().getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == View.class) {
                    f.setAccessible(true);
                    Object v = f.get(listView);
                    if (v instanceof View) {
                        floatingDivider = (View) v;
                        break;
                    }
                }
            }

            if (origItems == null || origItems.isEmpty() || adapter == null || fList == null || fMap == null) {
                return null;
            }
            CountryListHelper helper = new CountryListHelper(
                    activity, listView, floatingDivider, adapter,
                    selectedCode, selectedName, fList, fMap, fCountryCode,
                    origItems, origMap, setSelection, getHeaderCount
            );
            return helper.mBeanValid ? helper : null;
        } catch (Throwable t) {
            PLog.w(TAG, "初始化国家列表反射助手失败: " + t.getMessage());
            return null;
        }
    }

    View getFloatingDivider() {
        return mFloatingDivider;
    }

    void notifyDataChanged() {
        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
    }

    void restoreOriginalData() {
        try {
            if (mFieldItemsList != null && mOrigItems != null) {
                mFieldItemsList.set(mActivity, mOrigItems);
            }
            if (mFieldIndexMap != null && mOrigIndexMap != null) {
                mFieldIndexMap.set(mActivity, mOrigIndexMap);
            }
            notifyDataChanged();
        } catch (Throwable ignored) {}
    }

    /**
     * 执行关键字过滤：返回是否仍有匹配项。
     * 注意：若返回 false（无结果），严禁把空列表写入 activity.c0，防止 PinnedDividerListView.onLayout 越界崩溃。
     */
    boolean filter(String rawQuery) {
        String q = rawQuery != null ? rawQuery.trim() : "";
        try {
            if (q.isEmpty() || "+".equals(q)) {
                mFieldItemsList.set(mActivity, new ArrayList<>(mOrigItems));
                mFieldIndexMap.set(mActivity, new LinkedHashMap<>(mOrigIndexMap));
                return true;
            }

            String qLower = q.toLowerCase(Locale.ROOT);
            String qCode = qLower.startsWith("+") ? qLower.substring(1).trim() : qLower;

            ArrayList<Object> filtered = new ArrayList<>();
            LinkedHashMap<String, Integer> filteredMap = new LinkedHashMap<>();

            Object pendingHeader = null;
            String pendingHeaderGroup = null;
            boolean headerAdded = false;

            for (Object item : mOrigItems) {
                boolean isDiv = readBooleanSafe(mBeanIsDivider, item, false);
                if (isDiv) {
                    pendingHeader = item;
                    pendingHeaderGroup = readStringSafe(mBeanGroup, item);
                    headerAdded = false;
                    continue;
                }
                String name = readStringSafe(mBeanName, item);
                String code = readStringSafe(mBeanCode, item);
                String enName = readStringSafe(mBeanEnName, item);

                boolean matched = name.toLowerCase(Locale.ROOT).contains(qLower)
                        || enName.toLowerCase(Locale.ROOT).contains(qLower)
                        || (!qCode.isEmpty() && code.toLowerCase(Locale.ROOT).contains(qCode));

                if (matched) {
                    if (pendingHeader != null && !headerAdded) {
                        if (!TextUtils.isEmpty(pendingHeaderGroup)) {
                            filteredMap.put(pendingHeaderGroup, filtered.size());
                        }
                        filtered.add(pendingHeader);
                        headerAdded = true;
                    }
                    filtered.add(item);
                }
            }

            if (filtered.isEmpty()) {
                return false;
            }

            mFieldItemsList.set(mActivity, filtered);
            mFieldIndexMap.set(mActivity, filteredMap);
            return true;
        } catch (Throwable t) {
            PLog.w(TAG, "过滤区号列表异常: " + t.getMessage());
            return true;
        }
    }

    @SuppressWarnings("unchecked")
    LinkedHashMap<String, Integer> getCurrentIndexMap() {
        try {
            Object val = mFieldIndexMap.get(mActivity);
            return (val instanceof LinkedHashMap) ? (LinkedHashMap<String, Integer>) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    void scrollToGroup(String rawKey) {
        if (TextUtils.isEmpty(rawKey)) return;
        LinkedHashMap<String, Integer> map = getCurrentIndexMap();
        if (map == null) return;
        Integer idx = map.get(rawKey);
        if (idx == null) return;
        try {
            int headerCount = (mMethodGetHeaderCount != null)
                    ? (Integer) mMethodGetHeaderCount.invoke(mListView) : 0;
            scrollToPosition(headerCount + idx);
        } catch (Throwable ignored) {}
    }

    void scrollToPosition(int pos) {
        try {
            if (mMethodSetSelection != null) {
                mMethodSetSelection.invoke(mListView, pos);
            }
        } catch (Throwable ignored) {}
    }

    void styleFloatingDivider(Context ctx, UiTheme theme) {
        styleDividerView(ctx, mFloatingDivider, theme);
    }

    void styleRow(int position, View itemView, UiTheme theme, boolean hasIndexBar) {
        if (theme == null || itemView == null) return;
        Context ctx = itemView.getContext();

        ArrayList<Object> curItems = getCurrentItemsList();
        if (curItems == null || position < 0 || position >= curItems.size()) return;
        Object bean = curItems.get(position);
        if (bean == null) return;

        if (readBooleanSafe(mBeanIsDivider, bean, false)) {
            styleDividerView(ctx, itemView, theme);
            return;
        }

        Object tag = itemView.getTag();
        if (tag == null) return;
        AdapterItemHolder holder = resolveRowHolder(tag);
        if (!holder.valid) return;

        try {
            RelativeLayout cardLayout = (RelativeLayout) holder.fItemLayout.get(tag);
            TextView nameTv = (TextView) holder.fNameTv.get(tag);
            TextView codeTv = (TextView) holder.fCodeTv.get(tag);
            ImageView checkIv = (holder.fCheckIv != null) ? (ImageView) holder.fCheckIv.get(tag) : null;
            if (cardLayout == null || nameTv == null || codeTv == null) return;

            if (itemView.getPaddingLeft() != 0 || itemView.getPaddingRight() != 0) {
                itemView.setPadding(0, 0, 0, 0);
            }
            itemView.setBackgroundColor(Color.TRANSPARENT);

            int leftMargin = UiDsl.dp(ctx, 16f);
            int rightMargin = UiDsl.dp(ctx, hasIndexBar ? 34f : 16f);
            if (cardLayout.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams clp = (ViewGroup.MarginLayoutParams) cardLayout.getLayoutParams();
                if (clp.leftMargin != leftMargin || clp.rightMargin != rightMargin) {
                    clp.leftMargin = leftMargin;
                    clp.rightMargin = rightMargin;
                    cardLayout.setLayoutParams(clp);
                }
            }

            int posType = resolveRowPositionType(curItems, position);
            Integer prevType = (Integer) cardLayout.getTag(TAG_ROW_POS_TYPE);
            Drawable bg = cardLayout.getBackground();
            if (!(bg instanceof CountryRowCardDrawable) || prevType == null || prevType != posType) {
                CountryRowCardDrawable cardBg = new CountryRowCardDrawable(ctx, theme, posType);
                cardLayout.setBackground(cardBg);
                cardLayout.setTag(TAG_ROW_POS_TYPE, posType);
            } else {
                ((CountryRowCardDrawable) bg).applyTheme(theme);
            }

            String itemCode = readStringSafe(mBeanCode, bean);
            String itemName = readStringSafe(mBeanName, bean);
            boolean isSelected = isCurrentSelectedItem(itemName, itemCode);

            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            nameTv.getPaint().setFakeBoldText(isSelected);
            nameTv.setTextColor(isSelected ? theme.accentTextColor : theme.textPrimary);

            codeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            codeTv.getPaint().setFakeBoldText(isSelected);
            codeTv.setTextColor(isSelected ? theme.accentTextColor : theme.textSecondary);

            int codeRightMargin = UiDsl.dp(ctx, (isSelected && checkIv != null) ? 38f : 16f);
            if (codeTv.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) codeTv.getLayoutParams();
                if (mlp.rightMargin != codeRightMargin) {
                    mlp.rightMargin = codeRightMargin;
                    codeTv.setLayoutParams(mlp);
                }
            }

            if (checkIv != null) {
                if (isSelected) {
                    int checkSize = UiDsl.dp(ctx, 16f);
                    checkIv.setImageDrawable(new CheckMarkDrawable(theme.accentTextColor));
                    checkIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    ViewGroup.LayoutParams clp = checkIv.getLayoutParams();
                    if (clp != null) {
                        clp.width = checkSize;
                        clp.height = checkSize;
                        if (clp instanceof RelativeLayout.LayoutParams) {
                            ((RelativeLayout.LayoutParams) clp).rightMargin = UiDsl.dp(ctx, 14f);
                        }
                        checkIv.setLayoutParams(clp);
                    }
                    checkIv.setVisibility(View.VISIBLE);
                } else {
                    checkIv.setVisibility(View.GONE);
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 列表分组字母与吸顶字母统一为通透悬浮样式，无全宽黑条，靠 PinnedDividerListView 自带 clipRect 干净切齐
     */
    private static void styleDividerView(Context ctx, View dividerView, UiTheme theme) {
        if (!(dividerView instanceof TextView) || theme == null) return;
        TextView tv = (TextView) dividerView;
        tv.setBackgroundColor(Color.TRANSPARENT);
        tv.setTextColor(theme.textSecondary);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        tv.setPadding(UiDsl.dp(ctx, 22f), 0, UiDsl.dp(ctx, 22f), 0);
        tv.setShadowLayer(4f, 0f, 1f, theme.textShadowColor);

        ViewGroup.LayoutParams lp = tv.getLayoutParams();
        int targetH = UiDsl.dp(ctx, 30f);
        if (lp != null && lp.height != targetH) {
            lp.height = targetH;
            tv.setLayoutParams(lp);
        }
    }

    private void resolveBeanReflect(Object sample) {
        if (sample == null || mBeanValid) return;
        Class<?> clz = sample.getClass();
        try {
            mBeanGroup = clz.getField("a");
            mBeanIsDivider = clz.getField("b");
            mBeanName = clz.getField("c");
            mBeanCode = clz.getField("d");
            mBeanEnName = clz.getField("e");
            mBeanValid = true;
            return;
        } catch (Throwable ignored) {}

        List<Field> strFields = new ArrayList<>();
        Field boolField = null;
        for (Field f : clz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            if (f.getType() == boolean.class && boolField == null) {
                boolField = f;
            } else if (f.getType() == String.class) {
                strFields.add(f);
            }
        }
        if (boolField != null && strFields.size() >= 4) {
            mBeanGroup = strFields.get(0);
            mBeanIsDivider = boolField;
            mBeanName = strFields.get(2);
            mBeanCode = strFields.get(3);
            mBeanEnName = strFields.get(1);
            mBeanValid = true;
        }
    }

    @SuppressWarnings("unchecked")
    private ArrayList<Object> getCurrentItemsList() {
        try {
            Object val = mFieldItemsList.get(mActivity);
            return (val instanceof ArrayList) ? (ArrayList<Object>) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isCurrentSelectedItem(String itemName, String itemCode) {
        String activeCode = mSelectedCode;
        if (TextUtils.isEmpty(activeCode) && mFieldCountryCode != null) {
            try {
                Object v = mFieldCountryCode.get(mActivity);
                if (v instanceof String) activeCode = ((String) v).trim();
            } catch (Throwable ignored) {}
        }
        if (TextUtils.isEmpty(activeCode) || !activeCode.equals(itemCode)) {
            return false;
        }
        if (!TextUtils.isEmpty(mSelectedName)) {
            return mSelectedName.equals(itemName);
        }
        return true;
    }

    private int resolveRowPositionType(ArrayList<Object> items, int pos) {
        boolean prevIsDiv = (pos - 1 < 0) || readBooleanSafe(mBeanIsDivider, items.get(pos - 1), false);
        boolean nextIsDiv = (pos + 1 >= items.size()) || readBooleanSafe(mBeanIsDivider, items.get(pos + 1), false);
        if (prevIsDiv && nextIsDiv) return CountryRowCardDrawable.POS_ALONE;
        if (prevIsDiv) return CountryRowCardDrawable.POS_TOP;
        if (nextIsDiv) return CountryRowCardDrawable.POS_BOTTOM;
        return CountryRowCardDrawable.POS_MIDDLE;
    }

    private AdapterItemHolder resolveRowHolder(Object tag) {
        Object cached = mListView.getTag(TAG_ROW_HOLDER_CACHE);
        if (cached instanceof AdapterItemHolder) {
            return (AdapterItemHolder) cached;
        }
        AdapterItemHolder h = new AdapterItemHolder();
        Class<?> clz = tag.getClass();
        try {
            h.fItemLayout = clz.getField("a");
            h.fNameTv = clz.getField("b");
            h.fCodeTv = clz.getField("c");
            h.fCheckIv = clz.getField("d");
            h.fBean = clz.getField("e");
            h.valid = true;
        } catch (Throwable ignored) {
            List<Field> textFields = new ArrayList<>();
            for (Field f : clz.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Class<?> t = f.getType();
                if (RelativeLayout.class.isAssignableFrom(t) && h.fItemLayout == null) {
                    h.fItemLayout = f;
                } else if (TextView.class.isAssignableFrom(t)) {
                    textFields.add(f);
                } else if (ImageView.class.isAssignableFrom(t) && h.fCheckIv == null) {
                    h.fCheckIv = f;
                } else if (!View.class.isAssignableFrom(t) && h.fBean == null) {
                    h.fBean = f;
                }
            }
            if (h.fItemLayout != null && textFields.size() >= 2) {
                h.fNameTv = textFields.get(0);
                h.fCodeTv = textFields.get(1);
                h.valid = true;
            }
        }
        if (h.valid) {
            mListView.setTag(TAG_ROW_HOLDER_CACHE, h);
        }
        return h;
    }

    private static boolean readBooleanSafe(Field f, Object obj, boolean fallback) {
        if (f == null || obj == null) return fallback;
        try {
            return f.getBoolean(obj);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String readStringSafe(Field f, Object obj) {
        if (f == null || obj == null) return "";
        try {
            Object v = f.get(obj);
            return v != null ? v.toString() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static final class CheckMarkDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        CheckMarkDrawable(int color) {
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setColor(color);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float ox = b.left + (w - s) * 0.5f;
            float oy = b.top + (h - s) * 0.5f;
            mPaint.setStrokeWidth(Math.max(2.2f, s * 0.135f));
            mPath.reset();
            mPath.moveTo(ox + s * 0.18f, oy + s * 0.52f);
            mPath.lineTo(ox + s * 0.42f, oy + s * 0.75f);
            mPath.lineTo(ox + s * 0.84f, oy + s * 0.28f);
            canvas.drawPath(mPath, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}