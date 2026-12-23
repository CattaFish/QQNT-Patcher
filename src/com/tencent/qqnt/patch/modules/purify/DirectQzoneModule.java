package com.tencent.qqnt.patch.modules.purify;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import com.tencent.mobileqq.qroute.QRoute;
import com.tencent.mobileqq.qroute.QRouteApi;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.PatchBridge;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

public class DirectQzoneModule implements IPatchModule {

    private static final String TAG = "DirectQzone";
    public static final String FEATURE_ID = "direct_qzone";

    private static final String QZONE_FRAME_TAG = "QzoneFrameFragment";
    private static final float TAB_BAR_HEIGHT_DP = 53.0f;

    private static final String CLS_SIMPLE_UI_UTIL = "com.tencent.mobileqq.simpleui.SimpleUIUtil";
    private static final String CLS_QQ_THEME = "com.tencent.mobileqq.utils.QQTheme";
    private static final String CLS_QUI_TOKEN_MGR = "gf0.a";
    private static final String CLS_FRAME_FRAGMENT = "com.tencent.mobileqq.app.FrameFragment";
    private static final String CLS_TAB_FRAME_CONTROLLER = "com.tencent.mobileqq.activity.home.ITabFrameController";
    private static final String CLS_QZONE_PAGE_API = "com.tencent.qzonehub.api.IQZonePageApi";
    private static final String CLS_QZONE_API_PROXY = "cooperation.qzone.api.QZoneApiProxy";
    private static final String CLS_QZONE_FRAGMENT_IMPL = "cooperation.qzone.api.QzoneFragmentImpl";
    private static final String CLS_APP_RUNTIME = "mqq.app.AppRuntime";
    private static final String CLS_ANDROIDX_FRAGMENT = "androidx.fragment.app.Fragment";
    private static final String CLS_FEED_PRO_FRIEND_FRAGMENT = "com.qzone.reborn.feedpro.fragment.QzoneFriendFeedProFragment";
    private static final String CLS_FEED_PRO_BASE_FRAGMENT = "com.qzone.reborn.feedpro.fragment.QzoneBaseFeedProFragment";
    private static final String CLS_FEED_PRO_TITLE_BTN = "com.qzone.reborn.feedpro.widget.title.QzoneFeedProTitleBtnV2";
    private static final String CLS_SIMPLE_EVENT_BUS = "com.tencent.biz.richframework.eventbus.SimpleEventBus";
    private static final String CLS_SIMPLE_BASE_EVENT = "com.tencent.biz.richframework.eventbus.SimpleBaseEvent";
    private static final String CLS_FEED_PRO_REFRESH_EVENT = "com.qzone.reborn.feedpro.event.QzoneFeedProRefreshEvent";
    private static final String CLS_FEEDX_REFRESH_EVENT = "com.qzone.reborn.event.QZoneFeedxRefreshEvent";

    private static final int QUI_THEME_NIGHT = 1002;
    private static final int FALLBACK_NIGHT_LINK_COLOR = 0xFF8CAEFF;

    private static final String[] SKIN_BG_DRAWABLE_TOKENS = new String[]{
            "skin_header_bar_bg",
            "skin_background",
            "skin_tabbar_bg"
    };

    private static final String[] TITLE_BG_COLOR_TOKENS = new String[]{
            "qui_common_bg_nav_secondary",
            "qui_common_bg_nav_primary",
            "qui_common_bg_bottom_standard",
            "qui_common_bg_bottom_light",
            "qui_common_fill_light_primary"
    };

    private static final Set<Object> sEmbeddedFeedProFragments =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));

    private static volatile WeakReference<Object> sFrameFragmentRef = null;
    private static volatile boolean sShowingQzoneFrame = false;
    private static volatile Boolean sLastEnabledState = null;

    private static volatile boolean sElderModeLookedUp = false;
    private static volatile Method sElderModeMethod = null;

    private static volatile boolean sFeedProFlagFieldLookedUp = false;
    private static volatile Field sFeedProFlagField = null;

    private static final class OpaqueTitleLayerDrawable extends LayerDrawable {
        OpaqueTitleLayerDrawable(Drawable[] layers) {
            super(layers);
        }
    }

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "动态页直达空间";
    }

    @Override
    public String getSubName() {
        return "点击底部动态直接显示新版 QQ 空间页";
    }

    @Override
    public String getCategory() {
        return CATEGORY_PURIFY;
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public int getOrder() {
        return 13;
    }

    @Override
    public void onInit(Context context) {
        sLastEnabledState = Boolean.valueOf(isEnabled());
    }

    @Override
    public void setEnabled(boolean enabled) {
        IPatchModule.super.setEnabled(enabled);
        sLastEnabledState = Boolean.valueOf(enabled);
        triggerHotRefresh(enabled, true);
    }

    @Override
    public void onConfigReload() {
        boolean curEnabled = isEnabled();
        Boolean prev = sLastEnabledState;
        sLastEnabledState = Boolean.valueOf(curEnabled);
        if (prev != null && prev.booleanValue() == curEnabled) {
            return;
        }
        triggerHotRefresh(curEnabled, false);
    }

    public static boolean isModuleActive() {
        return PatchBridge.isEnabled(FEATURE_ID);
    }

    public static boolean isEmbeddedFeedProFragment(Object fragment) {
        return fragment != null && sEmbeddedFeedProFragments.contains(fragment);
    }

    /**
     * 在 QZoneApiProxyImpl->needShowQzoneFrame 入口放行，兼容平板与强制平板模式。
     */
    public static boolean shouldForceShowQzoneFrame(Object context, Object appRuntime) {
        return isModuleActive() && context != null && appRuntime != null;
    }

    /**
     * 过滤底栏 QZONE/LEBA 业务切换中的平板分栏拦截。
     */
    public static boolean filterSplitViewBlock(boolean isSplitViewMode) {
        if (isModuleActive()) {
            return false;
        }
        return isSplitViewMode;
    }

    /**
     * 同步置位 QzoneFeedProABManager 中的静态布尔标记，使 FeedPro 状态在全模块保持一致。
     */
    public static void markFeedProEnabled(Object abManager) {
        if (abManager == null) {
            return;
        }
        if (!sFeedProFlagFieldLookedUp) {
            sFeedProFlagFieldLookedUp = true;
            try {
                for (Field f : abManager.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                        f.setAccessible(true);
                        sFeedProFlagField = f;
                        break;
                    }
                }
            } catch (Throwable t) {
                PLog.w(TAG, "定位 FeedPro 状态标记字段失败: " + t.getMessage());
            }
        }
        Field f = sFeedProFlagField;
        if (f != null) {
            try {
                f.setBoolean(null, true);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 接管 FeedPro 链接/昵称颜色工具类中的 ResourcesCompat.getColor 调用。
     * 当页面处于深色视觉状态，而原生链接色因系统浅色冷启动读到暗色时，
     * 优先选用当前主题的 qui_common_text_link，其次回退到 QUI 夜间色板或高可读亮蓝。
     */
    public static int getFeedProLinkColor(Resources res, int resId, Object themeObj) {
        Resources.Theme theme = (themeObj instanceof Resources.Theme) ? (Resources.Theme) themeObj : null;
        int origColor = readColorCompat(res, resId, theme);
        if (!isModuleActive() || res == null) {
            return origColor;
        }

        try {
            Context ctx = AppContext.get();
            String pkg = (ctx != null) ? ctx.getPackageName() : null;

            Integer textPrimary = readNamedColor(res, theme, pkg, "qui_common_text_primary");
            Integer bgLight = readNamedColor(res, theme, pkg, "qui_common_bg_bottom_light");
            Integer bgStd = readNamedColor(res, theme, pkg, "qui_common_bg_bottom_standard");

            boolean isDarkScreen = (textPrimary != null && computeLuminance(textPrimary.intValue()) > 0.55)
                    || (bgLight != null && Color.alpha(bgLight.intValue()) >= 200 && computeLuminance(bgLight.intValue()) < 0.42)
                    || (bgStd != null && Color.alpha(bgStd.intValue()) >= 200 && computeLuminance(bgStd.intValue()) < 0.42)
                    || invokeQQThemeBool("isNowThemeIsNight");

            if (isDarkScreen && computeLuminance(origColor) < 0.42) {
                Integer themeLink = readNamedColor(res, theme, pkg, "qui_common_text_link");
                if (themeLink != null && Color.alpha(themeLink.intValue()) >= 160
                        && computeLuminance(themeLink.intValue()) >= 0.42) {
                    return themeLink.intValue();
                }

                Integer nightColor = queryQuiNightColor(ctx, resId);
                if (nightColor != null && computeLuminance(nightColor.intValue()) >= 0.42) {
                    return nightColor.intValue();
                }

                if (pkg != null) {
                    int linkId = res.getIdentifier("qui_common_text_link", "color", pkg);
                    if (linkId != 0 && linkId != resId) {
                        Integer linkNight = queryQuiNightColor(ctx, linkId);
                        if (linkNight != null && computeLuminance(linkNight.intValue()) >= 0.42) {
                            return linkNight.intValue();
                        }
                    }
                }
                return FALLBACK_NIGHT_LINK_COLOR;
            }
        } catch (Throwable t) {
            PLog.d(TAG, "修正 FeedPro 链接色异常: " + t.getMessage());
        }
        return origColor;
    }

    /**
     * 在 QzoneFrame->initQzoneFrameFragment 中尝试挂载新版 QzoneFriendFeedProFragment。
     */
    public static boolean tryInitFeedProInQzoneFrame(Object qzoneFrameObj) {
        if (!isModuleActive() || qzoneFrameObj == null) {
            return false;
        }

        Object fragment = null;
        try {
            ClassLoader cl = qzoneFrameObj.getClass().getClassLoader();
            Object activity = invokeNoArgMethod(qzoneFrameObj, "getActivity");
            Object app = getFieldRecursive(qzoneFrameObj, "app");
            Object fm = getFieldRecursive(qzoneFrameObj, "mFragmentManager");
            Object containerObj = getFieldRecursive(qzoneFrameObj, "mQzoneContainer");

            if (!(activity instanceof Activity) || app == null || fm == null || !(containerObj instanceof ViewGroup)) {
                PLog.w(TAG, "QzoneFrame 上下文不完整，降级为默认空间页");
                return false;
            }

            ViewGroup container = (ViewGroup) containerObj;
            fragment = createFeedProFragment((Activity) activity, app, cl);
            if (fragment == null) {
                PLog.w(TAG, "创建 QzoneFriendFeedProFragment 失败，降级为默认空间页");
                return false;
            }

            sEmbeddedFeedProFragments.add(fragment);

            cleanupEmbeddedFeedProFragment(qzoneFrameObj);
            invokeNoArgMethod(qzoneFrameObj, "ensureFragmentRemoved");

            setFieldRecursive(qzoneFrameObj, "mFragment", fragment);
            setStaticBooleanIfExists(qzoneFrameObj.getClass(), "mIsShowOldQZoneFrame", true);
            setStaticBooleanIfExists(qzoneFrameObj.getClass(), "mIsNewConciseQzoneFrame", false);

            Class<?> fragmentCls = loadHostClass(CLS_ANDROIDX_FRAGMENT, cl);
            if (fragmentCls == null) {
                sEmbeddedFeedProFragments.remove(fragment);
                return false;
            }

            Object tx = invokeNoArgMethod(fm, "beginTransaction");
            if (tx == null) {
                sEmbeddedFeedProFragments.remove(fragment);
                return false;
            }

            Method addMethod = findMethodRecursive(tx.getClass(), "add", fragmentCls, String.class);
            Method commitMethod = findMethodRecursive(tx.getClass(), "commitNowAllowingStateLoss");
            if (addMethod == null || commitMethod == null) {
                sEmbeddedFeedProFragments.remove(fragment);
                return false;
            }

            addMethod.invoke(tx, fragment, QZONE_FRAME_TAG);
            commitMethod.invoke(tx);

            Object viewObj = invokeNoArgMethod(fragment, "getView");
            if (viewObj instanceof View) {
                View fragView = (View) viewObj;
                if (fragView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) fragView.getParent()).removeView(fragView);
                }
                container.removeAllViews();
                container.addView(fragView);
                PLog.i(TAG, "QzoneFrame 已成功内嵌新版 QzoneFriendFeedProFragment");
                return true;
            }

            PLog.w(TAG, "内嵌 FeedPro Fragment getView 为空，执行回退");
            sEmbeddedFeedProFragments.remove(fragment);
            removeSingleFragment(fm, fragment, cl);
            setFieldRecursive(qzoneFrameObj, "mFragment", null);
            return false;
        } catch (Throwable t) {
            PLog.e(TAG, "内嵌新版 FeedPro 失败，安全降级回 FeedX", t);
            if (fragment != null) {
                sEmbeddedFeedProFragments.remove(fragment);
                try {
                    Object fm = getFieldRecursive(qzoneFrameObj, "mFragmentManager");
                    if (fm != null) {
                        removeSingleFragment(fm, fragment, qzoneFrameObj.getClass().getClassLoader());
                    }
                    setFieldRecursive(qzoneFrameObj, "mFragment", null);
                } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    /**
     * 在 QzoneFrame->ensureFragmentRemoved 入口同步移除可能残留的内嵌 FeedPro Fragment。
     */
    public static void cleanupEmbeddedFeedProFragment(Object qzoneFrameObj) {
        if (qzoneFrameObj == null) {
            return;
        }
        try {
            Object fm = getFieldRecursive(qzoneFrameObj, "mFragmentManager");
            if (fm == null) {
                return;
            }
            ClassLoader cl = qzoneFrameObj.getClass().getClassLoader();
            Class<?> baseFeedProCls = loadHostClass(CLS_FEED_PRO_BASE_FRAGMENT, cl);
            Object listObj = invokeNoArgMethod(fm, "getFragments");
            boolean removedAny = false;

            if (listObj instanceof List) {
                List<?> fragments = (List<?>) listObj;
                for (int i = fragments.size() - 1; i >= 0; i--) {
                    Object f = fragments.get(i);
                    if (f == null) {
                        continue;
                    }
                    boolean isTarget = sEmbeddedFeedProFragments.contains(f);
                    if (!isTarget && baseFeedProCls != null && baseFeedProCls.isInstance(f)) {
                        Object tag = invokeNoArgMethod(f, "getTag");
                        if (QZONE_FRAME_TAG.equals(tag)) {
                            isTarget = true;
                        }
                    }
                    if (isTarget) {
                        sEmbeddedFeedProFragments.remove(f);
                        removeSingleFragment(fm, f, cl);
                        removedAny = true;
                    }
                }
            }

            if (removedAny) {
                Object containerObj = getFieldRecursive(qzoneFrameObj, "mQzoneContainer");
                if (containerObj instanceof ViewGroup) {
                    ((ViewGroup) containerObj).removeAllViews();
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "清理内嵌 FeedPro Fragment 异常: " + t.getMessage());
        }
    }

    /**
     * 再次点击底部“动态”Tab 时触发内嵌 FeedPro 回顶刷新。
     */
    public static boolean onQzoneFrameTabClick(Object qzoneFrameObj) {
        if (qzoneFrameObj == null) {
            return false;
        }
        Object fragment = getFieldRecursive(qzoneFrameObj, "mFragment");
        if (!isEmbeddedFeedProFragment(fragment)) {
            return false;
        }

        try {
            ClassLoader cl = fragment.getClass().getClassLoader();
            if (dispatchSimpleEvent(cl, CLS_FEED_PRO_REFRESH_EVENT)) {
                return true;
            }
            if (dispatchSimpleEvent(cl, CLS_FEEDX_REFRESH_EVENT)) {
                return true;
            }
        } catch (Throwable t) {
            PLog.w(TAG, "触发 FeedPro 底栏回顶刷新失败: " + t.getMessage());
        }
        return true;
    }

    /**
     * 将返回键优先交给内嵌 FeedPro（例如关闭评论/分享浮层），未消费时继续走宿主默认返回逻辑。
     */
    public static boolean handleQzoneFrameBackPressed(Object qzoneFrameObj) {
        if (qzoneFrameObj == null) {
            return false;
        }
        Object fragment = getFieldRecursive(qzoneFrameObj, "mFragment");
        if (!isEmbeddedFeedProFragment(fragment)) {
            return false;
        }
        try {
            Object res = invokeNoArgMethod(fragment, "onBackEvent");
            return (res instanceof Boolean) && ((Boolean) res).booleanValue();
        } catch (Throwable t) {
            PLog.d(TAG, "分发内嵌 FeedPro 返回键异常: " + t.getMessage());
            return false;
        }
    }

    /**
     * 防护 QzoneFrame->onSwitchOutofQzone 对非 QzoneFragmentImpl 实例的无检查强转。
     */
    public static void safeSwitchOutofQzone(Object fragment) {
        if (fragment == null || isEmbeddedFeedProFragment(fragment)) {
            return;
        }
        try {
            Class<?> implCls = loadHostClass(CLS_QZONE_FRAGMENT_IMPL, fragment.getClass().getClassLoader());
            if (implCls != null && implCls.isInstance(fragment)) {
                Method m = implCls.getMethod("onSwitchOutofQzone");
                m.invoke(fragment);
            }
        } catch (Throwable t) {
            PLog.d(TAG, "调用 onSwitchOutofQzone 跳过: " + t.getMessage());
        }
    }

    /**
     * 防护 QzoneFrame 内部类（如 QzoneFrame$a 广播接收器）通过桥接方法读取 mFragment 后强转 QzoneFragmentImpl。
     */
    public static boolean isQzoneFrameHostingFeedPro(Object qzoneFrameObj) {
        if (qzoneFrameObj == null) {
            return false;
        }
        Object fragment = getFieldRecursive(qzoneFrameObj, "mFragment");
        return isEmbeddedFeedProFragment(fragment);
    }

    /**
     * 仅对内嵌 FeedPro 实例隐藏顶部标题栏左上角返回按钮，并确保滑动渐变后标题栏背景按当前主题呈实色防透字。
     */
    public static void onFeedProTitleInitialized(Object titlePartObj, Object titleViewObj) {
        if (titlePartObj == null || titleViewObj == null) {
            return;
        }
        try {
            Object partHost = invokeNoArgMethod(titlePartObj, "getPartHost");
            if (!isEmbeddedFeedProFragment(partHost)) {
                return;
            }

            Class<?> btnCls = loadHostClass(CLS_FEED_PRO_TITLE_BTN, titleViewObj.getClass().getClassLoader());
            if (btnCls != null) {
                for (Class<?> cur = titleViewObj.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                    boolean hidden = false;
                    for (Field f : cur.getDeclaredFields()) {
                        if (btnCls.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object btnObj = f.get(titleViewObj);
                            if (btnObj instanceof View) {
                                View btn = (View) btnObj;
                                btn.setVisibility(View.GONE);
                                btn.setOnClickListener(null);
                                hidden = true;
                                break;
                            }
                        }
                    }
                    if (hidden) {
                        break;
                    }
                }
            }

            if (titleViewObj instanceof View) {
                scheduleOpaqueTitleBackground((View) titleViewObj);
            }
        } catch (Throwable t) {
            PLog.w(TAG, "初始化内嵌 FeedPro 标题栏异常: " + t.getMessage());
        }
    }

    private static void scheduleOpaqueTitleBackground(final View titleView) {
        final View bgView = findTitleBackgroundView(titleView);
        if (bgView == null) {
            return;
        }
        titleView.post(new Runnable() {
            @Override
            public void run() {
                applyOpaqueTitleBackground(titleView, bgView);
            }
        });
    }

    private static View findTitleBackgroundView(View titleView) {
        for (Class<?> cur = titleView.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (f.getType() != View.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(titleView);
                    if (val instanceof View && !(val instanceof ViewGroup)) {
                        View v = (View) val;
                        if (v.getBackground() != null) {
                            return v;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static void applyOpaqueTitleBackground(View titleView, View bgView) {
        try {
            Drawable origBg = bgView.getBackground();
            if (origBg == null || origBg instanceof OpaqueTitleLayerDrawable) {
                return;
            }
            Resources res = titleView.getResources();
            if (isDrawableOpaque(origBg, res)) {
                return;
            }

            int themeBgColor = resolveThemeOpaqueTopColor(titleView, res);
            Drawable wrapped = new OpaqueTitleLayerDrawable(new Drawable[]{
                    new ColorDrawable(themeBgColor),
                    origBg
            });
            bgView.setBackground(wrapped);
            PLog.d(TAG, "内嵌 FeedPro 标题栏已补全主题实色底图: #" + Integer.toHexString(themeBgColor));
        } catch (Throwable t) {
            PLog.w(TAG, "设置标题栏主题实色背景失败: " + t.getMessage());
        }
    }

    private static boolean isDrawableOpaque(Drawable d, Resources res) {
        if (d.getOpacity() == PixelFormat.OPAQUE) {
            return true;
        }
        if (d instanceof ColorDrawable) {
            return Color.alpha(((ColorDrawable) d).getColor()) >= 250;
        }
        Bitmap bmp = renderDrawableSample(d, res, 16, 16);
        if (bmp == null) {
            return false;
        }
        try {
            for (int y = 2; y <= 11; y += 3) {
                for (int x = 2; x <= 13; x += 3) {
                    if (Color.alpha(bmp.getPixel(x, y)) < 250) {
                        return false;
                    }
                }
            }
            return true;
        } finally {
            bmp.recycle();
        }
    }

    private static int resolveThemeOpaqueTopColor(View titleView, Resources res) {
        Context ctx = titleView.getContext();
        Resources.Theme theme = (ctx != null) ? ctx.getTheme() : null;
        String pkg = (ctx != null) ? ctx.getPackageName() : null;

        // 1. 优先沿窗口内父容器及底层皮肤视图采样非纯黑背景
        //    官方个性主题在 QZoneQUIProfileResources 下 qui_common_bg_nav_secondary
        //    可能仍返回默认夜间灰（如 #ff1a1c1e），而容器与皮肤层已持有真实主题色
        ViewParent parent = titleView.getParent();
        while (parent instanceof View) {
            View pv = (View) parent;
            ViewParent grandParent = pv.getParent();
            if (!(grandParent instanceof View)) {
                break;
            }
            Integer color = extractTopOpaqueColorFromDrawable(pv.getBackground(), res);
            if (color != null && !isPureBlack(color.intValue())) {
                return color.intValue();
            }
            if (pv instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) pv;
                if (vg.getChildCount() > 0) {
                    View firstChild = vg.getChildAt(0);
                    if (firstChild != null && firstChild != titleView && !isAncestorOf(firstChild, titleView)) {
                        Integer childColor = extractTopOpaqueColorFromDrawable(firstChild.getBackground(), res);
                        if (childColor != null && !isPureBlack(childColor.intValue())) {
                            return childColor.intValue();
                        }
                    }
                }
            }
            parent = grandParent;
        }

        // 2. 次选采样当前主题的皮肤背景 Drawable（默认夜间模式中这些资源为纯黑占位图，会被跳过）
        if (res != null && pkg != null) {
            for (String name : SKIN_BG_DRAWABLE_TOKENS) {
                Integer skinColor = readNamedDrawableTopColor(res, theme, pkg, name);
                if (skinColor != null && !isPureBlack(skinColor.intValue())) {
                    return skinColor.intValue();
                }
            }
        }

        // 3. 回退到宿主当前主题的 QUI 导航与底部背景 Token
        Integer firstOpaqueToken = null;
        if (res != null && pkg != null) {
            for (String token : TITLE_BG_COLOR_TOKENS) {
                Integer val = readNamedColor(res, theme, pkg, token);
                if (val == null) {
                    continue;
                }
                int c = val.intValue();
                if (Color.alpha(c) >= 245) {
                    int opaque = c | 0xFF000000;
                    if (firstOpaqueToken == null) {
                        firstOpaqueToken = Integer.valueOf(opaque);
                    }
                    if (!isPureBlack(opaque)) {
                        return opaque;
                    }
                }
            }
        }

        if (firstOpaqueToken != null) {
            return firstOpaqueToken.intValue();
        }

        if (ctx != null && theme != null) {
            TypedValue tv = new TypedValue();
            if (theme.resolveAttribute(android.R.attr.windowBackground, tv, true)) {
                if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                    if (Color.alpha(tv.data) >= 250 && !isPureBlack(tv.data)) {
                        return tv.data;
                    }
                } else if (tv.resourceId != 0 && res != null) {
                    try {
                        Drawable winBg = (Build.VERSION.SDK_INT >= 21)
                                ? res.getDrawable(tv.resourceId, theme)
                                : res.getDrawable(tv.resourceId);
                        Integer color = extractTopOpaqueColorFromDrawable(winBg, res);
                        if (color != null && !isPureBlack(color.intValue())) {
                            return color.intValue();
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        boolean isNight = invokeQQThemeBool("isNowThemeIsNight")
                || (res != null && (res.getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
        return isNight ? Color.parseColor("#141416") : Color.WHITE;
    }

    private static Integer readNamedDrawableTopColor(Resources res, Resources.Theme theme, String pkg, String entryName) {
        if (res == null || pkg == null || entryName == null) {
            return null;
        }
        try {
            int id = res.getIdentifier(entryName, "drawable", pkg);
            if (id == 0) {
                return null;
            }
            Drawable d = (Build.VERSION.SDK_INT >= 21) ? res.getDrawable(id, theme) : res.getDrawable(id);
            return extractTopOpaqueColorFromDrawable(d, res);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isAncestorOf(View candidate, View target) {
        ViewParent p = target.getParent();
        while (p instanceof View) {
            if (p == candidate) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private static boolean isPureBlack(int color) {
        return (color & 0x00FFFFFF) == 0;
    }

    private static Integer readNamedColor(Resources res, Resources.Theme theme, String pkg, String entryName) {
        if (res == null || pkg == null || entryName == null) {
            return null;
        }
        try {
            int id = res.getIdentifier(entryName, "color", pkg);
            if (id == 0) {
                return null;
            }
            return Integer.valueOf(readColorCompat(res, id, theme));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int readColorCompat(Resources res, int resId, Resources.Theme theme) {
        if (res == null || resId == 0) {
            return 0;
        }
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                return res.getColor(resId, theme);
            }
            return res.getColor(resId);
        } catch (Throwable t) {
            try {
                return res.getColor(resId);
            } catch (Throwable ignored) {
                return 0;
            }
        }
    }

    private static Integer queryQuiNightColor(Context ctx, int resId) {
        if (ctx == null || resId == 0) {
            return null;
        }
        try {
            Class<?> mgrCls = loadHostClass(CLS_QUI_TOKEN_MGR, ctx.getClassLoader());
            if (mgrCls == null) {
                return null;
            }
            Method getInstance = mgrCls.getMethod("c");
            Object mgr = getInstance.invoke(null);
            if (mgr == null) {
                return null;
            }
            Method getColor = mgrCls.getMethod("d", Context.class, int.class, int.class);
            Object val = getColor.invoke(mgr, ctx, Integer.valueOf(resId), Integer.valueOf(QUI_THEME_NIGHT));
            if (val instanceof Integer) {
                int c = ((Integer) val).intValue();
                if (c != 0xFFFF0000 && c != 0) {
                    return Integer.valueOf(c);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean invokeQQThemeBool(String methodName) {
        try {
            Class<?> cls = loadHostClass(CLS_QQ_THEME, null);
            if (cls == null) {
                return false;
            }
            Method m = cls.getMethod(methodName);
            Object val = m.invoke(null);
            return (val instanceof Boolean) && ((Boolean) val).booleanValue();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double computeLuminance(int color) {
        return (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0;
    }

    private static Integer extractTopOpaqueColorFromDrawable(Drawable d, Resources res) {
        if (d == null) {
            return null;
        }
        if (d instanceof ColorDrawable) {
            int c = ((ColorDrawable) d).getColor();
            return (Color.alpha(c) >= 245) ? Integer.valueOf(c | 0xFF000000) : null;
        }

        final int w = 64;
        final int h = 128;
        Bitmap bmp = renderDrawableSample(d, res, w, h);
        if (bmp == null) {
            return null;
        }
        try {
            long rSum = 0L;
            long gSum = 0L;
            long bSum = 0L;
            int count = 0;
            for (int y = 2; y <= 10; y += 2) {
                for (int x = 4; x < w - 4; x += 6) {
                    int px = bmp.getPixel(x, y);
                    if (Color.alpha(px) >= 245) {
                        rSum += Color.red(px);
                        gSum += Color.green(px);
                        bSum += Color.blue(px);
                        count++;
                    }
                }
            }
            if (count == 0) {
                return null;
            }
            return Integer.valueOf(Color.rgb(
                    (int) (rSum / count),
                    (int) (gSum / count),
                    (int) (bSum / count)
            ));
        } finally {
            bmp.recycle();
        }
    }

    private static Bitmap renderDrawableSample(Drawable d, Resources res, int width, int height) {
        if (d == null) {
            return null;
        }
        Drawable target = null;
        boolean usingOriginal = false;
        Rect savedBounds = null;
        try {
            Drawable.ConstantState cs = d.getConstantState();
            if (cs != null) {
                target = (res != null) ? cs.newDrawable(res) : cs.newDrawable();
            }
        } catch (Throwable ignored) {}

        if (target == null) {
            target = d;
            usingOriginal = true;
            savedBounds = new Rect(d.getBounds());
        }

        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            target.setBounds(0, 0, width, height);
            target.draw(canvas);
            return bmp;
        } catch (Throwable t) {
            if (bmp != null) {
                bmp.recycle();
            }
            return null;
        } finally {
            if (usingOriginal && savedBounds != null) {
                try {
                    d.setBounds(savedBounds);
                } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * 仅对内嵌 FeedPro 实例设置底部 53dp 避让边距，避免内容被底栏遮挡。
     */
    public static void onFeedProViewCreated(Object fragmentObj, final View contentView) {
        if (!isEmbeddedFeedProFragment(fragmentObj) || contentView == null) {
            return;
        }
        final Runnable applyPadding = new Runnable() {
            @Override
            public void run() {
                try {
                    View target = findBlockContainerView(contentView);
                    if (target == null) {
                        return;
                    }
                    int bottomPad = UiUtils.dp2px(target.getContext(), TAB_BAR_HEIGHT_DP);
                    if (target.getPaddingBottom() < bottomPad) {
                        target.setPadding(
                                target.getPaddingLeft(),
                                target.getPaddingTop(),
                                target.getPaddingRight(),
                                bottomPad
                        );
                    }
                } catch (Throwable t) {
                    PLog.w(TAG, "设置内嵌 FeedPro 底部避让边距失败: " + t.getMessage());
                }
            }
        };
        applyPadding.run();
        contentView.post(applyPadding);
    }

    /**
     * 修正底部“动态”Tab 红点聚合模式。
     */
    public static boolean overrideOnlyShowQzoneRedDot(boolean original) {
        if (original) {
            return true;
        }
        return isModuleActive();
    }

    /**
     * 由 LebaUIStyleSettingApiImpl->setFrameFragment 调用，缓存主界面 FrameFragment 弱引用。
     */
    public static void onFrameFragmentAttached(Object frameFragment) {
        if (frameFragment != null) {
            sFrameFragmentRef = new WeakReference<>(frameFragment);
        }
    }

    /**
     * 由 LebaUIStyleSettingApiImpl->setNeedShowQZoneFrame 调用，同步底栏实际挂载态。
     */
    public static void onQzoneFrameStateChanged(boolean showing) {
        sShowingQzoneFrame = showing;
    }

    private static Object createFeedProFragment(Activity activity, Object app, ClassLoader cl) {
        try {
            Class<?> proxyCls = loadHostClass(CLS_QZONE_API_PROXY, cl);
            Class<?> appRuntimeCls = loadHostClass(CLS_APP_RUNTIME, cl);
            if (proxyCls != null && appRuntimeCls != null) {
                Method createMethod = proxyCls.getMethod("createLebaFragment", Activity.class, appRuntimeCls, String.class);
                Object frag = createMethod.invoke(null, activity, app, CLS_FEED_PRO_FRIEND_FRAGMENT);
                if (frag != null) {
                    return frag;
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "通过 QZoneApiProxy 创建 FeedPro Fragment 失败，尝试直接构造: " + t.getMessage());
        }

        try {
            Class<?> fragCls = loadHostClass(CLS_FEED_PRO_FRIEND_FRAGMENT, cl);
            if (fragCls != null) {
                Constructor<?> ctor = fragCls.getDeclaredConstructor();
                ctor.setAccessible(true);
                return ctor.newInstance();
            }
        } catch (Throwable t) {
            PLog.w(TAG, "直接构造 QzoneFriendFeedProFragment 失败: " + t.getMessage());
        }
        return null;
    }

    private static void removeSingleFragment(Object fm, Object fragment, ClassLoader cl) {
        try {
            Class<?> fragmentCls = loadHostClass(CLS_ANDROIDX_FRAGMENT, cl);
            if (fragmentCls == null) {
                return;
            }
            Object tx = invokeNoArgMethod(fm, "beginTransaction");
            if (tx == null) {
                return;
            }
            Method removeMethod = findMethodRecursive(tx.getClass(), "remove", fragmentCls);
            Method commitMethod = findMethodRecursive(tx.getClass(), "commitNowAllowingStateLoss");
            if (removeMethod != null && commitMethod != null) {
                removeMethod.invoke(tx, fragment);
                commitMethod.invoke(tx);
            }
        } catch (Throwable t) {
            PLog.d(TAG, "移除旧 Fragment 异常: " + t.getMessage());
        }
    }

    private static boolean dispatchSimpleEvent(ClassLoader cl, String eventClassName) {
        try {
            Class<?> busCls = loadHostClass(CLS_SIMPLE_EVENT_BUS, cl);
            Class<?> baseEventCls = loadHostClass(CLS_SIMPLE_BASE_EVENT, cl);
            Class<?> eventCls = loadHostClass(eventClassName, cl);
            if (busCls == null || baseEventCls == null || eventCls == null) {
                return false;
            }
            Constructor<?> ctor = eventCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object event = ctor.newInstance();

            Method getInstance = busCls.getMethod("getInstance");
            Object bus = getInstance.invoke(null);
            if (bus == null) {
                return false;
            }
            Method dispatch = busCls.getMethod("dispatchEvent", baseEventCls);
            dispatch.invoke(bus, event);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static View findBlockContainerView(View root) {
        if (root == null) {
            return null;
        }
        String simpleName = root.getClass().getSimpleName();
        if (simpleName.contains("BlockContainer")) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                View found = findBlockContainerView(vg.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void triggerHotRefresh(final boolean enabled, final boolean showToast) {
        AppContext.runOnUIThread(new Runnable() {
            @Override
            public void run() {
                Object frameFragment = (sFrameFragmentRef != null) ? sFrameFragmentRef.get() : null;
                if (frameFragment == null) {
                    PLog.i(TAG, "FrameFragment 尚未挂载，等待重启 QQ 后生效");
                    if (showToast) {
                        showHintToast("已保存设置，重启 QQ 后生效");
                    }
                    return;
                }

                try {
                    ClassLoader cl = frameFragment.getClass().getClassLoader();
                    Class<?> tabCtrlCls = loadHostClass(CLS_TAB_FRAME_CONTROLLER, cl);
                    Class<?> frameFragCls = loadHostClass(CLS_FRAME_FRAGMENT, cl);
                    if (tabCtrlCls == null || frameFragCls == null) {
                        if (showToast) {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                        return;
                    }

                    Object tabController = QRoute.api(tabCtrlCls.asSubclass(QRouteApi.class));
                    if (tabController == null) {
                        if (showToast) {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                        return;
                    }

                    Method setFrames = tabCtrlCls.getMethod("setFrames", frameFragCls, boolean.class, int.class);
                    setFrames.invoke(tabController, frameFragment, Boolean.FALSE, Integer.valueOf(3));
                    notifyQzoneLebaStyleChange(cl, enabled ? 2 : 1);

                    PLog.i(TAG, "底栏热切换完成: enabled=" + enabled + ", showingQzoneFrame=" + sShowingQzoneFrame);
                    if (!showToast) {
                        return;
                    }

                    if (enabled) {
                        if (sShowingQzoneFrame) {
                            showHintToast("已切换为动态页直达空间");
                        } else {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                    } else {
                        if (!sShowingQzoneFrame) {
                            showHintToast("已恢复原生动态页");
                        } else if (invokeOriginalIsNowElderMode()) {
                            showHintToast("已关闭模块，当前关怀模式仍保持空间直达");
                        } else {
                            showHintToast("已保存设置，重启 QQ 后生效");
                        }
                    }
                } catch (Throwable t) {
                    PLog.w(TAG, "热切换动态页模式异常，降级为重启生效: " + t.getMessage());
                    if (showToast) {
                        showHintToast("已保存设置，重启 QQ 后生效");
                    }
                }
            }
        });
    }

    private static void notifyQzoneLebaStyleChange(ClassLoader cl, int styleType) {
        try {
            Class<?> pageApiCls = loadHostClass(CLS_QZONE_PAGE_API, cl);
            if (pageApiCls == null) {
                return;
            }
            Object pageApi = QRoute.api(pageApiCls.asSubclass(QRouteApi.class));
            if (pageApi == null) {
                return;
            }
            Method onStyleChange = pageApiCls.getMethod("onLebaStyleChange", int.class);
            onStyleChange.invoke(pageApi, Integer.valueOf(styleType));
        } catch (Throwable t) {
            PLog.d(TAG, "通知空间样式变更跳过: " + t.getMessage());
        }
    }

    private static boolean invokeOriginalIsNowElderMode() {
        if (!sElderModeLookedUp) {
            sElderModeLookedUp = true;
            try {
                Class<?> cls = loadHostClass(CLS_SIMPLE_UI_UTIL, null);
                if (cls != null) {
                    Method m = cls.getMethod("isNowElderMode");
                    m.setAccessible(true);
                    sElderModeMethod = m;
                }
            } catch (Throwable t) {
                PLog.w(TAG, "解析 SimpleUIUtil.isNowElderMode 失败: " + t.getMessage());
            }
        }

        Method m = sElderModeMethod;
        if (m == null) {
            return false;
        }
        try {
            Object res = m.invoke(null);
            return (res instanceof Boolean) && ((Boolean) res).booleanValue();
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object getFieldRecursive(Object obj, String fieldName) {
        if (obj == null) {
            return null;
        }
        for (Class<?> cur = obj.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static void setFieldRecursive(Object obj, String fieldName, Object value) {
        if (obj == null) {
            return;
        }
        for (Class<?> cur = obj.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.set(obj, value);
                return;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return;
            }
        }
    }

    private static void setStaticBooleanIfExists(Class<?> cls, String fieldName, boolean value) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                    f.setAccessible(true);
                    f.setBoolean(null, value);
                    return;
                }
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return;
            }
        }
    }

    private static Object invokeNoArgMethod(Object obj, String methodName) {
        if (obj == null) {
            return null;
        }
        Method m = findMethodRecursive(obj.getClass(), methodName);
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(obj);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method findMethodRecursive(Class<?> cls, String methodName, Class<?>... paramTypes) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(methodName, paramTypes);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Class<?> loadHostClass(String className, ClassLoader preferredLoader) {
        if (preferredLoader != null) {
            try {
                return Class.forName(className, false, preferredLoader);
            } catch (Throwable ignored) {}
        }
        try {
            Context ctx = AppContext.get();
            if (ctx != null && ctx.getClassLoader() != null) {
                return Class.forName(className, false, ctx.getClassLoader());
            }
        } catch (Throwable ignored) {}
        try {
            return Class.forName(className);
        } catch (Throwable ignored) {}
        return null;
    }

    private static void showHintToast(String text) {
        Activity act = AppContext.getCurrentActivity();
        Context ctx = (act != null && !act.isFinishing() && !act.isDestroyed()) ? act : AppContext.get();
        if (ctx != null) {
            ToastHelper.show(ctx, text);
        }
    }
}