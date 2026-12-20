package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.ui.SettingDialogBuilder;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.ToastHelper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dalvik.system.DexFile;

/**
 * 登录/注册界面预览调试入口（无需退出当前账号或走真实注册流程即可直达各页面核对 UI）。
 */
public final class LoginRegisterPreviewHelper {

    private static final String TAG = "LoginPreview";

    private static final String ACT_LOGIN_PUBLIC = "com.tencent.mobileqq.activity.LoginPublicFragmentActivity";
    private static final String ACT_QPUBLIC = "com.tencent.mobileqq.activity.QPublicFragmentActivity";
    private static final String ACT_REG_UP_SMS = "com.tencent.mobileqq.activity.RegisterSendUpSms";

    private static final String FRAG_GUIDE = "com.tencent.mobileqq.login.fragment.LoginRegisterGuideFragment";
    private static final String FRAG_ACCOUNT = "com.tencent.mobileqq.login.fragment.AccountLoginFragment";
    private static final String FRAG_PHONE = "com.tencent.mobileqq.login.fragment.PhoneNumLoginFragment";
    private static final String FRAG_REG_PHONE = "com.tencent.mobileqq.register.fragment.RegisterPhoneNumFragment";
    private static final String FRAG_SMS_FIRST = "com.tencent.mobileqq.loginregister.sms.fragment.SmsVerifyFirstPageFragment";
    private static final String FRAG_SMS_SECOND = "com.tencent.mobileqq.loginregister.sms.fragment.SmsVerifySecondPageFragment";
    private static final String FRAG_REG_NICK_PWD = "com.tencent.mobileqq.register.fragment.RegisterNickAndPwdFragment";
    private static final String FRAG_REG_FAILED = "com.tencent.mobileqq.register.fragment.RegisterFailedFragment";

    private static final String WIDGET_PKG_PREFIX = "com.tencent.mobileqq.widget.";

    private static volatile Class<?> sSelectAccDialogCls;

    private LoginRegisterPreviewHelper() {}

    public static void showPreviewChooser(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        List<SettingDialogBuilder.OptionCard> cards = new ArrayList<>();
        cards.add(new SettingDialogBuilder.OptionCard("1. 导流欢迎页", "LoginRegisterGuideFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("2. 账密登录页", "AccountLoginFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("3. 手机号登录页", "PhoneNumLoginFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("4. 手机号注册页", "RegisterPhoneNumFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("5. 短信确认前置页", "SmsVerifyFirstPageFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("6. 短信验证码输入页", "SmsVerifySecondPageFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("7. 上行短信发送页", "RegisterSendUpSms Activity"));
        cards.add(new SettingDialogBuilder.OptionCard("8. 设头像/昵称/密码页", "RegisterNickAndPwdFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("9. 注册失败页", "RegisterFailedFragment"));
        cards.add(new SettingDialogBuilder.OptionCard("10. 多账号选择弹窗", "widget/动态定位 短信/一键登录多号"));
        cards.add(new SettingDialogBuilder.OptionCard("11. 全局确认弹窗", "QQCustomDialog 双按钮模式"));
        cards.add(new SettingDialogBuilder.OptionCard("12. 全局列表弹窗", "QQCustomDialog setItems 列表模式"));

        final int[] selected = new int[]{ 0 };
        String statusText = CustomUiModule.isLoginUiActive()
                ? "当前登录新样式: 已开启"
                : "当前登录新样式: 未开启 (将预览原生页面)";

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "登录与注册页面预览")
                .setSubTitle(statusText);
        dlg.addRadioCards(cards, 0, idx -> selected[0] = idx);
        dlg.setNegativeButton("关闭", null);
        dlg.setPositiveButton("打开页面", d -> {
            d.dismiss();
            launchPageByIndex(activity, selected[0]);
        });
        dlg.show();
    }

    private static void launchPageByIndex(Activity activity, int index) {
        try {
            switch (index) {
                case 0: {
                    Intent i = new Intent();
                    i.putExtra("loginFragmentType", 1);
                    launchLoginPublicFragment(activity, i, FRAG_GUIDE);
                    break;
                }
                case 1: {
                    Intent i = new Intent();
                    i.putExtra("loginFragmentType", 5);
                    launchLoginPublicFragment(activity, i, FRAG_ACCOUNT);
                    break;
                }
                case 2: {
                    Intent i = new Intent();
                    i.putExtra("loginFragmentType", 4);
                    launchLoginPublicFragment(activity, i, FRAG_PHONE);
                    break;
                }
                case 3: {
                    Intent i = new Intent();
                    launchLoginPublicFragment(activity, i, FRAG_REG_PHONE);
                    break;
                }
                case 4: {
                    Intent i = new Intent();
                    i.putExtra("phonenum", "13800138000");
                    i.putExtra("key", "86");
                    i.putExtra("key_sms_verify_function_code", 3);
                    launchLoginPublicFragment(activity, i, FRAG_SMS_FIRST);
                    break;
                }
                case 5: {
                    // 预写入 60s 倒计时时间戳，确保离线预览时不触发 W.b() 发真实短信请求
                    seedSmsCountdown(activity, 5, "86", "13800138000");
                    Intent i = new Intent();
                    i.putExtra("phonenum", "13800138000");
                    i.putExtra("key", "86");
                    i.putExtra("key_sms_verify_function_code", 5);
                    launchLoginPublicFragment(activity, i, FRAG_SMS_SECOND);
                    break;
                }
                case 6: {
                    ClassLoader cl = activity.getClassLoader();
                    Class<?> upActClz = Class.forName(ACT_REG_UP_SMS, false, cl);
                    Intent i = new Intent(activity, upActClz);
                    i.putExtra("phonenum", "13800138000");
                    i.putExtra("key", "86");
                    i.putExtra("key_register_prompt_upsms", "ZZZ952700");
                    i.putExtra("key_register_prompt_upsms_port", "1069070069");
                    i.putExtra("key_register_prompt_phone", "138******00");
                    i.putExtra("key_register_tips", "请使用本机手机号发送上方短信完成安全验证");
                    activity.startActivity(i);
                    break;
                }
                case 7: {
                    Intent i = new Intent();
                    i.putExtra("key_register_smscode", "000000");
                    i.putExtra("key_nt_login_context", new byte[]{ 1, 2, 3 });
                    launchLoginPublicFragment(activity, i, FRAG_REG_NICK_PWD);
                    break;
                }
                case 8: {
                    Intent i = new Intent();
                    i.putExtra("error_msg", "页面预览提示：当前手机号操作频繁，请稍后再试。");
                    launchLoginPublicFragment(activity, i, FRAG_REG_FAILED);
                    break;
                }
                case 9:
                    launchSelectAccountDialogPreview(activity);
                    break;
                case 10:
                    launchCustomDialogPreview(activity, false);
                    break;
                case 11:
                    launchCustomDialogPreview(activity, true);
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            PLog.e(TAG, "打开预览页失败", t);
            ToastHelper.show(activity, "打开预览页失败: " + t.getMessage());
        }
    }

    private static void seedSmsCountdown(Activity activity, int functionCode, String countryCode, String phoneNum) {
        try {
            ClassLoader cl = activity.getClassLoader();
            Class<?> compClz = Class.forName("com.tencent.mobileqq.loginregister.sms.SmsVerifyComponent", false, cl);
            Method m = compClz.getMethod("c", int.class, String.class, String.class, long.class);
            m.invoke(null, functionCode, countryCode, phoneNum, System.currentTimeMillis());
        } catch (Throwable t) {
            PLog.w(TAG, "预置短信倒计时状态失败: " + t.getMessage());
        }
    }

    private static void launchLoginPublicFragment(Activity activity, Intent intent, String fragClassName) throws Exception {
        ClassLoader cl = activity.getClassLoader();
        Class<?> actClz = Class.forName(ACT_LOGIN_PUBLIC, false, cl);
        Class<?> fragClz = Class.forName(fragClassName, false, cl);

        if (intent.getExtras() == null) {
            intent.putExtras(new Bundle());
        }

        // 优先走 LoginPublicFragmentActivity 伴生入口
        for (Field f : actClz.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType().getName().equals(ACT_LOGIN_PUBLIC + "$a")) {
                try {
                    f.setAccessible(true);
                    Object companion = f.get(null);
                    if (companion != null) {
                        Method m = companion.getClass().getMethod("a",
                                Context.class, Intent.class, Class.class);
                        m.invoke(companion, activity, intent, fragClz);
                        return;
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 次级回退 QPublicFragmentActivity$b.a(Context, Intent, Class, Class)
        try {
            Class<?> qPubHelper = Class.forName(ACT_QPUBLIC + "$b", false, cl);
            Method m = qPubHelper.getMethod("a",
                    Context.class, Intent.class, Class.class, Class.class);
            m.invoke(null, activity, intent, actClz, fragClz);
            return;
        } catch (Throwable ignored) {}

        intent.setClass(activity, actClz);
        intent.putExtra("public_fragment_class", fragClassName);
        activity.startActivity(intent);
    }

    private static void launchSelectAccountDialogPreview(Activity activity) throws Exception {
        ClassLoader cl = activity.getClassLoader();
        Class<?> accClz = Class.forName("com.tencent.mobileqq.bean.AccountInfo", false, cl);
        Constructor<?> accCtor = accClz.getConstructor(
                String.class, String.class, byte[].class, String.class, String.class, byte[].class);

        List<Object> mockAccounts = new ArrayList<>();
        mockAccounts.add(accCtor.newInstance("星河旅人", "10****88", new byte[]{1}, "", "100088", new byte[]{1}));
        mockAccounts.add(accCtor.newInstance("云端清风", "28****61", new byte[]{1}, "", "280061", new byte[]{1}));
        mockAccounts.add(accCtor.newInstance("夜航船长", "52****09", new byte[]{1}, "", "520009", new byte[]{1}));

        Map<String, Object> params = new HashMap<>();
        params.put("key_dialog_title", "选择要登录的账号");
        params.put("key_dialog_msg", "该手机号已绑定以下 QQ 账号");
        params.put("key_unbind_account_list", mockAccounts);
        params.put("key_unbind_account_tip", "查看手机号解绑说明");
        params.put("key_unbind_account_show_login_btn", Boolean.TRUE);
        params.put("key_unbind_account_tip_view_on_click_listener",
                (View.OnClickListener) v -> ToastHelper.show(activity, "预览模式：解绑说明"));

        Class<?> dlgClz = discoverSelectAccountDialogClass(cl);
        if (dlgClz == null) {
            throw new ClassNotFoundException("未动态定位到多账号选择弹窗类");
        }
        Constructor<?> dlgCtor = findSelectAccountCtor(dlgClz);
        if (dlgCtor == null) {
            throw new NoSuchMethodException("未找到多账号选择弹窗构造器: " + dlgClz.getName());
        }
        Class<?> listenerClz = dlgCtor.getParameterTypes()[2];

        final Dialog[] holder = new Dialog[1];
        Object listener = Proxy.newProxyInstance(cl, new Class<?>[]{listenerClz}, (p, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                String mn = method.getName();
                if ("hashCode".equals(mn)) return System.identityHashCode(p);
                if ("equals".equals(mn)) return args != null && args.length == 1 && p == args[0];
                if ("toString".equals(mn)) return "ZzzSelectAccListenerProxy";
                return null;
            }
            ToastHelper.show(activity, "预览模式：已选择账号");
            if (holder[0] != null && holder[0].isShowing()) holder[0].dismiss();
            return null;
        });

        Dialog dialog = (Dialog) dlgCtor.newInstance(activity, params, listener);
        holder[0] = dialog;
        dialog.show();
    }

    private static Class<?> discoverSelectAccountDialogClass(ClassLoader cl) {
        Class<?> cached = sSelectAccDialogCls;
        if (cached != null) return cached;
        if (cl == null) return null;

        Object pathList = getFieldUpHierarchy(cl, "pathList");
        Object dexElementsObj = (pathList != null) ? getFieldUpHierarchy(pathList, "dexElements") : null;
        if (!(dexElementsObj instanceof Object[])) return null;

        for (Object elem : (Object[]) dexElementsObj) {
            if (elem == null) continue;
            Object dexFileObj = getFieldUpHierarchy(elem, "dexFile");
            if (!(dexFileObj instanceof DexFile)) continue;
            Enumeration<String> entries;
            try {
                entries = ((DexFile) dexFileObj).entries();
            } catch (Throwable ignored) {
                continue;
            }
            while (entries != null && entries.hasMoreElements()) {
                String name = entries.nextElement();
                if (name == null || !name.startsWith(WIDGET_PKG_PREFIX) || name.indexOf('$') >= 0) continue;
                String simple = name.substring(WIDGET_PKG_PREFIX.length());
                if (simple.indexOf('.') >= 0) continue;
                if (simple.length() > 3 && !simple.toLowerCase(Locale.ROOT).contains("selectaccount")) continue;

                try {
                    Class<?> cls = Class.forName(name, false, cl);
                    if (isSelectAccountDialogClass(cls)) {
                        sSelectAccDialogCls = cls;
                        return cls;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static boolean isSelectAccountDialogClass(Class<?> cls) {
        if (cls == null || !Dialog.class.isAssignableFrom(cls)) return false;
        if (findSelectAccountCtor(cls) == null) return false;

        boolean hasRv = false;
        boolean hasBounce = false;
        boolean hasFloating = false;
        int textCount = 0;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            String tn = f.getType().getName();
            if (tn.endsWith("RecyclerView")) hasRv = true;
            else if (tn.endsWith("BounceScrollView")) hasBounce = true;
            else if (tn.endsWith("QUSHalfScreenFloatingView")) hasFloating = true;
            else if (TextView.class.isAssignableFrom(f.getType())) textCount++;
        }
        return hasRv && hasBounce && hasFloating && textCount >= 2;
    }

    private static Constructor<?> findSelectAccountCtor(Class<?> cls) {
        for (Constructor<?> ctor : cls.getConstructors()) {
            Class<?>[] ps = ctor.getParameterTypes();
            if (ps.length == 3
                    && ps[0] == Context.class
                    && ps[1] == Map.class
                    && ps[2].isInterface()
                    && ps[2].getDeclaringClass() == cls) {
                return ctor;
            }
        }
        return null;
    }

    private static Object getFieldUpHierarchy(Object target, String name) {
        for (Class<?> cur = target.getClass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static void launchCustomDialogPreview(Activity activity, boolean listMode) throws Exception {
        ClassLoader cl = activity.getClassLoader();
        Class<?> utilClz = Class.forName("com.tencent.mobileqq.utils.DialogUtil", false, cl);
        Method createM = utilClz.getMethod("createCustomDialog", Context.class, int.class);
        Object dlg = createM.invoke(null, activity, 230);
        if (!(dlg instanceof Dialog)) return;

        Class<?> dlgClz = dlg.getClass();
        dlgClz.getMethod("setTitle", String.class).invoke(dlg, listMode ? "选择操作" : "确认提示");
        if (listMode) {
            String[] items = new String[]{"复制链接", "在浏览器中打开", "收藏到我的空间"};
            DialogInterface.OnClickListener click = (d, which) ->
                    ToastHelper.show(activity, "预览模式：点击了第 " + (which + 1) + " 项");
            dlgClz.getMethod("setItems", String[].class, DialogInterface.OnClickListener.class)
                    .invoke(dlg, items, click);
        } else {
            dlgClz.getMethod("setMessage", CharSequence.class)
                    .invoke(dlg, "当前正在预览 QQCustomDialog 全局玻璃化样式。在登录页内会折射背景壁纸，在主界面则使用独立磨砂材质。");
            DialogInterface.OnClickListener cancel = (d, which) -> d.dismiss();
            DialogInterface.OnClickListener ok = (d, which) -> {
                ToastHelper.show(activity, "预览模式：已确认");
                d.dismiss();
            };
            dlgClz.getMethod("setNegativeButton", String.class, DialogInterface.OnClickListener.class)
                    .invoke(dlg, "取消", cancel);
            dlgClz.getMethod("setPositiveButton", String.class, DialogInterface.OnClickListener.class)
                    .invoke(dlg, "我知道了", ok);
        }
        ((Dialog) dlg).show();
    }
}