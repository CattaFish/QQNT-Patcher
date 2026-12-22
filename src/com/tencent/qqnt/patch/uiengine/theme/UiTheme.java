package com.tencent.qqnt.patch.uiengine.theme;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * 全局视觉设计令牌 (Design Token)：
 * 统一承载液态玻璃光学参数、色板、尺寸规范与场景资产解析器 (ThemeAssetResolver)。
 */
public final class UiTheme {

    public final String id;
    public final String name;
    public final String description;
    public final boolean isExternal;
    public final boolean isNight;

    // 背景渐变与轻柔护眼遮罩
    public final int bgTopColor;
    public final int bgMidColor;
    public final int bgBottomColor;
    public final int scrimTopColor;
    public final int scrimBottomColor;

    // 真·液态玻璃核心参数 (1:1 对齐 CSS: tint / edge / specular / blur / saturate)
    public final int glassTintColor;
    public final int sheetTintColor;
    public final int glassEdgeColor;
    public final int glassSpecularColor;
    public final int glassBlurRadius;
    public final float glassSaturation;

    // 输入框、分割线与主按钮色板
    public final int inputBgColor;
    public final int inputStrokeColor;
    public final int dividerColor;
    public final int dangerColor;
    public final int primaryStartColor;
    public final int primaryEndColor;
    public final int primaryStrokeColor;
    public final int primaryIconColor;

    // 文字与底部栏色板
    public final int textPrimary;
    public final int textSecondary;
    public final int textHint;
    public final int accentTextColor;
    public final int linkTextColor;
    public final int bottomIconColor;
    public final int bottomLabelColor;
    public final int textShadowColor;
    public final boolean tintCustomIcons;

    // 几何尺寸 (dp)
    public final float cardRadiusDp;
    public final float inputRadiusDp;
    public final float actionBtnSizeDp;

    // 统一按场景/Key 解析背景图与自定义图标
    public final ThemeAssetResolver assets;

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
        this.glassTintColor = b.glassTintColor;
        this.sheetTintColor = b.hasSheetTintColor ? b.sheetTintColor : b.glassTintColor;
        this.glassEdgeColor = b.glassEdgeColor;
        this.glassSpecularColor = b.glassSpecularColor;
        this.glassBlurRadius = b.glassBlurRadius;
        this.glassSaturation = b.glassSaturation;
        this.inputBgColor = b.inputBgColor;
        this.inputStrokeColor = b.inputStrokeColor;
        this.dividerColor = b.dividerColor;
        this.dangerColor = b.dangerColor;
        this.primaryStartColor = b.primaryStartColor;
        this.primaryEndColor = b.primaryEndColor;
        this.primaryStrokeColor = b.primaryStrokeColor;
        this.primaryIconColor = b.primaryIconColor;
        this.textPrimary = b.textPrimary;
        this.textSecondary = b.textSecondary;
        this.textHint = b.textHint;
        this.accentTextColor = b.accentTextColor;
        this.linkTextColor = b.hasLinkTextColor ? b.linkTextColor : b.accentTextColor;
        this.bottomIconColor = b.bottomIconColor;
        this.bottomLabelColor = b.bottomLabelColor;
        this.textShadowColor = b.textShadowColor;
        this.tintCustomIcons = b.tintCustomIcons;
        this.cardRadiusDp = b.cardRadiusDp;
        this.inputRadiusDp = b.inputRadiusDp;
        this.actionBtnSizeDp = b.actionBtnSizeDp;
        this.assets = b.assets != null
                ? b.assets
                : (b.isExternal
                    ? ThemeAssetResolver.forExternal(b.id, null, b.isNight)
                    : ThemeAssetResolver.forBuiltin(b.id, b.isNight));
    }

    public ThemeAssetResolver.BgSource resolveBackground(Context ctx, String sceneKey, boolean isLandscape) {
        return assets.resolveBackground(ctx, sceneKey, isLandscape);
    }

    public boolean hasSceneBackground(String sceneKey) {
        return assets != null && assets.hasSceneBackground(sceneKey);
    }

    public Bitmap resolveIcon(Context ctx, String iconKey, int maxPx) {
        return assets.resolveIcon(ctx, iconKey, maxPx);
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

        int glassTintColor;
        int sheetTintColor;
        boolean hasSheetTintColor = false;
        int glassEdgeColor;
        int glassSpecularColor;
        int glassBlurRadius = 5;
        float glassSaturation = 1.60f;

        int inputBgColor;
        int inputStrokeColor;
        int dividerColor;
        int dangerColor;
        int primaryStartColor;
        int primaryEndColor;
        int primaryStrokeColor;
        int primaryIconColor = Color.WHITE;

        int textPrimary;
        int textSecondary;
        int textHint;
        int accentTextColor;
        int linkTextColor;
        boolean hasLinkTextColor = false;
        int bottomIconColor;
        int bottomLabelColor;
        int textShadowColor;
        boolean tintCustomIcons = false;

        float cardRadiusDp = 22f;
        float inputRadiusDp = 16f;
        float actionBtnSizeDp = 64f;

        ThemeAssetResolver assets;

        Builder(String id, String name, boolean isNight) {
            this.id = id;
            this.name = name;
            this.isNight = isNight;
            applyDefaultPalette(isNight);
        }

        private void applyDefaultPalette(boolean night) {
            dangerColor = Color.parseColor("#FFFF453A");
            if (night) {
                bgTopColor = Color.parseColor("#18233A");
                bgMidColor = Color.parseColor("#1E2C47");
                bgBottomColor = Color.parseColor("#121A2C");
                scrimTopColor = Color.parseColor("#0D0D172B");
                scrimBottomColor = Color.parseColor("#6E0F182B");

                // 对齐暗色 CSS 液态玻璃规范: tint 32%, edge 18%, specular 30%
                glassTintColor = Color.argb(82, 20, 20, 24);
                glassEdgeColor = Color.argb(46, 255, 255, 255);
                glassSpecularColor = Color.argb(77, 255, 255, 255);

                inputBgColor = Color.parseColor("#47131D30");
                inputStrokeColor = Color.parseColor("#38FFFFFF");
                dividerColor = Color.argb(68, 255, 255, 255);
                primaryStartColor = Color.parseColor("#5858B2FF");
                primaryEndColor = Color.parseColor("#588C82FF");
                primaryStrokeColor = Color.parseColor("#88FFFFFF");

                textPrimary = Color.parseColor("#FFF6FAFF");
                textSecondary = Color.parseColor("#FFE2ECFA");
                textHint = Color.parseColor("#FFC2D1E8");
                accentTextColor = Color.parseColor("#FFA6D8FF");
                bottomIconColor = Color.parseColor("#F5FFFFFF");
                bottomLabelColor = Color.parseColor("#F5FFFFFF");
                textShadowColor = Color.parseColor("#B0000000");
            } else {
                bgTopColor = Color.parseColor("#CFE4FF");
                bgMidColor = Color.parseColor("#EAF2FF");
                bgBottomColor = Color.parseColor("#F8FBFF");
                scrimTopColor = Color.parseColor("#08FFFFFF");
                scrimBottomColor = Color.parseColor("#52EDF4FF");

                // 对齐浅色液态玻璃：适当抬升柔白基底保证暗区壁纸上文字清晰，同时保持通透
                glassTintColor = Color.argb(72, 255, 255, 255);
                glassEdgeColor = Color.argb(120, 255, 255, 255);
                glassSpecularColor = Color.argb(156, 255, 255, 255);

                inputBgColor = Color.parseColor("#6EEFF6FF");
                inputStrokeColor = Color.parseColor("#78FFFFFF");
                dividerColor = Color.argb(42, 24, 34, 52);
                primaryStartColor = Color.parseColor("#6652A4FF");
                primaryEndColor = Color.parseColor("#667E8EFF");
                primaryStrokeColor = Color.parseColor("#CCFFFFFF");

                textPrimary = Color.parseColor("#FF182438");
                textSecondary = Color.parseColor("#FF2B3E59");
                textHint = Color.parseColor("#FF5C7294");
                accentTextColor = Color.parseColor("#FF408CFF");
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
        public Builder glassStyle(int tint, int edge, int specular, int blurRadius, float saturation) {
            this.glassTintColor = tint;
            this.glassEdgeColor = edge;
            this.glassSpecularColor = specular;
            this.glassBlurRadius = blurRadius;
            this.glassSaturation = saturation;
            return this;
        }
        public Builder sheetTintColor(int tint) {
            this.sheetTintColor = tint;
            this.hasSheetTintColor = true;
            return this;
        }
        public Builder inputColors(int bg, int stroke) {
            this.inputBgColor = bg; this.inputStrokeColor = stroke; return this;
        }
        public Builder dividerColor(int color) {
            this.dividerColor = color;
            return this;
        }
        public Builder dangerColor(int color) {
            this.dangerColor = color;
            return this;
        }
        public Builder primaryColors(int start, int end, int stroke, int iconColor) {
            this.primaryStartColor = start;
            this.primaryEndColor = end;
            this.primaryStrokeColor = stroke;
            this.primaryIconColor = iconColor;
            return this;
        }
        public Builder textColors(int primary, int secondary, int hint, int accent) {
            this.textPrimary = primary; this.textSecondary = secondary; this.textHint = hint; this.accentTextColor = accent; return this;
        }
        public Builder linkTextColor(int color) {
            this.linkTextColor = color;
            this.hasLinkTextColor = true;
            return this;
        }
        public Builder bottomColors(int iconColor, int labelColor, int shadowColor) {
            this.bottomIconColor = iconColor; this.bottomLabelColor = labelColor; this.textShadowColor = shadowColor; return this;
        }
        public Builder tintCustomIcons(boolean tint) { this.tintCustomIcons = tint; return this; }
        public Builder radii(float cardDp, float inputDp, float btnSizeDp) {
            this.cardRadiusDp = cardDp; this.inputRadiusDp = inputDp; this.actionBtnSizeDp = btnSizeDp; return this;
        }
        public Builder assets(ThemeAssetResolver resolver) { this.assets = resolver; return this; }
        public UiTheme build() { return new UiTheme(this); }
    }
}