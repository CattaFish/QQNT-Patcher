package com.tencent.qqnt.patch.modules.chat;

import android.app.Activity;
import android.content.Context;
import android.view.ViewGroup;

import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.modules.chat.emotion.EmotionBatchHelper;
import com.tencent.qqnt.patch.modules.chat.emotion.EmotionPanelHelper;

import java.util.List;

public class EmotionSaveModule implements IPatchModule {

    public static final String TAG = "EmotionSave";
    public static final String FEATURE_ID = "emotion_save";

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "表情允许保存到手机";
    }

    @Override
    public String getSubName() {
        return "所有表情菜单、收藏的表情等显示保存按钮";
    }

    @Override
    public String getCategory() {
        return CATEGORY_CHAT;
    }

    @Override
    public boolean defaultEnabled() {
        return false;
    }

    public static boolean isModuleActive() {
        return ConfigManager.isModuleEnabled(FEATURE_ID, false);
    }

    // =========================================================================
    // 1. 隐藏下载开关放行 (收藏页 / 聊天记录页)
    // =========================================================================

    public static Boolean filterUnitedConfigSwitch(Object unitedConfig, String key, Boolean defVal) {
        return EmotionPanelHelper.filterUnitedConfigSwitch(unitedConfig, key, defVal);
    }

    public static boolean filterFreesiaSwitch(Object freesiaWrapper, String key, boolean defVal) {
        return EmotionPanelHelper.filterFreesiaSwitch(freesiaWrapper, key, defVal);
    }

    // =========================================================================
    // 2. 新旧分享面板注入与预览菜单拦截
    // =========================================================================

    public static List injectSaveActionToScene(String sceneId, List actions) {
        return EmotionPanelHelper.injectSaveActionToScene(sceneId, actions);
    }

    public static void onBeforeShowNewSharePanel(Object sharePanel) {
        EmotionPanelHelper.onBeforeShowNewSharePanel(sharePanel);
    }

    public static void ensureLegacySaveAction(List actionList) {
        EmotionPanelHelper.ensureLegacySaveAction(actionList);
    }

    public static boolean shouldShowPreviewMoreBtn(Object host, boolean origShow) {
        return EmotionPanelHelper.shouldShowPreviewMoreBtn(host, origShow);
    }

    public static boolean handlePreviewMenuSave(Object host, int action, Object actionSheetItem) {
        return EmotionPanelHelper.handlePreviewMenuSave(host, action, actionSheetItem);
    }

    public static void prepareEsFavPreviewSharePanel(Object sharePanel) {
        EmotionPanelHelper.prepareEsFavPreviewSharePanel(sharePanel);
    }

    // =========================================================================
    // 3. 收藏表情管理页 (旧版 emosm + 9.3.95 新版 esemoticonservice)
    // =========================================================================

    public static boolean shouldBypassFavWritePermission(Object permHelper) {
        return EmotionBatchHelper.shouldBypassFavWritePermission(permHelper);
    }

    public static boolean handleFavBatchSave(Object saveManager, List<?> emoticonList) {
        return EmotionBatchHelper.handleFavBatchSave(saveManager, emoticonList);
    }

    public static boolean tryBypassEsFavWritePermission(Object onGranted) {
        return EmotionBatchHelper.tryBypassEsFavWritePermission(onGranted);
    }

    public static boolean handleEsFavBatchSave(List<?> paths, Object onUnselected) {
        return EmotionBatchHelper.handleEsFavBatchSave(paths, onUnselected);
    }

    // =========================================================================
    // 4. 聊天记录表情 Tab 多选保存
    // =========================================================================

    public static void onHistoryBottomBarInit(ViewGroup container, int chatType, Object bottomBarType) {
        EmotionBatchHelper.onHistoryBottomBarInit(container, chatType, bottomBarType);
    }

    public static boolean handleHistoryStickerBatchSave(
            Activity activity, Context context, List<?> itemModelList) {
        return EmotionBatchHelper.handleHistoryStickerBatchSave(activity, context, itemModelList);
    }
}