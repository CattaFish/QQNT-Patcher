package com.tencent.qqnt.patch.modules.misc;

import android.app.Activity;

import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.modules.misc.storage.StorageAnalyzerDialog;
import com.tencent.qqnt.patch.ui.NativeSettingHelper;

import java.util.Collections;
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
        return "查看空间占用、重复文件与清理";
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
    public boolean showInSettings() {
        return false;
    }

    @Override
    public boolean hasConfig() {
        return false;
    }

    @Override
    public List<Object> getSubSettingItems(ClassLoader cl, Activity activity, Runnable onRefresh) {
        return Collections.emptyList();
    }

    public static Object createSettingView(ClassLoader cl, Activity activity, Runnable onRefresh) {
        return NativeSettingHelper.createClickable(
                cl, "存储空间分析", "打开", true, false,
                v -> StorageAnalyzerDialog.show(activity)
        );
    }
}