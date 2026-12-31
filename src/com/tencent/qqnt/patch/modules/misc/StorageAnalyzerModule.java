package com.tencent.qqnt.patch.modules.misc;

import android.app.Activity;

import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.ui.NativeSettingHelper;

import java.util.ArrayList;
import java.util.List;

public class StorageAnalyzerModule implements IPatchModule {

    public static final String FEATURE_ID = "storage_analyzer";

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "存储空间分析";
    }

    @Override
    public String getSubName() {
        return "只读分析 QQ 目录占用、官方白名单与重复文件";
    }

    @Override
    public String getCategory() {
        return CATEGORY_MISC;
    }

    @Override
    public int getOrder() {
        return 50;
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    @Override
    public boolean hasConfig() {
        return true;
    }

    @Override
    public void onConfigClick(Activity activity, Runnable onSaved) {
        StorageAnalyzerDialog.show(activity);
    }

    @Override
    public List<Object> getSubSettingItems(ClassLoader cl, Activity activity, Runnable onRefresh) {
        List<Object> items = new ArrayList<>();
        items.add(NativeSettingHelper.createClickable(
                cl, "  ↳ 打开存储空间分析", "只读", true, false,
                v -> onConfigClick(activity, onRefresh)
        ));
        return items;
    }
}