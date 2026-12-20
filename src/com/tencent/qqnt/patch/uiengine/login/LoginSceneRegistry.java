package com.tencent.qqnt.patch.uiengine.login;

import android.app.Activity;

import com.tencent.qqnt.patch.modules.misc.CustomUiModule;
import com.tencent.qqnt.patch.uiengine.widget.SceneBackdropRegistry;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 登录/注册场景类名常量、原位路由映射与背景缓存复用注册中心。
 */
public final class LoginSceneRegistry {

    static final String ACT_LOGIN = "com.tencent.mobileqq.activity.LoginActivity";
    static final String ACT_LOGIN_PUBLIC = "com.tencent.mobileqq.activity.LoginPublicFragmentActivity";
    static final String ACT_REG_UP_SMS = "com.tencent.mobileqq.activity.RegisterSendUpSms";
    static final String ACT_COUNTRY = "com.tencent.mobileqq.activity.phone.NewStyleCountryActivity";

    static final String FRAG_GUIDE = "com.tencent.mobileqq.login.fragment.LoginRegisterGuideFragment";
    static final String FRAG_ACCOUNT = "com.tencent.mobileqq.login.fragment.AccountLoginFragment";
    static final String FRAG_ACCOUNT_HINT = "com.tencent.mobileqq.login.fragment.AccountLoginHintFragment";
    static final String FRAG_PHONE = "com.tencent.mobileqq.login.fragment.PhoneNumLoginFragment";
    static final String FRAG_FUSION_PHONE = "com.tencent.mobileqq.login.fragment.FusionPhoneLoginFragment";
    static final String FRAG_GATEWAY = "com.tencent.mobileqq.login.fragment.GatewayLoginFragment";
    static final String FRAG_RELOGIN = "com.tencent.mobileqq.login.relogin.fragment.ReLoginFragment";
    static final String FRAG_LOGIN_HELP = "com.tencent.mobileqq.login.help.LoginHelpFragment";
    static final String FRAG_REG_PHONE = "com.tencent.mobileqq.register.fragment.RegisterPhoneNumFragment";
    static final String FRAG_GATEWAY_REG = "com.tencent.mobileqq.register.fragment.GatewayRegisterFragment";
    static final String FRAG_REG_NICK_PWD = "com.tencent.mobileqq.register.fragment.RegisterNickAndPwdFragment";
    static final String FRAG_REG_FAILED = "com.tencent.mobileqq.register.fragment.RegisterFailedFragment";
    static final String FRAG_SMS_FIRST = "com.tencent.mobileqq.loginregister.sms.fragment.SmsVerifyFirstPageFragment";
    static final String FRAG_SMS_SECOND = "com.tencent.mobileqq.loginregister.sms.fragment.SmsVerifySecondPageFragment";

    private static final Set<String> SUPPORTED_FRAGMENTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            FRAG_GUIDE,
            FRAG_ACCOUNT,
            FRAG_ACCOUNT_HINT,
            FRAG_PHONE,
            FRAG_FUSION_PHONE,
            FRAG_GATEWAY,
            FRAG_RELOGIN,
            FRAG_LOGIN_HELP,
            FRAG_REG_PHONE,
            FRAG_GATEWAY_REG,
            FRAG_REG_NICK_PWD,
            FRAG_REG_FAILED,
            FRAG_SMS_FIRST,
            FRAG_SMS_SECOND
    )));

    private static final AtomicBoolean sBackdropResolverRegistered = new AtomicBoolean(false);

    private LoginSceneRegistry() {}

    /**
     * 向底层 widget 注册登录/注册场景的背景复用解析器（幂等）。
     */
    public static void ensureBackdropResolverRegistered() {
        if (!sBackdropResolverRegistered.compareAndSet(false, true)) return;
        SceneBackdropRegistry.register((activity, theme) -> {
            if (activity == null || !CustomUiModule.isLoginUiActive()) return null;
            String cls = activity.getClass().getName();
            if (ACT_COUNTRY.equals(cls)) {
                return theme.hasSceneBackground("country") ? "country" : "login";
            }
            if (ACT_LOGIN.equals(cls)
                    || ACT_REG_UP_SMS.equals(cls)
                    || LoginTransitionManager.hasActiveShellForActivity(activity)) {
                return "login";
            }
            return null;
        });
    }

    static boolean isSupportedFragment(String clsName) {
        return clsName != null && SUPPORTED_FRAGMENTS.contains(clsName);
    }

    static boolean isInPlaceLoginFragment(String clsName) {
        return FRAG_GUIDE.equals(clsName)
                || FRAG_ACCOUNT.equals(clsName)
                || FRAG_ACCOUNT_HINT.equals(clsName)
                || FRAG_PHONE.equals(clsName)
                || FRAG_FUSION_PHONE.equals(clsName)
                || FRAG_GATEWAY.equals(clsName)
                || FRAG_RELOGIN.equals(clsName);
    }

    static boolean isLoginHostActivity(Activity activity) {
        if (activity == null) return false;
        String cls = activity.getClass().getName();
        return ACT_LOGIN_PUBLIC.equals(cls)
                || ACT_LOGIN.equals(cls)
                || ACT_REG_UP_SMS.equals(cls);
    }

    static boolean isSupportedInPlaceType(int type) {
        return type == 1 || type == 3 || type == 4 || type == 5 || type == 6 || type == 8 || type == 9;
    }

    static String resolveFragmentClassForType(int type) {
        if (type == 1) return FRAG_GUIDE;
        if (type == 3) return FRAG_GATEWAY;
        if (type == 4) return FRAG_PHONE;
        if (type == 5) return FRAG_ACCOUNT;
        if (type == 6) return FRAG_RELOGIN;
        if (type == 8) return FRAG_FUSION_PHONE;
        if (type == 9) return FRAG_ACCOUNT_HINT;
        return null;
    }

    static int resolveTypeForFragmentClass(String clsName) {
        if (FRAG_GUIDE.equals(clsName)) return 1;
        if (FRAG_GATEWAY.equals(clsName)) return 3;
        if (FRAG_PHONE.equals(clsName)) return 4;
        if (FRAG_ACCOUNT.equals(clsName)) return 5;
        if (FRAG_RELOGIN.equals(clsName)) return 6;
        if (FRAG_FUSION_PHONE.equals(clsName)) return 8;
        if (FRAG_ACCOUNT_HINT.equals(clsName)) return 9;
        return 0;
    }
}