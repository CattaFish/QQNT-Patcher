package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.widget.SystemBarsHelper;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 同宿主 Activity 原位 Fragment 路由器：
 * - 直接从当前活跃 Fragment 的父视图动态解析真实容器 ID，免疫跨版本 resources.arsc 漂移
 * - 直接写入 BaseLoginFragment 唯一非静态 int 字段记录 fragmentType，免疫方法混淆改名
 */
public final class LoginInPlaceRouter {

    private static final String TAG = "LoginInPlace";
    private static final int FALLBACK_CONTAINER_LOGIN = 0x7f0a2909;
    private static final int FALLBACK_CONTAINER_PUBLIC = 0x7f0a2471;
    private static final int MAX_STACK_DEPTH = 16;

    private static final String LOGIN_ACTIVITY_CLS = "com.tencent.mobileqq.activity.LoginActivity";
    private static final String LOGIN_PUBLIC_CLS = "com.tencent.mobileqq.activity.LoginPublicFragmentActivity";
    private static final String BASE_LOGIN_FRAG_CLS = "com.tencent.mobileqq.login.fragment.BaseLoginFragment";
    private static final String QPUBLIC_BASE_FRAG_CLS = "com.tencent.mobileqq.fragment.QPublicBaseFragment";

    private static final String ANDROIDX_FRAG_CLS = "androidx.fragment.app.Fragment";
    private static final String ANDROIDX_FM_CLS = "androidx.fragment.app.FragmentManager";
    private static final String ANDROIDX_FT_CLS = "androidx.fragment.app.FragmentTransaction";

    private static final String FRAG_GUIDE = "com.tencent.mobileqq.login.fragment.LoginRegisterGuideFragment";
    private static final String FRAG_GATEWAY = "com.tencent.mobileqq.login.fragment.GatewayLoginFragment";
    private static final String FRAG_PHONE = "com.tencent.mobileqq.login.fragment.PhoneNumLoginFragment";
    private static final String FRAG_ACCOUNT = "com.tencent.mobileqq.login.fragment.AccountLoginFragment";
    private static final String FRAG_RELOGIN = "com.tencent.mobileqq.login.relogin.fragment.ReLoginFragment";
    

    private static final class StackFrame {
        final Intent intent;
        final String fragmentClassName;
        final int fragmentType;
        final int containerId;

        StackFrame(Intent intent, String fragmentClassName, int fragmentType, int containerId) {
            this.intent = intent;
            this.fragmentClassName = fragmentClassName;
            this.fragmentType = fragmentType;
            this.containerId = containerId;
        }
    }

    private static final Map<Activity, List<StackFrame>> sStacks = new WeakHashMap<>();
    private static SystemBarsHelper.Snapshot sInheritedSysBars;
    private static boolean sHasInheritedSysBars = false;

    private LoginInPlaceRouter() {}

    public static boolean tryHandleInPlaceJump(Activity activity, int targetType, Bundle mergedBundle, boolean forceLoginActivity) {
        if (!CustomUiModule.isLoginUiActive() || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }

        String targetClsName = resolveClassNameForType(targetType);
        if (targetClsName == null) {
            return false;
        }

        String hostName = activity.getClass().getName();
        boolean isLoginAct = LOGIN_ACTIVITY_CLS.equals(hostName);
        boolean isPublicAct = LOGIN_PUBLIC_CLS.equals(hostName);
        if (!isLoginAct && !isPublicAct) {
            return false;
        }
        if (forceLoginActivity && isPublicAct) {
            return false;
        }

        LoginTransitionManager.ActiveSnapshot srcInfo = LoginTransitionManager.captureActiveLoginShell(activity);
        if (srcInfo == null || !isLoginFragmentClass(srcInfo.fragmentClassName)) {
            return false;
        }

        int containerId = resolveDynamicContainerId(srcInfo.shell, isLoginAct);
        if (containerId <= 0) {
            return false;
        }

        Intent curIntent = activity.getIntent();
        Intent savedOldIntent = (curIntent != null) ? new Intent(curIntent) : new Intent();
        int curType = resolveTypeForClassName(srcInfo.fragmentClassName);

        Intent newIntent = (curIntent != null) ? new Intent(curIntent) : new Intent();
        Bundle newExtras = (mergedBundle != null) ? new Bundle(mergedBundle) : new Bundle();
        newExtras.putInt("loginFragmentType", targetType);
        newIntent.replaceExtras(newExtras);
        if (isPublicAct) {
            newIntent.putExtra("public_fragment_class", targetClsName);
        }

        LoginTransitionManager.postForwardSnapshot(srcInfo.snapshot);
        pushStackFrame(activity, new StackFrame(savedOldIntent, srcInfo.fragmentClassName, curType, containerId));

        if (!performSwap(activity, isLoginAct, containerId, srcInfo.shell, newIntent, targetClsName, targetType)) {
            popLastFrameSilent(activity);
            LoginTransitionManager.clearPendingForwardSnapshot();
            return false;
        }
        return true;
    }

    public static boolean tryPopBack(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        if (LoginTransitionManager.isStackClearingActive()) {
            return false;
        }
        synchronized (LoginInPlaceRouter.class) {
            List<StackFrame> stack = sStacks.get(activity);
            if (stack == null || stack.isEmpty()) return false;
        }

        String hostName = activity.getClass().getName();
        boolean isLoginAct = LOGIN_ACTIVITY_CLS.equals(hostName);
        boolean isPublicAct = LOGIN_PUBLIC_CLS.equals(hostName);
        if (!isLoginAct && !isPublicAct) {
            return false;
        }

        LoginTransitionManager.ActiveSnapshot curInfo = LoginTransitionManager.captureActiveLoginShell(activity);
        if (curInfo != null) {
            LoginTransitionManager.postForwardSnapshot(curInfo.snapshot);
        }

        StackFrame prev;
        synchronized (LoginInPlaceRouter.class) {
            List<StackFrame> stack = sStacks.get(activity);
            if (stack == null || stack.isEmpty()) return false;
            prev = stack.remove(stack.size() - 1);
            if (stack.isEmpty()) {
                sStacks.remove(activity);
            }
        }

        int containerId = (curInfo != null)
                ? resolveDynamicContainerId(curInfo.shell, isLoginAct)
                : prev.containerId;

        if (!performSwap(activity, isLoginAct, containerId,
                curInfo != null ? curInfo.shell : null,
                prev.intent, prev.fragmentClassName, prev.fragmentType)) {
            LoginTransitionManager.clearPendingForwardSnapshot();
            return false;
        }
        return true;
    }

    public static synchronized boolean hasInPlaceBackStack(Activity activity) {
        if (activity == null) return false;
        List<StackFrame> stack = sStacks.get(activity);
        return stack != null && !stack.isEmpty();
    }

    public static synchronized void clearForActivity(Activity activity) {
        if (activity != null) {
            sStacks.remove(activity);
        }
    }

    public static synchronized void clearAll() {
        sStacks.clear();
        sInheritedSysBars = null;
        sHasInheritedSysBars = false;
    }

    static synchronized boolean hasInheritedSysBars() {
        return sHasInheritedSysBars;
    }

    static synchronized SystemBarsHelper.Snapshot consumeInheritedSysBars() {
        SystemBarsHelper.Snapshot snap = sInheritedSysBars;
        sInheritedSysBars = null;
        sHasInheritedSysBars = false;
        return snap;
    }

    private static int resolveDynamicContainerId(LoginShellBase shell, boolean isLoginAct) {
        if (shell != null && shell.mRootView != null && shell.mRootView.getParent() instanceof View) {
            int id = ((View) shell.mRootView.getParent()).getId();
            if (id > 0 && id != View.NO_ID) {
                return id;
            }
        }
        return isLoginAct ? FALLBACK_CONTAINER_LOGIN : FALLBACK_CONTAINER_PUBLIC;
    }

    private static boolean performSwap(
            Activity activity,
            boolean isLoginAct,
            int containerId,
            LoginShellBase oldShell,
            Intent targetIntent,
            String targetFragClassName,
            int targetType
    ) {
        SystemBarsHelper.Snapshot preservedSysBars = null;
        try {
            ClassLoader cl = activity.getClassLoader();
            Class<?> androidXFragClz = Class.forName(ANDROIDX_FRAG_CLS, false, cl);
            Class<?> fmClz = Class.forName(ANDROIDX_FM_CLS, false, cl);
            Class<?> ftClz = Class.forName(ANDROIDX_FT_CLS, false, cl);

            Class<?> fragClz = Class.forName(targetFragClassName, false, cl);
            Object newFrag = fragClz.getDeclaredConstructor().newInstance();
            if (!androidXFragClz.isInstance(newFrag)) {
                return false;
            }

            Bundle args = (targetIntent != null && targetIntent.getExtras() != null)
                    ? new Bundle(targetIntent.getExtras()) : new Bundle();
            args.putInt("loginFragmentType", targetType);
            androidXFragClz.getMethod("setArguments", Bundle.class).invoke(newFrag, args);
            applyBaseLoginFragmentType(newFrag, targetType);

            Method getFmM = activity.getClass().getMethod("getSupportFragmentManager");
            Object fm = getFmM.invoke(activity);
            if (fm == null) {
                return false;
            }
            try {
                Method isSavedM = fmClz.getMethod("isStateSaved");
                if (Boolean.TRUE.equals(isSavedM.invoke(fm))) {
                    return false;
                }
            } catch (Throwable ignored) {}

            if (oldShell != null) {
                preservedSysBars = oldShell.consumeSysBarsSnapshotForInPlace();
                synchronized (LoginInPlaceRouter.class) {
                    sInheritedSysBars = preservedSysBars;
                    sHasInheritedSysBars = true;
                }
            }

            if (targetIntent != null) {
                activity.setIntent(targetIntent);
            }

            updateHostFragmentField(activity, newFrag, isLoginAct ? BASE_LOGIN_FRAG_CLS : QPUBLIC_BASE_FRAG_CLS);

            Object ft = fmClz.getMethod("beginTransaction").invoke(fm);
            ftClz.getMethod("replace", int.class, androidXFragClz).invoke(ft, containerId, newFrag);

            try {
                ftClz.getMethod("commitNowAllowingStateLoss").invoke(ft);
            } catch (NoSuchMethodException e) {
                ftClz.getMethod("commitAllowingStateLoss").invoke(ft);
                fmClz.getMethod("executePendingTransactions").invoke(fm);
            }
            return true;
        } catch (Throwable t) {
            PLog.e(TAG, "原位替换登录页异常，回退原生跳转: " + t.getMessage(), t);
            if (oldShell != null && preservedSysBars != null) {
                oldShell.restoreSysBarsSnapshotForInPlace(preservedSysBars);
            }
            synchronized (LoginInPlaceRouter.class) {
                sInheritedSysBars = null;
                sHasInheritedSysBars = false;
            }
            return false;
        }
    }

    private static void applyBaseLoginFragmentType(Object frag, int type) {
        for (Class<?> cur = frag.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            if (BASE_LOGIN_FRAG_CLS.equals(cur.getName())) {
                for (Field f : cur.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && f.getType() == int.class) {
                        try {
                            f.setAccessible(true);
                            f.setInt(frag, type);
                            return;
                        } catch (Throwable ignored) {}
                    }
                }
                break;
            }
        }
    }

    private static void updateHostFragmentField(Activity activity, Object newFrag, String expectedFieldType) {
        for (Class<?> cur = activity.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (expectedFieldType.equals(f.getType().getName())) {
                    try {
                        f.setAccessible(true);
                        f.set(activity, newFrag);
                        return;
                    } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static synchronized void pushStackFrame(Activity activity, StackFrame frame) {
        List<StackFrame> stack = sStacks.get(activity);
        if (stack == null) {
            stack = new ArrayList<>();
            sStacks.put(activity, stack);
        }
        if (stack.size() >= MAX_STACK_DEPTH) {
            stack.remove(1);
        }
        stack.add(frame);
    }

    private static synchronized void popLastFrameSilent(Activity activity) {
        List<StackFrame> stack = sStacks.get(activity);
        if (stack != null && !stack.isEmpty()) {
            stack.remove(stack.size() - 1);
            if (stack.isEmpty()) sStacks.remove(activity);
        }
    }

    private static String resolveClassNameForType(int type) {
        if (type == 1) return FRAG_GUIDE;
        if (type == 3) return FRAG_GATEWAY;
        if (type == 4) return FRAG_PHONE;
        if (type == 5) return FRAG_ACCOUNT;
        if (type == 6) return FRAG_RELOGIN;
        return null;
    }

    private static int resolveTypeForClassName(String clsName) {
        if (FRAG_GUIDE.equals(clsName)) return 1;
        if (FRAG_GATEWAY.equals(clsName)) return 3;
        if (FRAG_PHONE.equals(clsName)) return 4;
        if (FRAG_ACCOUNT.equals(clsName)) return 5;
        if (FRAG_RELOGIN.equals(clsName)) return 6;
        return 0;
    }

    private static boolean isLoginFragmentClass(String clsName) {
        return FRAG_GUIDE.equals(clsName)
                || FRAG_ACCOUNT.equals(clsName)
                || FRAG_PHONE.equals(clsName)
                || FRAG_GATEWAY.equals(clsName)
                || FRAG_RELOGIN.equals(clsName);
    }
}