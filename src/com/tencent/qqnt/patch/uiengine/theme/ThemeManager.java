package com.tencent.qqnt.patch.uiengine.theme;

import android.content.Context;
import android.graphics.Color;

import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.qqnt.patch.util.PatchAssetHelper;
import com.tencent.qqnt.patch.util.StorageHelper;
import com.tencent.qqnt.patch.util.ThemeHelper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 主题管理器：内置预设 + 自动探测包内默认横竖屏背景图 + 外部 /zzz/themes/<name>/ 热加载
 */
public final class ThemeManager {

    private static final String TAG = "ThemeManager";
    private static final String KEY_ACTIVE_THEME = "zzz_custom_ui_theme_id";

    public static final String BUILTIN_GLACIER = "builtin_glacier";
    public static final String BUILTIN_SAKURA = "builtin_sakura";
    public static final String BUILTIN_NIGHTFALL = "builtin_nightfall";
    private static final String EXTERNAL_PREFIX = "ext:";

    private static final AtomicInteger sThemeVersion = new AtomicInteger(1);
    private static volatile boolean sBuiltinAssetsProbed = false;
    private static volatile String sDefaultPortraitAsset = null;
    private static volatile String sDefaultLandscapeAsset = null;

    private ThemeManager() {}

    public static final class ThemeOption {
        public final String id;
        public final String name;
        public final String desc;
        public final boolean isExternal;

        public ThemeOption(String id, String name, String desc, boolean isExternal) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.isExternal = isExternal;
        }
    }

    public static int getVersion() {
        return sThemeVersion.get();
    }

    public static void notifyChanged() {
        sThemeVersion.incrementAndGet();
    }

    public static String getSelectedThemeId() {
        String id = ConfigManager.getString(KEY_ACTIVE_THEME, BUILTIN_GLACIER);
        return (id == null || id.trim().isEmpty()) ? BUILTIN_GLACIER : id.trim();
    }

    public static void setSelectedThemeId(String themeId) {
        String target = (themeId == null || themeId.trim().isEmpty()) ? BUILTIN_GLACIER : themeId.trim();
        ConfigManager.setString(KEY_ACTIVE_THEME, target);
        notifyChanged();
    }

    public static File getThemesRootDir(Context context, boolean autoCreate) {
        return StorageHelper.getZzzSubDir(context, "themes", autoCreate);
    }

    public static List<ThemeOption> listAvailableThemes(Context context) {
        List<ThemeOption> list = new ArrayList<>();
        list.add(new ThemeOption(BUILTIN_GLACIER, "冰川蓝 (内置)", "通透蓝白玻璃风，适配横竖屏双背景与日夜模式", false));
        list.add(new ThemeOption(BUILTIN_SAKURA, "樱落粉 (内置)", "柔和樱粉淡紫玻璃风，适配日夜模式", false));
        list.add(new ThemeOption(BUILTIN_NIGHTFALL, "星夜紫 (内置)", "低饱和柔雾暗紫，深色沉浸观感", false));

        File root = getThemesRootDir(context, false);
        if (root != null && root.exists() && root.isDirectory()) {
            File[] dirs = root.listFiles();
            if (dirs != null) {
                Arrays.sort(dirs, Comparator.comparing(File::getName));
                for (File dir : dirs) {
                    if (dir == null || !dir.isDirectory() || dir.getName().startsWith(".")) continue;
                    String folderName = dir.getName();
                    File jsonFile = new File(dir, "theme.json");
                    File pBg = findLoginPortraitFile(dir, false);
                    File lBg = findLoginLandscapeFile(dir, false);
                    if (!jsonFile.exists() && pBg == null && lBg == null) {
                        continue;
                    }
                    String displayName = folderName;
                    String desc = (pBg != null || lBg != null) ? "外部主题包 (含自定义背景图)" : "外部主题包 (配色配置)";
                    if (jsonFile.isFile()) {
                        JSONObject obj = readJsonSafe(jsonFile);
                        if (obj != null) {
                            String n = obj.optString("name", "").trim();
                            String d = obj.optString("description", "").trim();
                            if (!n.isEmpty()) displayName = n;
                            if (!d.isEmpty()) desc = d;
                        }
                    }
                    list.add(new ThemeOption(EXTERNAL_PREFIX + folderName, displayName + " (外部)", desc, true));
                }
            }
        }
        return list;
    }

    public static String getCurrentThemeName(Context context) {
        String id = getSelectedThemeId();
        for (ThemeOption opt : listAvailableThemes(context)) {
            if (opt.id.equals(id)) {
                return opt.name;
            }
        }
        return "冰川蓝 (内置)";
    }

    public static UiTheme loadActiveTheme(Context context) {
        ensureBuiltinAssetsProbed(context);
        boolean isNight = isNightModeSafe();
        String id = getSelectedThemeId();

        if (id.startsWith(EXTERNAL_PREFIX)) {
            String dirName = id.substring(EXTERNAL_PREFIX.length());
            File themeDir = new File(getThemesRootDir(context, false), dirName);
            if (themeDir.exists() && themeDir.isDirectory()) {
                UiTheme ext = loadExternalTheme(themeDir, dirName, isNight);
                if (ext != null) return ext;
            }
        }
        return buildBuiltinTheme(id, isNight);
    }

    public static boolean createSampleTheme(Context context) {
        try {
            File root = getThemesRootDir(context, true);
            File sampleDir = new File(root, "示例主题");
            if (!sampleDir.exists() && !sampleDir.mkdirs()) {
                return false;
            }
            File jsonFile = new File(sampleDir, "theme.json");
            String template = "{\n"
                    + "  \"version\": 1,\n"
                    + "  \"name\": \"示例二次元主题\",\n"
                    + "  \"description\": \"放入 bg_login_portrait.jpg (竖屏) 与 bg_login_landscape.jpg (横屏) 即可生效\",\n"
                    + "  \"card_radius_dp\": 24,\n"
                    + "  \"input_radius_dp\": 16,\n"
                    + "  \"day\": {\n"
                    + "    \"card_bg\": \"#78FFFFFF\",\n"
                    + "    \"input_bg\": \"#72F4F8FF\",\n"
                    + "    \"primary_start\": \"#704E9BFF\",\n"
                    + "    \"primary_end\": \"#707B8BFF\",\n"
                    + "    \"accent_text\": \"#FF2A6CE8\"\n"
                    + "  },\n"
                    + "  \"night\": {\n"
                    + "    \"card_bg\": \"#66162034\",\n"
                    + "    \"input_bg\": \"#5424324D\",\n"
                    + "    \"primary_start\": \"#7356A8FF\",\n"
                    + "    \"primary_end\": \"#738A7BFF\",\n"
                    + "    \"accent_text\": \"#FF99D0FF\"\n"
                    + "  }\n"
                    + "}\n";
            try (FileOutputStream fos = new FileOutputStream(jsonFile, false);
                 OutputStreamWriter osw = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                osw.write(template);
                osw.flush();
            }
            return true;
        } catch (Throwable t) {
            PLog.e(TAG, "生成示例主题失败", t);
            return false;
        }
    }

    private static UiTheme buildBuiltinTheme(String id, boolean isNight) {
        if (BUILTIN_SAKURA.equals(id)) {
            UiTheme.Builder b = UiTheme.builder(BUILTIN_SAKURA, "樱落粉", isNight)
                    .description("柔和樱粉淡紫玻璃风")
                    .loginBgAssets(sDefaultPortraitAsset, sDefaultLandscapeAsset);
            if (isNight) {
                b.bgColors(Color.parseColor("#24172B"), Color.parseColor("#1B1424"), Color.parseColor("#110E18"))
                        .scrimColors(Color.parseColor("#14120D1A"), Color.parseColor("#78110E18"))
                        .cardColors(Color.parseColor("#66241A2E"), Color.parseColor("#4DFFD6E8"))
                        .inputColors(Color.parseColor("#54322340"), Color.parseColor("#38FFD6E8"), Color.parseColor("#99FF8EC0"))
                        .primaryColors(Color.parseColor("#75FF6EA6"), Color.parseColor("#75A67CFF"), Color.parseColor("#38FFFFFF"), Color.parseColor("#8CFFE2F0"))
                        .textColors(Color.parseColor("#FFFFF5F9"), Color.parseColor("#FFE0CBE0"), Color.parseColor("#FFC1A8C5"), Color.parseColor("#FFFF9CC8"))
                        .pillColors(Color.parseColor("#47241A2E"), Color.parseColor("#55FFD6E8"))
                        .bottomBarColors(Color.parseColor("#42241A2E"), Color.parseColor("#66FFD6E8"), Color.parseColor("#F2FFF5FA"), Color.parseColor("#F2FFF5FA"));
            } else {
                b.bgColors(Color.parseColor("#FFE4F0"), Color.parseColor("#F9F1FF"), Color.parseColor("#FFFFFF"))
                        .scrimColors(Color.parseColor("#0AFFFFFF"), Color.parseColor("#5EFFFAF2"))
                        .cardColors(Color.parseColor("#7AFFFFFF"), Color.parseColor("#B8FFE3EE"))
                        .inputColors(Color.parseColor("#72FCF0F6"), Color.parseColor("#99FFFFFF"), Color.parseColor("#AAFF6EA6"))
                        .primaryColors(Color.parseColor("#70FF6EA6"), Color.parseColor("#70FF9A8B"), Color.parseColor("#45FFFFFF"), Color.parseColor("#CCFFFFFF"))
                        .textColors(Color.parseColor("#FF2A1D2B"), Color.parseColor("#FF634E63"), Color.parseColor("#FF8F778E"), Color.parseColor("#FFE6538E"))
                        .pillColors(Color.parseColor("#5CFFFFFF"), Color.parseColor("#B8FAD2E3"))
                        .bottomBarColors(Color.parseColor("#54FFFFFF"), Color.parseColor("#B8FAD2E3"), Color.parseColor("#FF3B243B"), Color.parseColor("#FF2E1B2E"));
            }
            return b.build();
        }

        if (BUILTIN_NIGHTFALL.equals(id)) {
            return UiTheme.builder(BUILTIN_NIGHTFALL, "星夜紫", true)
                    .description("低饱和柔雾暗紫")
                    .loginBgAssets(sDefaultPortraitAsset, sDefaultLandscapeAsset)
                    .bgColors(Color.parseColor("#1A1733"), Color.parseColor("#141326"), Color.parseColor("#0C0D18"))
                    .scrimColors(Color.parseColor("#180C0D18"), Color.parseColor("#850C0D18"))
                    .cardColors(Color.parseColor("#661B1B30"), Color.parseColor("#4DB6B8FF"))
                    .inputColors(Color.parseColor("#54272745"), Color.parseColor("#38B6B8FF"), Color.parseColor("#998B8BFF"))
                    .primaryColors(Color.parseColor("#757B78FF"), Color.parseColor("#7558B8FF"), Color.parseColor("#38FFFFFF"), Color.parseColor("#8CD0D2FF"))
                    .textColors(Color.parseColor("#FFF2F3FF"), Color.parseColor("#FFC2C6E5"), Color.parseColor("#FF9EA3C9"), Color.parseColor("#FFA6ABFF"))
                    .pillColors(Color.parseColor("#471B1B30"), Color.parseColor("#55B6B8FF"))
                    .bottomBarColors(Color.parseColor("#421B1B30"), Color.parseColor("#66B6B8FF"), Color.parseColor("#F2F2F3FF"), Color.parseColor("#F2F2F3FF"))
                    .build();
        }

        return UiTheme.builder(BUILTIN_GLACIER, "冰川蓝", isNight)
                .description("通透蓝白玻璃风")
                .loginBgAssets(sDefaultPortraitAsset, sDefaultLandscapeAsset)
                .build();
    }

    private static UiTheme loadExternalTheme(File themeDir, String dirName, boolean isNight) {
        try {
            JSONObject root = readJsonSafe(new File(themeDir, "theme.json"));
            String name = (root != null && !root.optString("name", "").trim().isEmpty())
                    ? root.optString("name").trim()
                    : dirName;
            String desc = root != null ? root.optString("description", "") : "";

            UiTheme.Builder b = UiTheme.builder(EXTERNAL_PREFIX + dirName, name, isNight)
                    .description(desc)
                    .external(true)
                    .loginBgAssets(sDefaultPortraitAsset, sDefaultLandscapeAsset);

            File pFile = findLoginPortraitFile(themeDir, isNight);
            File lFile = findLoginLandscapeFile(themeDir, isNight);
            b.loginBgFiles(pFile, lFile);

            File logoFile = findLoginLogoFile(themeDir);
            if (logoFile != null) {
                b.loginLogoFile(logoFile);
            }

            if (root != null) {
                float cardR = (float) root.optDouble("card_radius_dp", 24.0);
                float inputR = (float) root.optDouble("input_radius_dp", 16.0);
                float btnSize = (float) root.optDouble("action_btn_size_dp", 64.0);
                b.radii(clamp(cardR, 8f, 36f), clamp(inputR, 6f, 28f), clamp(btnSize, 52f, 76f));

                JSONObject palette = root.optJSONObject(isNight ? "night" : "day");
                if (palette == null) {
                    palette = root.optJSONObject(isNight ? "day" : "night");
                }
                if (palette != null) {
                    applyJsonPalette(b, palette, isNight);
                }
            }
            return b.build();
        } catch (Throwable t) {
            PLog.w(TAG, "加载外部主题 [" + dirName + "] 失败，回退默认主题: " + t.getMessage());
            return null;
        }
    }

    private static void applyJsonPalette(UiTheme.Builder b, JSONObject p, boolean isNight) {
        UiTheme def = UiTheme.builder("tmp", "tmp", isNight).build();
        b.bgColors(
                UiTheme.parseColorSafe(p.optString("bg_top", ""), def.bgTopColor),
                UiTheme.parseColorSafe(p.optString("bg_mid", ""), def.bgMidColor),
                UiTheme.parseColorSafe(p.optString("bg_bottom", ""), def.bgBottomColor)
        );
        b.scrimColors(
                UiTheme.parseColorSafe(p.optString("scrim_top", ""), def.scrimTopColor),
                UiTheme.parseColorSafe(p.optString("scrim_bottom", ""), def.scrimBottomColor)
        );
        b.cardColors(
                UiTheme.parseColorSafe(p.optString("card_bg", ""), def.cardBgColor),
                UiTheme.parseColorSafe(p.optString("card_stroke", ""), def.cardStrokeColor)
        );
        b.inputColors(
                UiTheme.parseColorSafe(p.optString("input_bg", ""), def.inputBgColor),
                UiTheme.parseColorSafe(p.optString("input_stroke", ""), def.inputStrokeColor),
                UiTheme.parseColorSafe(p.optString("input_focus_stroke", ""), def.inputFocusStrokeColor)
        );
        int pStart = UiTheme.parseColorSafe(p.optString("primary_start", ""), def.primaryStartColor);
        int pEnd = UiTheme.parseColorSafe(p.optString("primary_end", ""), def.primaryEndColor);
        int pDis = UiTheme.parseColorSafe(p.optString("primary_disabled", ""), def.primaryDisabledColor);
        int pStroke = UiTheme.parseColorSafe(p.optString("primary_stroke", ""), def.primaryStrokeColor);
        b.primaryColors(pStart, pEnd, pDis, pStroke);

        b.textColors(
                UiTheme.parseColorSafe(p.optString("text_primary", ""), def.textPrimary),
                UiTheme.parseColorSafe(p.optString("text_secondary", ""), def.textSecondary),
                UiTheme.parseColorSafe(p.optString("text_hint", ""), def.textHint),
                UiTheme.parseColorSafe(p.optString("accent_text", ""), def.accentTextColor)
        );
        b.pillColors(
                UiTheme.parseColorSafe(p.optString("pill_bg", ""), def.pillBgColor),
                UiTheme.parseColorSafe(p.optString("pill_stroke", ""), def.pillStrokeColor)
        );
        b.bottomBarColors(
                UiTheme.parseColorSafe(p.optString("bottom_circle_bg", ""), def.bottomCircleBgColor),
                UiTheme.parseColorSafe(p.optString("bottom_circle_stroke", ""), def.bottomCircleStrokeColor),
                UiTheme.parseColorSafe(p.optString("bottom_icon", ""), def.bottomIconColor),
                UiTheme.parseColorSafe(p.optString("bottom_label", ""), def.bottomLabelColor)
        );
    }

    private static synchronized void ensureBuiltinAssetsProbed(Context ctx) {
        if (sBuiltinAssetsProbed || ctx == null) return;
        sBuiltinAssetsProbed = true;
        sDefaultPortraitAsset = probeFirstAsset(ctx, new String[]{
                "themes/default/bg_login_portrait.webp",
                "themes/default/bg_login_portrait.png",
                "themes/default/bg_login_portrait.jpg",
                "themes/default/bg_login.webp",
                "themes/default/bg_login.png",
                "themes/default/bg_login.jpg"
        });
        sDefaultLandscapeAsset = probeFirstAsset(ctx, new String[]{
                "themes/default/bg_login_landscape.webp",
                "themes/default/bg_login_landscape.png",
                "themes/default/bg_login_landscape.jpg"
        });
    }

    private static String probeFirstAsset(Context ctx, String[] candidates) {
        for (String path : candidates) {
            try (InputStream is = PatchAssetHelper.openStream(ctx, path)) {
                if (is != null) {
                    return path;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static File findLoginPortraitFile(File dir, boolean isNight) {
        String[] names = isNight
                ? new String[]{
                        "bg_login_portrait_night.webp", "bg_login_portrait_night.png", "bg_login_portrait_night.jpg",
                        "bg_login_night.webp", "bg_login_night.png", "bg_login_night.jpg",
                        "bg_login_portrait.webp", "bg_login_portrait.png", "bg_login_portrait.jpg",
                        "bg_login.webp", "bg_login.png", "bg_login.jpg"}
                : new String[]{
                        "bg_login_portrait.webp", "bg_login_portrait.png", "bg_login_portrait.jpg",
                        "bg_login.webp", "bg_login.png", "bg_login.jpg",
                        "bg_login_portrait_night.webp", "bg_login_portrait_night.png", "bg_login_portrait_night.jpg"};
        return findFirstFile(dir, names);
    }

    private static File findLoginLandscapeFile(File dir, boolean isNight) {
        String[] names = isNight
                ? new String[]{
                        "bg_login_landscape_night.webp", "bg_login_landscape_night.png", "bg_login_landscape_night.jpg",
                        "bg_login_landscape.webp", "bg_login_landscape.png", "bg_login_landscape.jpg"}
                : new String[]{
                        "bg_login_landscape.webp", "bg_login_landscape.png", "bg_login_landscape.jpg",
                        "bg_login_landscape_night.webp", "bg_login_landscape_night.png", "bg_login_landscape_night.jpg"};
        return findFirstFile(dir, names);
    }

    private static File findLoginLogoFile(File dir) {
        return findFirstFile(dir, new String[]{
                "login_logo.webp", "login_logo.png", "login_logo.jpg",
                "logo.webp", "logo.png", "logo.jpg"
        });
    }

    private static File findFirstFile(File dir, String[] names) {
        if (dir == null || !dir.isDirectory()) return null;
        for (String name : names) {
            File f = new File(dir, name);
            if (f.isFile() && f.length() > 0) {
                return f;
            }
        }
        return null;
    }

    private static JSONObject readJsonSafe(File f) {
        if (f == null || !f.isFile() || f.length() == 0 || f.length() > 512 * 1024) return null;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            String raw = sb.toString().trim();
            if (raw.startsWith("\uFEFF")) raw = raw.substring(1).trim();
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isNightModeSafe() {
        try {
            return ThemeHelper.isNightMode();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }
}