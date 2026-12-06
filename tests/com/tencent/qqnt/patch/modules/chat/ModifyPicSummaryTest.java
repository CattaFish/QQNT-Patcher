package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.content.res.Resources;

import com.tencent.qqnt.kernel.nativeinterface.MarketFaceElement;
import com.tencent.qqnt.kernel.nativeinterface.MsgElement;
import com.tencent.qqnt.kernel.nativeinterface.PicElement;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.config.FeatureConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ModifyPicSummaryTest {

    private static MockSharedPreferences sPrefs;

    public static void main(String[] args) throws Exception {
        MockContext ctx = new MockContext();
        sPrefs = ctx.getOrCreatePrefs("zzz_patcher_config");
        AppContext.init(ctx);
        FeatureConfig.ensureLoaded();

        testDefaultAndLegacyMigration();
        testModeIsolationAndSwitching();
        testLocalDictionaryInjectionAndErrors();
        testTruncationAndEmptyFixedState();

        System.out.println("PASS: ModifyPicSummaryTest (all scenarios passed)");
    }

    private static void resetConfig() {
        sPrefs.edit().clear().commit();
        ConfigManager.setPicSummaryMode("");
        ConfigManager.setPicSummaryFixedText("");
        ConfigManager.setPicSummaryLocalPath("");
        ConfigManager.setPicSummaryApiUrl("");
        ConfigManager.setPicSummaryUrl("");
        ConfigManager.setPicSummaryKey("");
        ConfigManager.setPicSummaryUseLocal(false);
        ModifyPicSummaryModule module = new ModifyPicSummaryModule();
        module.setEnabled(false);
        module.onConfigReload();
    }

    private static void testDefaultAndLegacyMigration() {
        resetConfig();
        ModifyPicSummaryModule module = new ModifyPicSummaryModule();
        assertTrue(!module.defaultEnabled(), "defaultEnabled must be false");
        assertEquals(ModifyPicSummaryModule.MODE_FIXED, ModifyPicSummaryModule.resolveMode(), "default mode should be fixed");
        assertEquals("自定义发送图片与大表情的外显文本", module.getSubName(), "disabled subName");

        // 模拟旧版用户：写了固定文本后误触开启本地词库模式
        ConfigManager.setPicSummaryMode("");
        ConfigManager.setPicSummaryUrl("固定外显文案");
        ConfigManager.setPicSummaryUseLocal(true);
        module.setEnabled(true);
        module.onConfigReload();

        assertEquals(ModifyPicSummaryModule.MODE_LOCAL, ModifyPicSummaryModule.resolveMode(), "legacy local flag should resolve to MODE_LOCAL");
        assertEquals("固定外显文案", ModifyPicSummaryModule.getEffectiveFixedText(), "legacy fixed text should be rescued");
        assertEquals("", ModifyPicSummaryModule.getEffectiveLocalPath(), "non-.txt legacy text must not be treated as local path");
        assertTrue(module.getSubName().contains("[未生效]"), "subName must clearly indicate unconfigured/missing local dict");

        // 模拟旧版 HTTP API 用户迁移
        resetConfig();
        ConfigManager.setPicSummaryUrl("https://v1.hitokoto.cn");
        ConfigManager.setPicSummaryKey("hitokoto");
        ConfigManager.setPicSummaryUseLocal(false);
        assertEquals(ModifyPicSummaryModule.MODE_API, ModifyPicSummaryModule.resolveMode(), "legacy http url should resolve to MODE_API");
        assertEquals("https://v1.hitokoto.cn", ModifyPicSummaryModule.getEffectiveApiUrl(), "legacy api url should migrate");
    }

    private static void testModeIsolationAndSwitching() {
        resetConfig();
        ModifyPicSummaryModule module = new ModifyPicSummaryModule();
        module.setEnabled(true);

        ConfigManager.setPicSummaryMode("fixed");
        ConfigManager.setPicSummaryFixedText("猫猫照片");
        ConfigManager.setPicSummaryApiUrl("https://api.example.com/text");
        module.onConfigReload();

        assertEquals("[固定文本] 猫猫照片", module.getSubName(), "fixed mode subName");
        assertEquals("https://api.example.com/text", ModifyPicSummaryModule.getEffectiveApiUrl(), "api url remains preserved");

        ArrayList<MsgElement> elements = createPicAndFaceElements();
        module.onSendMsg(elements);
        assertEquals("猫猫照片", elements.get(0).picElement.summary, "pic summary injected");
        assertEquals("猫猫照片", elements.get(1).marketFaceElement.faceName, "marketFace faceName injected");
    }

    private static void testLocalDictionaryInjectionAndErrors() throws Exception {
        resetConfig();
        File tmpDir = Files.createTempDirectory("pic_summary_test").toFile();
        tmpDir.deleteOnExit();
        File dictFile = new File(tmpDir, "words.txt");
        try (FileOutputStream fos = new FileOutputStream(dictFile)) {
            fos.write("\uFEFF第一条外显\n\n第二条外显\n".getBytes(StandardCharsets.UTF_8));
        }
        dictFile.deleteOnExit();

        ModifyPicSummaryModule module = new ModifyPicSummaryModule();
        module.setEnabled(true);
        ConfigManager.setPicSummaryMode("local");
        ConfigManager.setPicSummaryLocalPath(dictFile.getAbsolutePath());
        module.onConfigReload();

        assertTrue(module.getSubName().startsWith("[本地词库·words.txt] "), "local mode subName should include file name: " + module.getSubName());
        ArrayList<MsgElement> elements = createPicAndFaceElements();
        module.onSendMsg(elements);
        String injected = elements.get(0).picElement.summary;
        assertTrue("第一条外显".equals(injected) || "第二条外显".equals(injected), "unexpected injected line: " + injected);

        // 不存在的路径应明确提示未生效，且不沿用旧缓存
        ConfigManager.setPicSummaryLocalPath(new File(tmpDir, "missing.txt").getAbsolutePath());
        module.onConfigReload();
        assertTrue(module.getSubName().contains("[未生效]"), "missing local file should report inactive: " + module.getSubName());
        ArrayList<MsgElement> elements2 = createPicAndFaceElements();
        module.onSendMsg(elements2);
        assertEquals(null, elements2.get(0).picElement.summary, "missing dict must not inject stale summary");
    }

    private static void testTruncationAndEmptyFixedState() {
        String longText = "012345678901234567890123456789EXTRA";
        assertEquals("012345678901234567890123456789", ModifyPicSummaryModule.truncateSummary(longText), "truncate at 30 chars");

        resetConfig();
        ModifyPicSummaryModule module = new ModifyPicSummaryModule();
        module.setEnabled(true);
        ConfigManager.setPicSummaryMode("fixed");
        ConfigManager.setPicSummaryFixedText("");
        module.onConfigReload();
        assertTrue(module.getSubName().contains("[未生效]"), "empty fixed text must show inactive hint: " + module.getSubName());
    }

    private static ArrayList<MsgElement> createPicAndFaceElements() {
        ArrayList<MsgElement> list = new ArrayList<>();
        MsgElement picMsg = new MsgElement();
        picMsg.picElement = new PicElement();
        list.add(picMsg);

        MsgElement faceMsg = new MsgElement();
        faceMsg.marketFaceElement = new MarketFaceElement();
        list.add(faceMsg);
        return list;
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERT FAILED: " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("ASSERT FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void assertEquals(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("ASSERT FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static final class MockContext extends Context {
        private final Map<String, MockSharedPreferences> prefs = new ConcurrentHashMap<>();

        MockSharedPreferences getOrCreatePrefs(String name) {
            return prefs.computeIfAbsent(name, k -> new MockSharedPreferences());
        }

        @Override public Context getApplicationContext() { return this; }
        @Override public String getPackageName() { return "com.tencent.mobileqq"; }
        @Override public ClassLoader getClassLoader() { return MockContext.class.getClassLoader(); }
        @Override public AssetManager getAssets() { return null; }
        @Override public Resources getResources() { return null; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) { return getOrCreatePrefs(name); }
    }

    private static final class MockSharedPreferences implements SharedPreferences {
        private final Map<String, Object> map = new ConcurrentHashMap<>();

        @Override public Map<String, ?> getAll() { return new HashMap<>(map); }
        @Override public String getString(String key, String defValue) {
            Object v = map.get(key);
            return (v instanceof String) ? (String) v : defValue;
        }
        @Override @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = map.get(key);
            return (v instanceof Set) ? (Set<String>) v : defValues;
        }
        @Override public int getInt(String key, int defValue) {
            Object v = map.get(key);
            return (v instanceof Integer) ? (Integer) v : defValue;
        }
        @Override public long getLong(String key, long defValue) {
            Object v = map.get(key);
            return (v instanceof Long) ? (Long) v : defValue;
        }
        @Override public float getFloat(String key, float defValue) {
            Object v = map.get(key);
            return (v instanceof Float) ? (Float) v : defValue;
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            Object v = map.get(key);
            return (v instanceof Boolean) ? (Boolean) v : defValue;
        }
        @Override public boolean contains(String key) { return map.containsKey(key); }
        @Override public Editor edit() { return new MockEditor(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}

        private final class MockEditor implements Editor {
            private final Map<String, Object> pending = new HashMap<>();
            private final Set<String> removals = new HashSet<>();
            private boolean clear = false;

            @Override public Editor putString(String k, String v) { pending.put(k, v); return this; }
            @Override public Editor putStringSet(String k, Set<String> v) { pending.put(k, v); return this; }
            @Override public Editor putInt(String k, int v) { pending.put(k, v); return this; }
            @Override public Editor putLong(String k, long v) { pending.put(k, v); return this; }
            @Override public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
            @Override public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
            @Override public Editor remove(String k) { removals.add(k); return this; }
            @Override public Editor clear() { clear = true; return this; }
            @Override public boolean commit() { apply(); return true; }
            @Override public void apply() {
                if (clear) map.clear();
                for (String k : removals) map.remove(k);
                for (Map.Entry<String, Object> e : pending.entrySet()) {
                    if (e.getValue() == null) map.remove(e.getKey());
                    else map.put(e.getKey(), e.getValue());
                }
            }
        }
    }
}
