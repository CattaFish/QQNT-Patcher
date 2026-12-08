package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.content.res.Resources;

import com.tencent.mobileqq.data.MessageRecord;
import com.tencent.mobileqq.emoticonview.EmoticonInfo;
import com.tencent.mobileqq.utils.ShareActionSheetBuilder;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.config.FeatureConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Offline unit tests for {@link EmotionSaveModule}.
 */
public class EmotionSaveModuleTest {

    private static MockSharedPreferences sPrefs;

    // Minimal valid 1x1 PNG bytes
    private static final byte[] TINY_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4,
            (byte) 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, (byte) 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, (byte) 0xB4, 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, (byte) 0xAE,
            0x42, 0x60, (byte) 0x82
    };

    public static void main(String[] args) {
        try {
            MockContext ctx = new MockContext();
            sPrefs = ctx.getOrCreatePrefs("zzz_patcher_config");
            AppContext.init(ctx);
            FeatureConfig.ensureLoaded();

            testDefaultDisabledAndSwitchFilters();
            testSharePanelSceneInjectionAndLegacyAction();
            testChatVsFavoritePreviewRouting();
            testNewSharePanelMarketFaceAndNativeSplit();
            testEsFavBatchSaveAndViewModelFallback();
            testEsFavPreviewSharePanelInterceptor();
            testEsFavPreviewEmptyModifierAndIntHField();

            System.out.println("PASS: EmotionSaveModuleTest (all scenarios passed)");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static EmotionSaveModule activateModule(boolean enabled) {
        sPrefs.edit().clear().commit();
        EmotionSaveModule mod = new EmotionSaveModule();
        assertTrue(!mod.defaultEnabled(), "EmotionSaveModule defaultEnabled must be false");
        mod.setEnabled(enabled);
        return mod;
    }

    private static void testDefaultDisabledAndSwitchFilters() {
        activateModule(false);
        assertTrue(!EmotionSaveModule.isModuleActive(), "module should be inactive when disabled");
        assertEquals(Boolean.TRUE,
                EmotionSaveModule.filterUnitedConfigSwitch(null, "emotion_download_disable_8980_887036489", Boolean.TRUE),
                "disabled switch must keep original value");

        activateModule(true);
        assertTrue(EmotionSaveModule.isModuleActive(), "module should be active when enabled");
        assertEquals(Boolean.FALSE,
                EmotionSaveModule.filterUnitedConfigSwitch(null, "emotion_download_disable_8980_887036489", Boolean.TRUE),
                "disable switch must be overridden to false");
        assertEquals(Boolean.TRUE,
                EmotionSaveModule.filterUnitedConfigSwitch(null, "other_switch", Boolean.TRUE),
                "unrelated switch must remain untouched");
    }

    private static void testSharePanelSceneInjectionAndLegacyAction() {
        activateModule(true);

        List<Object> emoteActions = new ArrayList<>();
        emoteActions.add(new MockActionItem("add_emote", 0, "添加到表情"));
        List<?> injected = EmotionSaveModule.injectSaveActionToScene("emote_detail", emoteActions);
        assertEquals(2, injected.size(), "save_to_phone should be injected into emote_detail");

        List<?> injectedAgain = EmotionSaveModule.injectSaveActionToScene("emote_detail_market_face", injected);
        assertEquals(2, injectedAgain.size(), "injection should be idempotent when save_to_phone already exists");

        List<Object> webActions = new ArrayList<>();
        webActions.add(new MockActionItem("copy_link", 0, "复制链接"));
        List<?> webResult = EmotionSaveModule.injectSaveActionToScene("web_page", webActions);
        assertEquals(1, webResult.size(), "non-emote scene must remain untouched");

        List<Object> legacyItems = new ArrayList<>();
        legacyItems.add(ShareActionSheetBuilder.ActionSheetItem.build(0x30));
        EmotionSaveModule.ensureLegacySaveAction(legacyItems);
        assertEquals(2, legacyItems.size(), "legacy sheet should receive 0x27 item");
    }

    private static void testChatVsFavoritePreviewRouting() throws Exception {
        activateModule(true);

        // Chat / Channel normal preview (MessageRecord / MessageForPic) must NOT be intercepted
        MockMsgPreviewData chatPicData = new MockMsgPreviewData(new MessageForPic(), null);
        MockPreviewHost chatHost = new MockPreviewHost(chatPicData);
        assertTrue(!EmotionSaveModule.handlePreviewMenuSave(chatHost, 0x27, null),
                "chat/channel normal pic preview must return false so QQ native logic executes");

        // Chat / Channel MarketFace preview MUST be intercepted
        MockMsgPreviewData chatMfData = new MockMsgPreviewData(new MessageForMarketFace(),
                new MockMarketPicEmoticonInfo(writeTempPng("chat_mf_legacy").getAbsolutePath()));
        MockPreviewHost chatMfHost = new MockPreviewHost(chatMfData);
        assertTrue(EmotionSaveModule.handlePreviewMenuSave(chatMfHost, 0x27, null),
                "chat/channel MarketFace legacy preview must be intercepted");

        // Null previewData must NOT be intercepted
        MockPreviewHost emptyHost = new MockPreviewHost(null);
        assertTrue(!EmotionSaveModule.handlePreviewMenuSave(emptyHost, 0x27, null),
                "null preview data must not hijack menu save");

        // Wrong action id must NOT be intercepted
        File tmpPng = writeTempPng("fav_single");
        MockFavPreviewData favData = new MockFavPreviewData(new MockFavEmoticonInfo(tmpPng.getAbsolutePath()));
        MockPreviewHost favHost = new MockPreviewHost(favData);
        assertTrue(!EmotionSaveModule.handlePreviewMenuSave(favHost, 0x30, null),
                "non-save action must return false");

        // Favorites single-preview (FavEmoticonPreviewData without MessageRecord) MUST be intercepted
        assertTrue(EmotionSaveModule.handlePreviewMenuSave(favHost, 0x27, null),
                "legacy favorite preview without MessageRecord must be intercepted");

        // Old 4-per-row favorites preview must unhide moreIcon when ka() returns false
        MockFavMorePart favPart = new MockFavMorePart(favData, true);
        assertTrue(EmotionSaveModule.shouldShowPreviewMoreBtn(favPart, false),
                "shouldShowPreviewMoreBtn must restore moreIcon for legacy fav preview");
        MockFavMorePart hiddenPart = new MockFavMorePart(favData, false);
        assertTrue(!EmotionSaveModule.shouldShowPreviewMoreBtn(hiddenPart, false),
                "shouldShowPreviewMoreBtn must respect need_more_btn=false");
        assertTrue(EmotionSaveModule.shouldShowPreviewMoreBtn(hiddenPart, true),
                "shouldShowPreviewMoreBtn must keep origShow=true untouched");
    }

    private static void testNewSharePanelMarketFaceAndNativeSplit() throws Exception {
        activateModule(true);

        // 1. Normal chat/channel Pic New SharePanel: visible, NO save interceptor attached
        MockMsgPreviewData picData = new MockMsgPreviewData(new MessageForPic(), new EmoticonInfo());
        MockSharePanel picPanel = new MockSharePanel("emote_detail", picData);
        EmotionSaveModule.onBeforeShowNewSharePanel(picPanel);
        assertEquals(0, picPanel.param.modifier.statusMap.get("save_to_phone"),
                "save_to_phone visibility must be enabled for emote_detail");
        assertTrue(picPanel.param.S == null,
                "normal chat/channel Pic must NOT attach save interceptor so QQ native flow runs");

        // 2. Chat MarketFace New SharePanel: wraps existing interceptor, intercepts save_to_phone only
        final AtomicBoolean existingCalled = new AtomicBoolean(false);
        MockShareInterceptor qqOrig = new MockShareInterceptor() {
            @Override
            public boolean interceptActionClick(String actionId) {
                existingCalled.set(true);
                return "favorite".equals(actionId);
            }
            @Override
            public boolean interceptChannelClick(String channelId) {
                return false;
            }
        };
        File mfPng = writeTempPng("chat_mf_new");
        MockMsgPreviewData mfData = new MockMsgPreviewData(new MessageForMarketFace(),
                new MockMarketPicEmoticonInfo(mfPng.getAbsolutePath()));
        MockSharePanel mfPanel = new MockSharePanel("emote_detail_market_face", mfData);
        mfPanel.c(qqOrig);

        EmotionSaveModule.onBeforeShowNewSharePanel(mfPanel);
        assertEquals(0, mfPanel.param.modifier.statusMap.get("save_to_phone"),
                "save_to_phone visibility must be enabled for MarketFace");
        assertTrue(mfPanel.interceptor != null && mfPanel.interceptor != qqOrig,
                "MarketFace SharePanel must wrap interceptor");
        assertTrue(mfPanel.interceptor.interceptActionClick("favorite") && existingCalled.get(),
                "non-save action must still delegate to existing QQ ShareActionInterceptor");
        assertTrue(mfPanel.interceptor.interceptActionClick("save_to_phone"),
                "save_to_phone on MarketFace SharePanel must be intercepted");
        assertTrue(mfPanel.dismissed, "MarketFace save_to_phone interception must dismiss panel");

        // 3. Channel MarketFace scene name also intercepted
        MockSharePanel guildMfPanel = new MockSharePanel("pindao_group_emoji_market", mfData);
        EmotionSaveModule.onBeforeShowNewSharePanel(guildMfPanel);
        assertTrue(guildMfPanel.interceptor != null && guildMfPanel.interceptor.interceptActionClick("save_to_phone"),
                "channel MarketFace scene must be intercepted");

        // 4. Old 4-per-row Favorites opening New SharePanel (FavEmoticonPreviewData) MUST be intercepted
        File favPng = writeTempPng("fav_new_panel");
        MockFavPreviewData favData = new MockFavPreviewData(new MockFavEmoticonInfo(favPng.getAbsolutePath()));
        MockSharePanel favPanel = new MockSharePanel("emote_detail", favData);
        EmotionSaveModule.onBeforeShowNewSharePanel(favPanel);
        assertTrue(favPanel.interceptor != null && favPanel.interceptor.interceptActionClick("save_to_phone"),
                "legacy favorites New SharePanel must be intercepted");
    }

    private static void testEsFavBatchSaveAndViewModelFallback() throws Exception {
        activateModule(true);

        File tmp1 = writeTempPng("es_batch_1");
        File cacheDir = ((MockContext) AppContext.get()).getCacheDir();
        File esPreviewCache = new File(cacheDir, "es_market_preview");
        esPreviewCache.mkdirs();
        File mfCachedFile = new File(esPreviewCache, "12345_deadbeef_gif.gif");
        try (FileOutputStream fos = new FileOutputStream(mfCachedFile)) {
            fos.write(TINY_PNG);
        }
        mfCachedFile.deleteOnExit();

        String stalePath = new File(cacheDir, "nonexistent_stale_cache.gif").getAbsolutePath();
        MockEsFavItem mfItem = new MockEsFavItem(stalePath, stalePath, new MockEsMarketExt("12345", "deadbeef"));

        CountDownLatch latch = new CountDownLatch(1);
        MockEsViewModel vm = new MockEsViewModel(Arrays.asList(
                new MockEsFavItem(tmp1.getAbsolutePath()),
                mfItem
        ));
        MockEsUnselectedCallback cb = new MockEsUnselectedCallback(vm, latch);

        // Even when paths only lists tmp1 + stalePath, full MockEsFavItem wins and finds es_market_preview cache
        boolean handled = EmotionSaveModule.handleEsFavBatchSave(
                Arrays.asList(tmp1.getAbsolutePath(), stalePath), cb);
        assertTrue(handled, "handleEsFavBatchSave must take over when active");
        assertTrue(latch.await(10, TimeUnit.SECONDS), "onUnselected callback must run after batch worker finishes");
        assertTrue(cb.invoked.get(), "onUnselected must be invoked");
    }

    private static void testEsFavPreviewSharePanelInterceptor() throws Exception {
        activateModule(true);

        File tmpPng = writeTempPng("es_preview");
        MockEsPreviewItem previewItem = new MockEsPreviewItem(tmpPng.getAbsolutePath());
        MockEsShareLambda lambda = new MockEsShareLambda(previewItem);
        MockSharePanel panel = new MockSharePanel("emote_detail", lambda);

        EmotionSaveModule.prepareEsFavPreviewSharePanel(panel);
        assertEquals(0, panel.param.modifier.statusMap.get("save_to_phone"), "save_to_phone visibility must be enabled");
        assertTrue(panel.interceptor != null, "SharePanel action interceptor must be attached");

        assertTrue(!panel.interceptor.interceptActionClick("add_emote"),
                "non-save action on preview panel must not be intercepted");
        assertTrue(panel.interceptor.interceptActionClick("save_to_phone"),
                "save_to_phone on ES favorite preview must be intercepted");
        assertTrue(panel.dismissed, "save_to_phone interception must dismiss panel");
    }

    private static void testEsFavPreviewEmptyModifierAndIntHField() throws Exception {
        activateModule(true);

        // 1. 仅有空 ShareActionDynamicModifier(含 int h=0) 而无真正 ES 预览条目时，不能误把 modifier 当成 previewItem，更不能抛异常
        Mock9395Host.SharePanel emptyPanel = new Mock9395Host.SharePanel("emote_detail", null);
        EmotionSaveModule.prepareEsFavPreviewSharePanel(emptyPanel);
        assertEquals(Integer.valueOf(0), emptyPanel.b.e.d.get("save_to_phone"),
                "empty modifier action map d must allow save_to_phone");
        assertTrue(!emptyPanel.b.e.e.containsKey("save_to_phone"),
                "channel visibility map e must not be polluted by save_to_phone");
        assertTrue(emptyPanel.interceptor == null,
                "ShareActionDynamicModifier.h (int) must not be misidentified as previewItem");

        // 2. 带真实 MockEsPreviewItem 时，应跳过 ShareActionDynamicModifier.h 并命中深层 MockEsPreviewItem
        File tmpPng = writeTempPng("es_9395_preview");
        MockEsPreviewItem previewItem = new MockEsPreviewItem(tmpPng.getAbsolutePath());
        MockEsShareLambda lambda = new MockEsShareLambda(previewItem);
        Mock9395Host.SharePanel realPanel = new Mock9395Host.SharePanel("emote_detail_market_face", lambda);

        EmotionSaveModule.prepareEsFavPreviewSharePanel(realPanel);
        assertEquals(Integer.valueOf(0), realPanel.b.e.d.get("save_to_phone"),
                "empty modifier action map d must allow save_to_phone on market face");
        assertTrue(!realPanel.b.e.e.containsKey("save_to_phone"),
                "channel visibility map e must remain untouched");
        assertTrue(realPanel.interceptor != null,
                "SharePanel action interceptor must be attached after finding deep previewItem");
        assertTrue(!realPanel.interceptor.interceptActionClick("favorite"),
                "non-save action must pass through");
        assertTrue(realPanel.interceptor.interceptActionClick("save_to_phone"),
                "save_to_phone on ES 9.3.95 preview must be intercepted");
        assertTrue(realPanel.dismissed, "save_to_phone interception must dismiss panel");
    }

    private static File writeTempPng(String prefix) throws Exception {
        File dir = Files.createTempDirectory(prefix).toFile();
        dir.deleteOnExit();
        File f = new File(dir, prefix + ".png");
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(TINY_PNG);
        }
        f.deleteOnExit();
        return f;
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

    public static class MockActionItem {
        public final String id;
        public final int icon;
        public final CharSequence label;

        public MockActionItem(String id, int icon, CharSequence label) {
            this.id = id;
            this.icon = icon;
            this.label = label;
        }
    }

    public static class MockLegacySheetItem {
        public int action;
        public String label;
        public int icon;
        public boolean iconNeedPadding;

        public MockLegacySheetItem() {}

        public MockLegacySheetItem(int action) {
            this.action = action;
        }

        public static MockLegacySheetItem build(int action) {
            return new MockLegacySheetItem(action);
        }
    }

    public static class MessageForPic extends MessageRecord {
    }

    public static class MessageForMarketFace extends MessageRecord {
        public Object mMarkFaceMessage = new Object();
    }

    public static class MockMsgPreviewData {
        public final MessageRecord msgRecord;
        public final EmoticonInfo emoInfo;
        public MockMsgPreviewData(MessageRecord msgRecord) {
            this(msgRecord, null);
        }
        public MockMsgPreviewData(MessageRecord msgRecord, EmoticonInfo emoInfo) {
            this.msgRecord = msgRecord;
            this.emoInfo = emoInfo;
        }
    }

    public static class MockMarketPicEmoticonInfo extends EmoticonInfo {
        private final String bigPath;
        public MockMarketPicEmoticonInfo(String bigPath) {
            this.bigPath = bigPath;
        }
        public String getBigImagePath() {
            return bigPath;
        }
    }

    public static class PicEmoticonInfo extends MockMarketPicEmoticonInfo {
        public PicEmoticonInfo(String bigPath) {
            super(bigPath);
        }
    }

    public static class MockFavMorePart {
        public final MockLayerItem mCurrentSelectedItem;
        private boolean needMoreBtn;
        public MockFavMorePart(Object curData, boolean needMoreBtn) {
            this.mCurrentSelectedItem = curData != null ? new MockLayerItem(curData) : null;
            this.needMoreBtn = needMoreBtn;
        }
    }

    public static class MockFavEmoticonInfo extends EmoticonInfo {
        public final String path;
        public MockFavEmoticonInfo(String path) {
            this.path = path;
        }
    }

    public static class MockFavPreviewData {
        public final EmoticonInfo emoInfo;
        public MockFavPreviewData(EmoticonInfo emoInfo) {
            this.emoInfo = emoInfo;
        }
    }

    public static class MockLayerItem {
        private final Object extra;
        public MockLayerItem(Object extra) {
            this.extra = extra;
        }
        public Object getExtraData() {
            return extra;
        }
    }

    public static class MockPreviewHost {
        public final MockLayerItem mCurrentSelectedItem;
        public MockPreviewHost(Object curData) {
            this.mCurrentSelectedItem = curData != null ? new MockLayerItem(curData) : null;
        }
    }

    public static class MockEsExt {
        public final String m;
        public final boolean e = false;
        public MockEsExt(String gifPath) {
            this.m = gifPath;
        }
    }

    public static class MockEsMarketExt {
        public final String c;
        public final String b;
        public final boolean e = true;
        public MockEsMarketExt(String epId, String eId) {
            this.c = epId;
            this.b = eId;
        }
    }

    public static class MockEsFavItem {
        public final String d;
        public final String e;
        public final Object h;
        public MockEsFavItem(String pngPath) {
            this(pngPath, pngPath, new MockEsExt(pngPath));
        }
        public MockEsFavItem(String pngPath, String apngPath, Object ext) {
            this.d = pngPath;
            this.e = apngPath;
            this.h = ext;
        }
        public String p() {
            return e;
        }
    }

    public static class MockEsViewModel {
        private final List<?> items;
        public MockEsViewModel(List<?> items) {
            this.items = items;
        }
        public List<?> R2() {
            return items;
        }
    }

    public static class MockEsUnselectedCallback {
        public final MockEsViewModel viewModel;
        public final AtomicBoolean invoked = new AtomicBoolean(false);
        private final CountDownLatch latch;

        public MockEsUnselectedCallback(MockEsViewModel vm, CountDownLatch latch) {
            this.viewModel = vm;
            this.latch = latch;
        }

        public void invoke() {
            invoked.set(true);
            latch.countDown();
        }
    }

    public static class MockEsPreviewItem {
        public final String d;
        public final MockEsExt h;
        public MockEsPreviewItem(String path) {
            this.d = path;
            this.h = new MockEsExt(path);
        }
    }

    public static class MockEsPreviewPart {
        private final MockEsPreviewItem item;
        public MockEsPreviewPart(MockEsPreviewItem item) {
            this.item = item;
        }
        public MockEsPreviewItem va() {
            return item;
        }
    }

    public static class MockEsShareLambda {
        public final MockEsPreviewItem $item;
        public MockEsShareLambda(MockEsPreviewItem item) {
            this.$item = item;
        }
    }

    public interface MockShareInterceptor {
        boolean interceptActionClick(String actionId);
        boolean interceptChannelClick(String channelId);
    }

    public static class ShareActionDynamicModifier {
        public final Map<Object, Object> statusMap = new HashMap<>();
        public ShareActionDynamicModifier() {
            statusMap.put("add_emote", 0);
            statusMap.put("save_to_phone", 1);
        }
    }

    public static class SharePanelParam {
        public final String d;
        public final ShareActionDynamicModifier modifier = new ShareActionDynamicModifier();
        public MockShareInterceptor S = null;
        public Object W;
        public SharePanelParam(String sceneId, Object providerPayload) {
            this.d = sceneId;
            this.W = providerPayload;
        }
    }

    public static class MockSharePanel {
        public final SharePanelParam param;
        public boolean dismissed = false;
        public MockShareInterceptor interceptor = null;

        public MockSharePanel() {
            this("emote_detail", null);
        }

        public MockSharePanel(String sceneId, Object providerPayload) {
            this.param = new SharePanelParam(sceneId, providerPayload);
        }

        public MockSharePanel c(MockShareInterceptor i) {
            this.interceptor = i;
            this.param.S = i;
            return this;
        }

        public void dismiss() {
            this.dismissed = true;
        }
    }

    public static class Mock9395Host {
        public static class ShareActionDynamicModifier {
            public final Map<Object, Object> d = new HashMap<>();
            public final Map<Object, Object> e = new HashMap<>();
            public int f = 0;
            public int h = 0;
            public final Map<String, CharSequence> i = new HashMap<>();
        }

        public static class ProviderWrapper {
            public final Object a;
            public ProviderWrapper(Object a) {
                this.a = a;
            }
        }

        public static class SharePanelParam {
            public final String d;
            public final ShareActionDynamicModifier e = new ShareActionDynamicModifier();
            public final Object h = new Object();
            public MockShareInterceptor C = null;
            public final ProviderWrapper G;

            public SharePanelParam(String sceneId, Object lambda) {
                this.d = sceneId;
                this.G = lambda != null ? new ProviderWrapper(lambda) : null;
            }
        }

        public static class SharePanel {
            public final java.lang.ref.WeakReference<Object> a = new java.lang.ref.WeakReference<>(new Object());
            public final SharePanelParam b;
            public boolean dismissed = false;
            public MockShareInterceptor interceptor = null;

            public SharePanel(String sceneId, Object lambda) {
                this.b = new SharePanelParam(sceneId, lambda);
            }

            public SharePanel c(MockShareInterceptor i) {
                this.interceptor = i;
                this.b.C = i;
                return this;
            }

            public void dismiss() {
                this.dismissed = true;
            }
        }
    }

    private static final class MockContext extends Context {
        private final Map<String, MockSharedPreferences> prefs = new ConcurrentHashMap<>();
        private final File cacheDir;

        MockContext() throws Exception {
            this.cacheDir = Files.createTempDirectory("emo_test_cache").toFile();
            this.cacheDir.deleteOnExit();
        }

        @Override public File getCacheDir() { return cacheDir; }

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
