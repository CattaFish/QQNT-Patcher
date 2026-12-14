package com.tencent.qqnt.patch.uiengine.theme;

import android.graphics.Color;

import java.io.File;

/**
 * 全局视觉设计令牌 (Design Token)，支持横竖屏双背景、自定义图标与通透液态玻璃材质
 */
public final class UiTheme {

    public final String id;
    public final String name;
    public final String description;
    public final boolean isExternal;
    public final boolean isNight;

    // 背景渐变与轻柔遮罩
    public final int bgTopColor;
    public final int bgMidColor;
    public final int bgBottomColor;
    public final int scrimTopColor;
    public final int scrimBottomColor;

    // 液态玻璃卡片与输入框材质
    public final int cardBgColor;
    public final int cardStrokeColor;
    public final int inputBgColor;
    public final int inputStrokeColor;
    public final int inputFocusStrokeColor;

    // 透明玻璃大圆按钮色板
    public final int primaryStartColor;
    public final int primaryEndColor;
    public final int primaryDisabledColor;
    public final int primaryStrokeColor;
    public final int primaryIconColor;

    // 文本与透明胶囊/底部玻璃圆按钮色板
    public final int textPrimary;
    public final int textSecondary;
    public final int textHint;
    public final int accentTextColor;
    public final int pillBgColor;
    public final int pillStrokeColor;
    public final int bottomCircleBgColor;
    public final int bottomCircleStrokeColor;
    public final int bottomIconColor;
    public final int bottomLabelColor;
    public final int textShadowColor;

    // 几何尺寸 (dp)
    public final float cardRadiusDp;
    public final float inputRadiusDp;
    public final float actionBtnSizeDp;

    // 横竖屏背景图（优先外部 File，其次内置 assets 路径）
    public final File loginPortraitFile;
    public final File loginLandscapeFile;
    public final String loginPortraitAsset;
    public final String loginLandscapeAsset;

    // 可选外部自定义登录 Logo（不配置时自动读 Zzz 当前桌面图标）
    public final File loginLogoFile;

    private UiTheme(Builder b) {
        this.id = b.id;
        this.name = b.name;
        this.description = b.description;
        this.isExternal = b.isExternal;
        this.isNight = b.isNight;
        this.bgTopColor = b.bgTopColor;
        this.bgMidColor = b.bgMidColor;
        this.bgBottomColor = b.bgBottomColor;
        this.scrimTopColor = b.scrimTopColor;
        this.scrimBottomColor = b.scrimBottomColor;
        this.cardBgColor = b.cardBgColor;
        this.cardStrokeColor = b.cardStrokeColor;
        this.inputBgColor = b.inputBgColor;
        this.inputStrokeColor = b.inputStrokeColor;
        this.inputFocusStrokeColor = b.inputFocusStrokeColor;
        this.primaryStartColor = b.primaryStartColor;
        this.primaryEndColor = b.primaryEndColor;
        this.primaryDisabledColor = b.primaryDisabledColor;
        this.primaryStrokeColor = b.primaryStrokeColor;
        this.primaryIconColor = b.primaryIconColor;
        this.textPrimary = b.textPrimary;
        this.textSecondary = b.textSecondary;
        this.textHint = b.textHint;
        this.accentTextColor = b.accentTextColor;
        this.pillBgColor = b.pillBgColor;
        this.pillStrokeColor = b.pillStrokeColor;
        this.bottomCircleBgColor = b.bottomCircleBgColor;
        this.bottomCircleStrokeColor = b.bottomCircleStrokeColor;
        this.bottomIconColor = b.bottomIconColor;
        this.bottomLabelColor = b.bottomLabelColor;
        this.textShadowColor = b.textShadowColor;
        this.cardRadiusDp = b.cardRadiusDp;
        this.inputRadiusDp = b.inputRadiusDp;
        this.actionBtnSizeDp = b.actionBtnSizeDp;
        this.loginPortraitFile = b.loginPortraitFile;
        this.loginLandscapeFile = b.loginLandscapeFile;
        this.loginPortraitAsset = b.loginPortraitAsset;
        this.loginLandscapeAsset = b.loginLandscapeAsset;
        this.loginLogoFile = b.loginLogoFile;
    }

    public static Builder builder(String id, String name, boolean isNight) {
        return new Builder(id, name, isNight);
    }

    public static int parseColorSafe(String value, int fallback) {
        if (value == null) return fallback;
        String s = value.trim();
        if (s.isEmpty()) return fallback;
        try {
            return Color.parseColor(s);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static final class Builder {
        String id;
        String name;
        String description = "";
        boolean isExternal = false;
        boolean isNight;

        int bgTopColor;
        int bgMidColor;
        int bgBottomColor;
        int scrimTopColor;
        int scrimBottomColor;

        int cardBgColor;
        int cardStrokeColor;
        int inputBgColor;
        int inputStrokeColor;
        int inputFocusStrokeColor;

        int primaryStartColor;
        int primaryEndColor;
        int primaryDisabledColor;
        int primaryStrokeColor;
        int primaryIconColor = Color.WHITE;

        int textPrimary;
        int textSecondary;
        int textHint;
        int accentTextColor;
        int pillBgColor;
        int pillStrokeColor;
        int bottomCircleBgColor;
        int bottomCircleStrokeColor;
        int bottomIconColor;
        int bottomLabelColor;
        int textShadowColor;

        float cardRadiusDp = 26f;
        float inputRadiusDp = 17f;
        float actionBtnSizeDp = 68f;

        File loginPortraitFile;
        File loginLandscapeFile;
        String loginPortraitAsset;
        String loginLandscapeAsset;
        File loginLogoFile;

        Builder(String id, String name, boolean isNight) {
            this.id = id;
            this.name = name;
            this.isNight = isNight;
            applyDefaultPalette(isNight);
        }

        private void applyDefaultPalette(boolean night) {
            if (night) {
                bgTopColor = Color.parseColor("#18233A");
                bgMidColor = Color.parseColor("#1E2C47");
                bgBottomColor = Color.parseColor("#121A2C");
                scrimTopColor = Color.parseColor("#0D0D172B");
                scrimBottomColor = Color.parseColor("#6E0F182B");

                // 冷雾清透玻璃卡片（去掉发黑发灰的脏底）
                cardBgColor = Color.parseColor("#541D2B45");
                cardStrokeColor = Color.parseColor("#78E2F0FF");
                inputBgColor = Color.parseColor("#47131D30");
                inputStrokeColor = Color.parseColor("#38FFFFFF");
                inputFocusStrokeColor = Color.parseColor("#C88AD0FF");

                // 半透明冰蓝流光大圆按钮
                primaryStartColor = Color.parseColor("#7A58B2FF");
                primaryEndColor = Color.parseColor("#7A8C82FF");
                primaryDisabledColor = Color.parseColor("#3BFFFFFF");
                primaryStrokeColor = Color.parseColor("#A8FFFFFF");

                textPrimary = Color.parseColor("#FFF6FAFF");
                textSecondary = Color.parseColor("#FFE2ECFA");
                textHint = Color.parseColor("#FFC2D1E8");
                accentTextColor = Color.parseColor("#FFA6D8FF");

                pillBgColor = Color.parseColor("#4518243A");
                pillStrokeColor = Color.parseColor("#6EFFFFFF");
                bottomCircleBgColor = Color.parseColor("#4218243A");
                bottomCircleStrokeColor = Color.parseColor("#78FFFFFF");
                bottomIconColor = Color.parseColor("#F5FFFFFF");
                bottomLabelColor = Color.parseColor("#F5FFFFFF");
                textShadowColor = Color.parseColor("#B0000000");
            } else {
                bgTopColor = Color.parseColor("#CFE4FF");
                bgMidColor = Color.parseColor("#EAF2FF");
                bgBottomColor = Color.parseColor("#F8FBFF");
                scrimTopColor = Color.parseColor("#08FFFFFF");
                scrimBottomColor = Color.parseColor("#52EDF4FF");

                cardBgColor = Color.parseColor("#70FFFFFF");
                cardStrokeColor = Color.parseColor("#D9FFFFFF");
                inputBgColor = Color.parseColor("#6EEFF6FF");
                inputStrokeColor = Color.parseColor("#78FFFFFF");
                inputFocusStrokeColor = Color.parseColor("#CC5BA8FF");

                primaryStartColor = Color.parseColor("#7852A4FF");
                primaryEndColor = Color.parseColor("#787E8EFF");
                primaryDisabledColor = Color.parseColor("#4DFFFFFF");
                primaryStrokeColor = Color.parseColor("#D9FFFFFF");

                textPrimary = Color.parseColor("#FF182438");
                textSecondary = Color.parseColor("#FF384C69");
                textHint = Color.parseColor("#FF5C7294");
                accentTextColor = Color.parseColor("#FF246CE8");

                pillBgColor = Color.parseColor("#5CFFFFFF");
                pillStrokeColor = Color.parseColor("#CCFFFFFF");
                bottomCircleBgColor = Color.parseColor("#52FFFFFF");
                bottomCircleStrokeColor = Color.parseColor("#CCFFFFFF");
                bottomIconColor = Color.parseColor("#FF1E304A");
                bottomLabelColor = Color.parseColor("#FF182942");
                textShadowColor = Color.parseColor("#B8FFFFFF");
            }
        }

        public Builder description(String v) { this.description = v != null ? v : ""; return this; }
        public Builder external(boolean v) { this.isExternal = v; return this; }
        public Builder bgColors(int top, int mid, int bottom) {
            this.bgTopColor = top; this.bgMidColor = mid; this.bgBottomColor = bottom; return this;
        }
        public Builder scrimColors(int top, int bottom) {
            this.scrimTopColor = top; this.scrimBottomColor = bottom; return this;
        }
        public Builder cardColors(int bg, int stroke) {
            this.cardBgColor = bg; this.cardStrokeColor = stroke; return this;
        }
        public Builder inputColors(int bg, int stroke, int focusStroke) {
            this.inputBgColor = bg; this.inputStrokeColor = stroke; this.inputFocusStrokeColor = focusStroke; return this;
        }
        public Builder primaryColors(int start, int end, int disabled, int stroke) {
            this.primaryStartColor = start;
            this.primaryEndColor = end;
            this.primaryDisabledColor = disabled;
            this.primaryStrokeColor = stroke;
            return this;
        }
        public Builder textColors(int primary, int secondary, int hint, int accent) {
            this.textPrimary = primary; this.textSecondary = secondary; this.textHint = hint; this.accentTextColor = accent; return this;
        }
        public Builder pillColors(int bg, int stroke) {
            this.pillBgColor = bg; this.pillStrokeColor = stroke; return this;
        }
        public Builder bottomBarColors(int circleBg, int circleStroke, int iconColor, int labelColor) {
            this.bottomCircleBgColor = circleBg;
            this.bottomCircleStrokeColor = circleStroke;
            this.bottomIconColor = iconColor;
            this.bottomLabelColor = labelColor;
            return this;
        }
        public Builder radii(float cardDp, float inputDp, float btnSizeDp) {
            this.cardRadiusDp = cardDp; this.inputRadiusDp = inputDp; this.actionBtnSizeDp = btnSizeDp; return this;
        }
        public Builder loginBgFiles(File portrait, File landscape) {
            this.loginPortraitFile = portrait;
            this.loginLandscapeFile = landscape;
            return this;
        }
        public Builder loginBgAssets(String portraitAsset, String landscapeAsset) {
            this.loginPortraitAsset = portraitAsset;
            this.loginLandscapeAsset = landscapeAsset;
            return this;
        }
        public Builder loginLogoFile(File logoFile) {
            this.loginLogoFile = logoFile;
            return this;
        }
        public UiTheme build() { return new UiTheme(this); }
    }
}