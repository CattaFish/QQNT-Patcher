package com.tencent.qqnt.patch.modules.misc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.PatchBootstrap;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.ui.NativeSettingHelper;
import com.tencent.qqnt.patch.ui.SettingDialogBuilder;
import com.tencent.qqnt.patch.uiengine.login.CountryCodeStyler;
import com.tencent.qqnt.patch.uiengine.login.LoginDialogDecorator;
import com.tencent.qqnt.patch.uiengine.login.LoginInPlaceRouter;
import com.tencent.qqnt.patch.uiengine.login.LoginRegisterPreviewHelper;
import com.tencent.qqnt.patch.uiengine.login.LoginSceneRegistry;
import com.tencent.qqnt.patch.uiengine.login.LoginTransitionManager;
import com.tencent.qqnt.patch.uiengine.login.LoginUiController;
import com.tencent.qqnt.patch.uiengine.login.RegisterAvatarDialogStyler;
import com.tencent.qqnt.patch.uiengine.login.RegisterSendUpSmsStyler;
import com.tencent.qqnt.patch.uiengine.login.SelectAccountDialogStyler;
import com.tencent.qqnt.patch.uiengine.theme.ThemeManager;
import com.tencent.qqnt.patch.uiengine.widget.ActionSheetStyler;
import com.tencent.qqnt.patch.uiengine.widget.QQCustomDialogStyler;
import com.tencent.qqnt.patch.uiengine.widget.UiDsl;
import com.tencent.qqnt.patch.util.ToastHelper;
import com.tencent.qqnt.patch.util.UiUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 自定义界面 (实验性) 总控模块
 * 归类于杂项 (CATEGORY_MISC)，默认关闭，支持主题包与页面子开关。
 */
public class CustomUiModule implements IPatchModule {

    public static final String FEATURE_ID = "custom_ui";
    private static final String KEY_LOGIN_PAGE_OFF = "zzz_custom_ui_login_off";

    @Override
    public String getId() {
        return FEATURE_ID;
    }

    @Override
    public String getName() {
        return "自定义界面 (实验性)";
    }

    @Override
    public String getCategory() {
        return CATEGORY_MISC;
    }

    @Override
    public String getSubName() {
        if (!isEnabled()) {
            return "实验性界面重构，支持自定义主题与登录页新样式";
        }
        String themeName = ThemeManager.getCurrentThemeName(AppContext.get());
        return "实验性 · 当前主题: " + themeName;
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
    public void onConfigReload() {
        ThemeManager.notifyChanged();
    }

    @Override
    public List<Object> getSubSettingItems(ClassLoader cl, Activity activity, Runnable onRefresh) {
        List<Object> items = new ArrayList<>();
        items.add(NativeSettingHelper.createClickable(
                cl, "  ↳ 界面与主题配置", "配置", true, false,
                v -> onConfigClick(activity, onRefresh)
        ));
        return items;
    }

    @Override
    public void onConfigClick(Activity activity, Runnable onSaved) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        Context ctx = activity.getApplicationContext();
        File themesDir = ThemeManager.getThemesRootDir(ctx, true);
        String dirPath = themesDir.getAbsolutePath();

        List<ThemeManager.ThemeOption> options = ThemeManager.listAvailableThemes(ctx);
        String currentId = ThemeManager.getSelectedThemeId();
        int initialIdx = 0;
        List<SettingDialogBuilder.OptionCard> cards = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            ThemeManager.ThemeOption opt = options.get(i);
            if (opt.id.equals(currentId)) initialIdx = i;
            cards.add(new SettingDialogBuilder.OptionCard(opt.name, opt.desc));
        }

        final int[] selectedIdx = new int[]{ initialIdx };
        final boolean[] loginEnabled = new boolean[]{ !ConfigManager.hasFlag(KEY_LOGIN_PAGE_OFF) };
        final String[] appearanceMode = new String[]{ ThemeManager.getAppearanceMode() };

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "自定义界面 (实验性)")
                .setSubTitle("切换主题与页面开关，返回后立即生效");

        dlg.addTip("[外部主题目录] " + dirPath + " (点击复制)\n"
                + "背景图：bg_login_portrait.jpg / bg_login_landscape.jpg (或 bg_global_*)\n"
                + "自定义图标：icons/ 下放 ic_back / ic_login_go / ic_phone / ic_account / ic_other_login(ic_more) / ic_register / ic_zzz.png", v -> {
            if (UiUtils.copyToClipboard(activity, "zzz_themes_dir", dirPath)) {
                ToastHelper.show(activity, "已复制主题目录路径");
            }
        });

        dlg.addTip("[页面预览入口] 点击直接打开登录、注册、短信验证及头像编辑页 (无需退出账号)", v ->
                LoginRegisterPreviewHelper.showPreviewChooser(activity));

        dlg.addSwitch("登录页新样式", "覆盖登录、注册、短信验证页及半屏弹窗", loginEnabled[0], checked -> loginEnabled[0] = checked);
        dlg.addCustomView(buildAppearanceSelector(activity, dlg, appearanceMode));
        dlg.addRadioCards(cards, initialIdx, idx -> selectedIdx[0] = idx);

        dlg.setNeutralButton("生成示例主题", d -> {
            boolean created = ThemeManager.createSampleTheme(ctx);
            ToastHelper.show(activity, created ? "已生成 zzz/themes/示例主题/ (含 icons 目录)" : "生成示例主题失败");
            d.dismiss();
            if (created) {
                onConfigClick(activity, onSaved);
            }
        });

        dlg.setNegativeButton("取消", null);
        dlg.setPositiveButton("保存并应用", d -> {
            ConfigManager.setFlag(KEY_LOGIN_PAGE_OFF, !loginEnabled[0]);
            if (selectedIdx[0] >= 0 && selectedIdx[0] < options.size()) {
                ThemeManager.setSelectedThemeId(options.get(selectedIdx[0]).id);
            }
            ThemeManager.setAppearanceMode(appearanceMode[0]);
         ThemeManager.loadActiveTheme(ctx);
         String err = ThemeManager.getLastLoadError();
         d.dismiss();
         ToastHelper.show(activity, err.isEmpty() ? "已应用主题配置" : ("已应用 (警告: " + err + ")"));
         if (onSaved != null) onSaved.run();
        });

        dlg.show();
    }

    private static View buildAppearanceSelector(
            Context ctx, SettingDialogBuilder dlg, final String[] selectedMode) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pad = UiDsl.dp(ctx, 3f);
        row.setPadding(pad, pad, pad, pad);
        row.setBackground(UiDsl.roundedRect(ctx, dlg.cardBgColor, 10f, dlg.strokeColor, 1f));

        final String[] modes = new String[]{
                ThemeManager.MODE_FOLLOW_QQ,
                ThemeManager.MODE_FORCE_LIGHT,
                ThemeManager.MODE_FORCE_DARK
        };
        final String[] labels = new String[]{ "跟随 QQ", "始终浅色", "始终深色" };
        final TextView[] pills = new TextView[3];

        final Runnable refreshPills = () -> {
            for (int i = 0; i < 3; i++) {
                boolean active = modes[i].equals(selectedMode[0]);
                pills[i].setTextColor(active ? Color.WHITE : dlg.subTextColor);
                pills[i].setBackground(active
                        ? UiDsl.roundedRect(ctx, dlg.accentColor, 8f, 0, 0f)
                        : null);
            }
        };

        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tv = new TextView(ctx);
            tv.setText(labels[i]);
            tv.setTextSize(12.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setOnClickListener(v -> {
                selectedMode[0] = modes[idx];
                refreshPills.run();
            });
            pills[i] = tv;
            row.addView(tv, new LinearLayout.LayoutParams(0, UiDsl.dp(ctx, 34f), 1f));
        }

        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wrapLp.topMargin = UiDsl.dp(ctx, 4f);
        wrapLp.bottomMargin = UiDsl.dp(ctx, 8f);
        row.setLayoutParams(wrapLp);
        refreshPills.run();
        return row;
    }

    public static boolean isModuleActive() {
        return ConfigManager.isModuleEnabled(FEATURE_ID, false);
    }

    public static boolean isLoginUiActive() {
        return isModuleActive() && !ConfigManager.hasFlag(KEY_LOGIN_PAGE_OFF);
    }

    // =========================================================================
    // Smali 薄转发入口
    // =========================================================================

    public static void onLoginFragmentViewCreated(Object fragment) {
        PatchBootstrap.ensureStarted();
        LoginUiController.onViewCreated(fragment);
    }

    public static void onFragmentCreateView(Object fragment, View rootView) {
        PatchBootstrap.ensureStarted();
        LoginUiController.onFragmentCreateView(fragment, rootView);
    }

    public static void onLoginFragmentResume(Object fragment) {
        PatchBootstrap.ensureStarted();
        LoginUiController.onResume(fragment);
    }

    public static void onLoginFragmentPause(Object fragment) {
        LoginUiController.onPause(fragment);
    }

    public static void onLoginFragmentDestroy(Object fragment) {
        LoginUiController.onDestroy(fragment);
    }

    public static void onLoginFragmentThemeChanged(Object fragment) {
        LoginUiController.onThemeChanged(fragment);
    }

    public static void onDialogCreated(Object dialog) {
        PatchBootstrap.ensureStarted();
        LoginDialogDecorator.onDialogCreated(dialog);
    }

    public static void onRegisterAvatarDialogShown(Object dialog) {
        PatchBootstrap.ensureStarted();
        RegisterAvatarDialogStyler.onDialogShown(dialog);
    }

    public static void onSelectAccountDialogCreated(Object dialog) {
        PatchBootstrap.ensureStarted();
        SelectAccountDialogStyler.onDialogCreated(dialog);
    }

    public static void onCustomDialogShown(Object dialog) {
        PatchBootstrap.ensureStarted();
        LoginSceneRegistry.ensureBackdropResolverRegistered();
        QQCustomDialogStyler.onDialogShown(dialog);
    }
    
    public static void onActionSheetPrepared(Object dialog) {
        PatchBootstrap.ensureStarted();
        LoginSceneRegistry.ensureBackdropResolverRegistered();
        ActionSheetStyler.onDialogPrepared(dialog);
    }

    public static boolean tryHandleInPlaceLoginJump(Activity activity, int targetType, Bundle mergedBundle, boolean forceLoginActivity) {
        if (!isLoginUiActive()) return false;
        return LoginInPlaceRouter.tryHandleInPlaceJump(activity, targetType, mergedBundle, forceLoginActivity);
    }

    public static boolean onLoginActivityBackPressed(Activity activity) {
        return LoginInPlaceRouter.tryPopBack(activity);
    }

    public static void onLoginActivityNewIntent(Activity activity) {
        LoginInPlaceRouter.clearForActivity(activity);
    }

    public static void onBeforeStartActivity(Activity activity, Intent intent) {
        if (!isLoginUiActive()) return;
        LoginTransitionManager.onBeforeStartActivity(activity, intent);
    }

    public static void onAfterStartActivity(Activity activity, Intent intent) {
        if (!isLoginUiActive()) return;
        LoginTransitionManager.onAfterStartActivity(activity, intent);
    }

    public static boolean onBeforeFinishActivity(Activity activity) {
        if (LoginInPlaceRouter.tryPopBack(activity)) {
            return true;
        }
        if (!isLoginUiActive()) return false;
        return LoginTransitionManager.onBeforeFinishActivity(activity);
    }

    public static void onActivityOpenAnimation(Activity activity) {
        if (!isLoginUiActive()) return;
        LoginTransitionManager.onActivityOpenAnimation(activity);
    }

    public static void onActivityCloseAnimation(Activity activity) {
        if (!isLoginUiActive()) return;
        LoginTransitionManager.onActivityCloseAnimation(activity);
    }

    public static void onLoginStackClearBegin() {
        LoginTransitionManager.onLoginStackClearBegin();
    }

    public static void onLoginStackClearEnd() {
        LoginTransitionManager.onLoginStackClearEnd();
    }

    public static void onCountryActivityCreated(Activity activity) {
        PatchBootstrap.ensureStarted();
        if (!isLoginUiActive()) return;
        CountryCodeStyler.onActivityCreated(activity);
    }

    public static void onCountryGetView(Object adapterOrHost, int position, View itemView) {
        if (!isLoginUiActive()) return;
        CountryCodeStyler.onGetView(adapterOrHost, position, itemView);
    }

    public static void onRegisterSendUpSmsCreated(Activity activity) {
        PatchBootstrap.ensureStarted();
        if (!isLoginUiActive()) return;
        RegisterSendUpSmsStyler.onActivityCreated(activity);
    }
}