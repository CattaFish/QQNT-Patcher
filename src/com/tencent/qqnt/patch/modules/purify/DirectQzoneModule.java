package com.tencent.qqnt.patch.modules.purify;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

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
    private static final String CLS_FRAME_FRAGMENT = "com.tencent.mobileqq.app.FrameFragment";
    private static final String CLS_TAB_FRAME_CONTROLLER = "com.tencent.mobileqq.activity.home.ITabFrameController";
    private static final String CLS_QZONE_PAGE_API = "com.tencent.qzonehub.api.IQZonePageApi";
    private static final String CLS_QZONE_API_PROXY = "cooperation.qzone.api.QZoneApiProxy";
    private static final String CLS_QZONE_FRAGMENT_IMPL = "cooperation.qzone.api.QzoneFragmentImpl";
    private static final String CLS_QZONE_LOGIN_DATA = "com.qzone.common.account.LoginData";
    private static final String CLS_APP_RUNTIME = "mqq.app.AppRuntime";
    private static final String CLS_ANDROIDX_FRAGMENT = "androidx.fragment.app.Fragment";
    private static final String CLS_FEED_PRO_FRIEND_FRAGMENT = "com.qzone.reborn.feedpro.fragment.QzoneFriendFeedProFragment";
    private static final String CLS_FEED_PRO_BASE_FRAGMENT = "com.qzone.reborn.feedpro.fragment.QzoneBaseFeedProFragment";
    private static final String CLS_FEED_PRO_TITLE_BTN = "com.qzone.reborn.feedpro.widget.title.QzoneFeedProTitleBtnV2";
    private static final String CLS_SIMPLE_EVENT_BUS = "com.tencent.biz.richframework.eventbus.SimpleEventBus";
    private static final String CLS_SIMPLE_BASE_EVENT = "com.tencent.biz.richframework.eventbus.SimpleBaseEvent";
    private static final String CLS_FEED_PRO_REFRESH_EVENT = "com.qzone.reborn.feedpro.event.QzoneFeedProRefreshEvent";
    private static final String CLS_FEEDX_REFRESH_EVENT = "com.qzone.reborn.event.QZoneFeedxRefreshEvent";

    private static final Set<Object> sEmbeddedFeedProFragments =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));

    private static volatile WeakReference<Object> sFrameFragmentRef = null;
    private static volatile boolean sShowingQzoneFrame = false;

    private static volatile boolean sElderModeLookedUp = false;
    private static volatile Method sElderModeMethod = null;

    private static volatile boolean sFeedProFlagFieldLookedUp = false;
    private static volatile Field sFeedProFlagField = null;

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
    public void setEnabled(boolean enabled) {
        IPatchModule.super.setEnabled(enabled);
        triggerHotRefresh(enabled, true);
    }

    @Override
    public void onConfigReload() {
        triggerHotRefresh(isEnabled(), false);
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
     * 在 QzoneFrame->initQzoneFrameFragment 中尝试挂载新版 QzoneFriendFeedProFragment。
     * 返回 true 表示挂载成功并跳过原 FeedX 分支；失败时自动清理并返回 false，安全降级回原逻辑。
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

            // 必须在 commitNowAllowingStateLoss 之前登记，确保初始化期间 TitlePart 和 ViewCreated 均识别为内嵌态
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
     * 仅对内嵌 FeedPro 实例隐藏顶部标题栏左上角返回按钮。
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
            if (btnCls == null) {
                return;
            }

            for (Class<?> cur = titleViewObj.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (btnCls.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object btnObj = f.get(titleViewObj);
                        if (btnObj instanceof View) {
                            View btn = (View) btnObj;
                            btn.setVisibility(View.GONE);
                            btn.setOnClickListener(null);
                            return;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "隐藏内嵌 FeedPro 返回键异常: " + t.getMessage());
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

    /**
     * 兜底拦截 LebaUIStyleSettingApiImpl->openStyleSetting，路由至真正的 QQ 空间设置页。
     */
    public static boolean handleOpenStyleSetting(Object activityObj, String routeClassName, String routeMethodName) {
        if (!isModuleActive() || !(activityObj instanceof Context)) {
            return false;
        }
        if (routeClassName == null || routeClassName.isEmpty()
                || routeMethodName == null || routeMethodName.isEmpty()) {
            return false;
        }

        Context context = (Context) activityObj;
        ClassLoader cl = context.getClassLoader();
        long uin = resolveCurrentUin(cl);
        if (uin <= 0L) {
            PLog.w(TAG, "未获取到当前账号 UIN，跳过空间设置重定向");
            return false;
        }

        try {
            Class<?> routeCls = loadHostClass(routeClassName, cl);
            if (routeCls == null) {
                return false;
            }

            Constructor<?> ctor = routeCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object router = ctor.newInstance();

            Method method = routeCls.getMethod(routeMethodName, Context.class, long.class);
            method.setAccessible(true);
            method.invoke(router, context, Long.valueOf(uin));
            PLog.i(TAG, "已将设置入口路由至 QQ 空间设置");
            return true;
        } catch (Throwable t) {
            PLog.w(TAG, "跳转 QQ 空间设置失败: " + t.getMessage());
            return false;
        }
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

    private static long resolveCurrentUin(ClassLoader cl) {
        try {
            String uinStr = AppContext.getCurrentUin();
            if (uinStr != null) {
                String trimmed = uinStr.trim();
                if (!trimmed.isEmpty()) {
                    long parsed = Long.parseLong(trimmed);
                    if (parsed > 0L) {
                        return parsed;
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> loginDataCls = loadHostClass(CLS_QZONE_LOGIN_DATA, cl);
            if (loginDataCls != null) {
                Method getInstance = loginDataCls.getMethod("getInstance");
                Object loginData = getInstance.invoke(null);
                if (loginData != null) {
                    Method getUin = loginDataCls.getMethod("getUin");
                    Object val = getUin.invoke(loginData);
                    if (val instanceof Long) {
                        long parsed = ((Long) val).longValue();
                        if (parsed > 0L) {
                            return parsed;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            PLog.w(TAG, "通过 LoginData 获取 UIN 失败: " + t.getMessage());
        }
        return 0L;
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