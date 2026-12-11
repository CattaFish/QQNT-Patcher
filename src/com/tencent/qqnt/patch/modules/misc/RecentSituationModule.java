package com.tencent.qqnt.patch.modules.misc;

import android.content.Context;

import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.PatchBridge;

public class RecentSituationModule implements IPatchModule {

    private static final String FEATURE_ID = "recent_situation";

    private static volatile boolean sEverEnabledInProcess = false;
    private static volatile boolean sLastAppliedEnabled = false;
    private static volatile Object sLastUnReadRsp = null;

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "开启好友近况";
    }

    @Override
    public String getCategory() {
        return CATEGORY_MISC;
    }

    @Override
    public String getSubName() {
        return "在联系人界面显示好友近况入口";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public void onInit(Context context) {
        if (PatchBridge.isEnabled(FEATURE_ID)) {
            sEverEnabledInProcess = true;
            sLastAppliedEnabled = true;
        }
    }

    public static boolean isActive() {
        boolean enabled = PatchBridge.isEnabled(FEATURE_ID);
        if (enabled) {
            sEverEnabledInProcess = true;
        }
        return enabled;
    }

    /**
     * 决定 u() 的状态读取策略:
     *  1: 模块开启，直接放行返回 true
     *  0: 模块关闭且本进程从未开启过，走官方原生缓存字段
     * -1: 模块曾经开启过但现已关闭，回落调用原生 t() 实时核算官方灰度状态
     */
    public static int resolveHitState() {
        boolean enabled = PatchBridge.isEnabled(FEATURE_ID);
        if (enabled) {
            sEverEnabledInProcess = true;
            return 1;
        }
        return sEverEnabledInProcess ? -1 : 0;
    }

    public static void onBeforeUpdateEntry(Object rsp, Object from) {
        if (rsp != null || "onAccountChanged".equals(from)) {
            sLastUnReadRsp = rsp;
        }
        boolean enabled = PatchBridge.isEnabled(FEATURE_ID);
        if (enabled) {
            sEverEnabledInProcess = true;
        }
        sLastAppliedEnabled = enabled;
    }

    public static boolean shouldRefreshOnResume() {
        boolean enabled = PatchBridge.isEnabled(FEATURE_ID);
        if (enabled) {
            sEverEnabledInProcess = true;
        }
        if (enabled != sLastAppliedEnabled) {
            sLastAppliedEnabled = enabled;
            return true;
        }
        return false;
    }

    public static Object getLastUnReadRsp() {
        return sLastUnReadRsp;
    }
}