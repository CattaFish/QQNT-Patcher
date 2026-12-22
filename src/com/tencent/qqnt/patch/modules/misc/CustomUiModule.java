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
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;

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

        List<ThemeManager.ThemeOption> builtinOptions = ThemeManager.listBuiltinThemes();
        List<ThemeManager.ThemeOption> externalOptions = ThemeManager.listExternalThemes(ctx);

        String currentId = ThemeManager.getSelectedThemeId();
        boolean matched = false;
        for (ThemeManager.ThemeOption opt : builtinOptions) {
            if (opt.id.equals(currentId)) {
                matched = true;
                break;
            }
        }
        if (!matched) {
            for (ThemeManager.ThemeOption opt : externalOptions) {
                if (opt.id.equals(currentId)) {
                    matched = true;
                    break;
                }
            }
        }

        final String[] selectedThemeId = new String[]{ matched ? currentId : ThemeManager.BUILTIN_GLACIER };
        final boolean[] loginEnabled = new boolean[]{ !ConfigManager.hasFlag(KEY_LOGIN_PAGE_OFF) };
        final String[] appearanceMode = new String[]{ ThemeManager.getAppearanceMode() };

        SettingDialogBuilder dlg = SettingDialogBuilder.build(activity, "自定义界面 (实验性)")
                .setSubTitle("切换主题与页面开关，返回后立即生效");

        dlg.addTip("[自定义主题目录] " + dirPath + " (点击复制)", v -> {
            if (UiUtils.copyToClipboard(activity, "zzz_themes_dir", dirPath)) {
                ToastHelper.show(activity, "已复制主题目录路径");
            }
        });

        dlg.addTip("[页面预览] 打开登录、注册及弹窗预览", v ->
                LoginRegisterPreviewHelper.showPreviewChooser(activity));

        dlg.addSwitch("登录页新样式", "覆盖登录、注册、短信验证页及半屏弹窗", loginEnabled[0], checked -> loginEnabled[0] = checked);
        dlg.addCustomView(buildAppearanceSelector(activity, dlg, appearanceMode));
        dlg.addCustomView(buildSeparatedThemeSelector(activity, dlg, builtinOptions, externalOptions, selectedThemeId));

        dlg.setNeutralButton("生成示例主题", d -> {
            boolean created = ThemeManager.createSampleTheme(ctx);
            ToastHelper.show(activity, created ? "已生成 zzz/themes/示例主题/" : "生成示例主题失败");
            d.dismiss();
            if (created) {
                onConfigClick(activity, onSaved);
            }
        });

        dlg.setNegativeButton("取消", null);
        dlg.setPositiveButton("保存并应用", d -> {
            ConfigManager.setFlag(KEY_LOGIN_PAGE_OFF, !loginEnabled[0]);
            ThemeManager.setSelectedThemeId(selectedThemeId[0]);
            ThemeManager.setAppearanceMode(appearanceMode[0]);
            ThemeManager.loadActiveTheme(ctx);
            String err = ThemeManager.getLastLoadError();
            d.dismiss();
            ToastHelper.show(activity, err.isEmpty() ? "已应用主题配置" : ("已应用 (警告: " + err + ")"));
            if (onSaved != null) onSaved.run();
        });

        dlg.show();
    }

    private static View buildSeparatedThemeSelector(
            Context ctx,
            SettingDialogBuilder dlg,
            List<ThemeManager.ThemeOption> builtinOptions,
            List<ThemeManager.ThemeOption> externalOptions,
            final String[] selectedThemeId
    ) {
        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);

        final List<ThemeCardViews> allCards = new ArrayList<>();
        final Runnable refreshCards = () -> {
            for (ThemeCardViews cv : allCards) {
                boolean active = cv.themeId.equals(selectedThemeId[0]);
                styleThemeCard(ctx, dlg, cv, active);
            }
        };

        container.addView(buildThemeSectionHeader(ctx, dlg, "默认主题", false));
        for (ThemeManager.ThemeOption opt : builtinOptions) {
            ThemeCardViews cv = createThemeCard(ctx, dlg, opt, selectedThemeId, refreshCards);
            allCards.add(cv);
            container.addView(cv.root);
        }

        container.addView(buildThemeSectionHeader(ctx, dlg, "自定义主题", true));
        if (externalOptions.isEmpty()) {
            TextView emptyTv = new TextView(ctx);
            emptyTv.setText("暂无自定义主题");
            emptyTv.setTextSize(12.5f);
            emptyTv.setTextColor(dlg.subTextColor);
            emptyTv.setGravity(Gravity.CENTER);
            int padV = UiDsl.dp(ctx, 12f);
            emptyTv.setPadding(UiDsl.dp(ctx, 12f), padV, UiDsl.dp(ctx, 12f), padV);
            emptyTv.setBackground(UiDsl.roundedRect(ctx, dlg.cardBgColor, 10f, dlg.strokeColor, 1f));
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            elp.bottomMargin = UiDsl.dp(ctx, 4f);
            container.addView(emptyTv, elp);
        } else {
            for (ThemeManager.ThemeOption opt : externalOptions) {
                ThemeCardViews cv = createThemeCard(ctx, dlg, opt, selectedThemeId, refreshCards);
                allCards.add(cv);
                container.addView(cv.root);
            }
        }

        refreshCards.run();
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wrapLp.bottomMargin = UiDsl.dp(ctx, 4f);
        container.setLayoutParams(wrapLp);
        return container;
    }

    private static final class ThemeCardViews {
        final String themeId;
        final LinearLayout root;
        final View outerDot;
        final View innerDot;
        final TextView titleTv;

        ThemeCardViews(String themeId, LinearLayout root, View outerDot, View innerDot, TextView titleTv) {
            this.themeId = themeId;
            this.root = root;
            this.outerDot = outerDot;
            this.innerDot = innerDot;
            this.titleTv = titleTv;
        }
    }

    private static View buildThemeSectionHeader(
            Context ctx, SettingDialogBuilder dlg, String label, boolean addTopGap) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setTextColor(dlg.subTextColor);
        tv.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = UiDsl.dp(ctx, 2f);
        lp.topMargin = UiDsl.dp(ctx, addTopGap ? 10f : 2f);
        lp.bottomMargin = UiDsl.dp(ctx, 6f);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static ThemeCardViews createThemeCard(
            Context ctx,
            SettingDialogBuilder dlg,
            ThemeManager.ThemeOption opt,
            final String[] selectedThemeId,
            final Runnable refreshCards
    ) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int padH = UiDsl.dp(ctx, 12f);
        int padV = UiDsl.dp(ctx, 10f);
        card.setPadding(padH, padV, padH, padV);

        int dotSize = UiDsl.dp(ctx, 16f);
        android.widget.FrameLayout dotHost = new android.widget.FrameLayout(ctx);
        View outerDot = new View(ctx);
        dotHost.addView(outerDot, new android.widget.FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER));
        int innerSize = UiDsl.dp(ctx, 8f);
        View innerDot = new View(ctx);
        dotHost.addView(innerDot, new android.widget.FrameLayout.LayoutParams(innerSize, innerSize, Gravity.CENTER));

        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.rightMargin = UiDsl.dp(ctx, 10f);
        card.addView(dotHost, dotLp);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(opt.name);
        titleTv.setTextSize(13.5f);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleTv);

        if (opt.desc != null && !opt.desc.isEmpty()) {
            TextView descTv = new TextView(ctx);
            descTv.setText(opt.desc);
            descTv.setTextSize(11.5f);
            descTv.setTextColor(dlg.subTextColor);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = UiDsl.dp(ctx, 2f);
            textCol.addView(descTv, dlp);
        }

        card.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = UiDsl.dp(ctx, 6f);
        card.setLayoutParams(cardLp);

        card.setOnClickListener(v -> {
            selectedThemeId[0] = opt.id;
            refreshCards.run();
        });

        return new ThemeCardViews(opt.id, card, outerDot, innerDot, titleTv);
    }

    private static void styleThemeCard(
            Context ctx, SettingDialogBuilder dlg, ThemeCardViews cv, boolean active) {
        int bgColor = active
                ? Color.argb(26, Color.red(dlg.accentColor), Color.green(dlg.accentColor), Color.blue(dlg.accentColor))
                : dlg.cardBgColor;
        int strokeColor = active ? dlg.accentColor : dlg.strokeColor;
        cv.root.setBackground(UiDsl.roundedRect(ctx, bgColor, 10f, strokeColor, active ? 1.5f : 1f));
        cv.titleTv.setTextColor(active ? dlg.accentColor : dlg.textColor);
        cv.titleTv.getPaint().setFakeBoldText(active);

        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(Color.TRANSPARENT);
        outer.setStroke(Math.max(1, UiDsl.dp(ctx, active ? 1.5f : 1.2f)), active ? dlg.accentColor : dlg.subTextColor);
        cv.outerDot.setBackground(outer);

        if (active) {
            GradientDrawable inner = new GradientDrawable();
            inner.setShape(GradientDrawable.OVAL);
            inner.setColor(dlg.accentColor);
            cv.innerDot.setBackground(inner);
            cv.innerDot.setVisibility(View.VISIBLE);
        } else {
            cv.innerDot.setVisibility(View.GONE);
        }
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