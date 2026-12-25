package com.tencent.qqnt.patch.modules.chat;

import com.tencent.qqnt.patch.IPatchModule;

public class PaiYiPaiNoCooldownModule implements IPatchModule {

    @Override
    public String getId() {
        return "paiyipai_no_cooldown";
    }

    @Override
    public String getName() {
        return "拍一拍无冷却";
    }

    @Override
    public String getCategory() {
        return CATEGORY_CHAT;
    }

    @Override
    public String getSubName() {
        return "移除拍一拍客户端 10 秒冷却限制";
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }
}