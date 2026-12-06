package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.content.res.Resources;
import com.tencent.mobileqq.msf.core.NetConnInfoCenter;
import com.tencent.qqnt.kernel.nativeinterface.IAddJsonGrayTipMsgCallback;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService;
import com.tencent.qqnt.kernel.nativeinterface.IMsgOperateCallback;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.JsonGrayMsgInfo;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.kernel.nativeinterface.QueryMsgsParams;
import com.tencent.qqnt.kernelpublic.nativeinterface.Contact;
import com.tencent.qqnt.kernelpublic.nativeinterface.JsonGrayElement;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.ModuleManager;
import com.tencent.qqnt.patch.PatchBootstrap;
import com.tencent.qqnt.patch.config.ConfigManager;
import com.tencent.qqnt.patch.config.FeatureConfig;
import com.tencent.qqnt.patch.util.MiniProto;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared mock QQNT environment, DB simulator, and protobuf wire builders for offline unit tests.
 */
final class AntiRevokeTestSupport {

    private static volatile boolean sInitialized = false;

    private AntiRevokeTestSupport() {}

    static synchronized void ensurePatchEnvironment() {
        if (sInitialized) return;
        MockContext ctx = new MockContext();
        AppContext.init(ctx);
        try {
            Field f = PatchBootstrap.class.getDeclaredField("sStarted");
            f.setAccessible(true);
            f.setBoolean(null, true);
        } catch (Throwable ignored) {}
        FeatureConfig.ensureLoaded();
        ModuleManager.register(new AntiRevokeModule());
        ModuleManager.initAll(ctx);
        ConfigManager.setAntiRevokeEnabled(true);
        assertTrue(ConfigManager.isAntiRevokeEnabled(), "anti_revoke must be enabled in test harness");
        sInitialized = true;
    }

    static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("ASSERT FAILED: " + msg);
        }
    }

    static void assertEquals(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("ASSERT FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    static int compareC2cMsgOrder(MsgRecord a, MsgRecord b) {
        if (a.msgTime != b.msgTime) {
            return Long.compare(a.msgTime, b.msgTime);
        }
        return Long.compare(a.msgId, b.msgId);
    }

    static final class TestMsgRecord extends MsgRecord {
        public long msgRandom;
        public long recallTime;
        public int msgType;
        public int subMsgType;
        public String label;

        TestMsgRecord(int chatType, String peerUid, long msgId, long msgSeq,
                      long msgTime, long msgRandom, int msgType, int subMsgType, String label) {
            this.chatType = chatType;
            this.peerUid = peerUid;
            this.msgId = msgId;
            this.msgSeq = msgSeq;
            this.msgTime = msgTime;
            this.msgRandom = msgRandom;
            this.msgType = msgType;
            this.subMsgType = subMsgType;
            this.label = label;
        }
    }

    static class MockKernelMsgService implements IKernelMsgService {
        final List<TestMsgRecord> db = new ArrayList<>();
        final List<TestMsgRecord> liveList = new ArrayList<>();
        final AtomicInteger extCalls = new AtomicInteger();
        final AtomicInteger nonExtCalls = new AtomicInteger();
        final AtomicInteger liveDropCount = new AtomicInteger();
        final AtomicInteger queryFilterCalls = new AtomicInteger();
        final AtomicInteger latestDbCalls = new AtomicInteger();

        long lastCreatedSec = -1;
        int lowCounter = 0;
        long seed = 0x50000000L;
        boolean forceSmallReseed = false;
        long randCounter = 10000L;
        boolean simulateEmptyFilterQuery = false;
        boolean simulateDbFailure = false;

        long createMsgId() {
            long srvSec = NetConnInfoCenter.getServerTimeMillis() / 1000L;
            if (srvSec != lastCreatedSec) {
                lastCreatedSec = srvSec;
                if (forceSmallReseed) {
                    lowCounter = 0x05000000;
                } else {
                    seed = (seed + 0x01010101L) & 0x7fffffffL;
                    if (seed < 0x10000000L) seed += 0x10000000L;
                    lowCounter = (int) seed;
                }
            } else {
                lowCounter = (lowCounter + 1) & 0x7fffffff;
            }
            return (srvSec << 32) | (lowCounter & 0x7fffffffL);
        }

        TestMsgRecord addPeerMsg(AntiRevokeModule mod, int chatType, String peerUid, long seq,
                                 long pushMsgTime, String label, boolean triggerOnRecv) {
            long msgId = createMsgId();
            long r = ++randCounter;
            TestMsgRecord rec = new TestMsgRecord(chatType, peerUid, msgId, seq, pushMsgTime, r, 2, 1, label);
            appendLive(rec);
            db.add(rec);
            if (triggerOnRecv) {
                mod.onRecvMsg(Collections.singletonList(rec));
            }
            return rec;
        }

        TestMsgRecord simulateIncomingPeerMsg(AntiRevokeModule mod, String peerUid, long seq,
                                              long pushMsgTime, String label) {
            return addPeerMsg(mod, 1, peerUid, seq, pushMsgTime, label, true);
        }

        TestMsgRecord simulateSelfMsgWithoutOnRecv(String peerUid, long seq, long msgTime, String label) {
            long msgId = createMsgId();
            long r = ++randCounter;
            TestMsgRecord rec = new TestMsgRecord(1, peerUid, msgId, seq, msgTime, r, 2, 1, label);
            appendLive(rec);
            db.add(rec);
            return rec;
        }

        void simulateNativeRecallDestroy(int chatType, String peerUid, long seq, long recallSec) {
            for (int i = 0; i < db.size(); i++) {
                TestMsgRecord r = db.get(i);
                if (r.chatType == chatType && peerUid.equals(r.peerUid) && r.msgSeq == seq) {
                    TestMsgRecord nativeTip = new TestMsgRecord(chatType, peerUid, r.msgId, seq,
                            recallSec, r.msgRandom, 5, 4, "nativeRecalled:" + seq);
                    nativeTip.recallTime = recallSec;
                    db.set(i, nativeTip);
                    return;
                }
            }
        }

        void appendLive(TestMsgRecord rec) {
            if (rec.chatType == 1) {
                TestMsgRecord last = lastLive(rec.peerUid);
                if (last != null && compareC2cMsgOrder(rec, last) <= 0) {
                    liveDropCount.incrementAndGet();
                    return;
                }
            }
            liveList.add(rec);
        }

        TestMsgRecord lastLive(String peerUid) {
            for (int i = liveList.size() - 1; i >= 0; i--) {
                TestMsgRecord r = liveList.get(i);
                if (r.chatType == 1 && peerUid.equals(r.peerUid)) return r;
            }
            return null;
        }

        long lastDbSeq(String peerUid) {
            List<TestMsgRecord> sorted = reloadAioTopToBottom(peerUid);
            return sorted.isEmpty() ? 0L : sorted.get(sorted.size() - 1).msgSeq;
        }

        List<TestMsgRecord> reloadAioTopToBottom(String peerUid) {
            List<TestMsgRecord> res = new ArrayList<>();
            for (TestMsgRecord r : db) {
                if (r.chatType == 1 && peerUid.equals(r.peerUid)) {
                    res.add(r);
                }
            }
            res.sort(AntiRevokeTestSupport::compareC2cMsgOrder);
            return res;
        }

        TestMsgRecord simulateNavigateBySeq(String peerUid, long targetSeq) {
            for (TestMsgRecord r : reloadAioTopToBottom(peerUid)) {
                if (r.msgSeq == targetSeq) return r;
            }
            return null;
        }

        TestMsgRecord simulateNavigateBySeq(int chatType, String peerUid, long targetSeq) {
            if (chatType == 1) return simulateNavigateBySeq(peerUid, targetSeq);
            for (TestMsgRecord r : db) {
                if (r.chatType == chatType && peerUid.equals(r.peerUid) && r.msgSeq == targetSeq) {
                    return r;
                }
            }
            return null;
        }

        private void handleAddGrayTip(Contact contact, long argId, long argSeq, long argTime,
                                      long argRand, boolean viaExt) {
            long srvSec = NetConnInfoCenter.getServerTimeMillis() / 1000L;
            long msgId = (argId != 0L) ? argId : createMsgId();
            long msgTime = (argTime != 0L) ? argTime : srvSec;
            long msgSeq = (argSeq != 0L) ? argSeq : lastDbSeq(contact.peerUid);
            long msgRandom = (argRand != 0L) ? argRand : (++randCounter);
            TestMsgRecord tip = new TestMsgRecord(
                    contact.chatType, contact.peerUid, msgId, msgSeq, msgTime, msgRandom,
                    5, 4, (viaExt ? "tipExt:" : "tip:") + msgSeq);
            db.add(tip);
            appendLive(tip);
        }

        public void addLocalJsonGrayTipMsgExt(Contact contact, JsonGrayMsgInfo info,
                                              JsonGrayElement element, boolean needStore,
                                              boolean needRecentContact, IAddJsonGrayTipMsgCallback cb) {
            extCalls.incrementAndGet();
            handleAddGrayTip(contact,
                    info != null ? info.msgId : 0L,
                    info != null ? info.msgSeq : 0L,
                    info != null ? info.msgTime : 0L,
                    info != null ? info.msgRandom : 0L,
                    true);
        }

        @Override
        public void addLocalJsonGrayTipMsg(Contact contact, JsonGrayElement grayElement,
                                           boolean needStore, boolean needRecentContact,
                                           IAddJsonGrayTipMsgCallback cb) {
            nonExtCalls.incrementAndGet();
            handleAddGrayTip(contact, 0L, 0L, 0L, 0L, false);
        }

        public void queryMsgsWithFilterEx(long msgId, long msgTime, long msgSeq,
                                          QueryMsgsParams params, IMsgOperateCallback cb) {
            queryFilterCalls.incrementAndGet();
            if (simulateDbFailure) {
                return;
            }
            ArrayList<MsgRecord> out = new ArrayList<>();
            if (!simulateEmptyFilterQuery && params != null && params.chatInfo != null) {
                List<TestMsgRecord> desc = new ArrayList<>();
                for (TestMsgRecord r : db) {
                    if (r.chatType == params.chatInfo.chatType
                            && params.chatInfo.peerUid.equals(r.peerUid)) {
                        if (params.filterMsgFromTime > 0 && r.msgTime < params.filterMsgFromTime) continue;
                        if (params.filterMsgToTime > 0 && r.msgTime > params.filterMsgToTime) continue;
                        desc.add(r);
                    }
                }
                desc.sort((a, b) -> compareC2cMsgOrder(b, a));
                int limit = params.pageLimit > 0 ? Math.min(params.pageLimit, desc.size()) : desc.size();
                for (int i = 0; i < limit; i++) {
                    out.add(desc.get(i));
                }
            }
            if (cb != null) cb.onResult(0, "", out);
        }

        public void getLatestDbMsgs(Contact contact, int cnt, IMsgOperateCallback cb) {
            latestDbCalls.incrementAndGet();
            if (simulateDbFailure) {
                return;
            }
            ArrayList<MsgRecord> out = new ArrayList<>();
            if (contact != null) {
                List<TestMsgRecord> desc = new ArrayList<>();
                for (TestMsgRecord r : db) {
                    if (r.chatType == contact.chatType && contact.peerUid.equals(r.peerUid)) {
                        desc.add(r);
                    }
                }
                desc.sort((a, b) -> compareC2cMsgOrder(b, a));
                int limit = cnt > 0 ? Math.min(cnt, desc.size()) : desc.size();
                for (int i = 0; i < limit; i++) {
                    out.add(desc.get(i));
                }
            }
            if (cb != null) cb.onResult(0, "", out);
        }
    }

    static class FallbackOnlyKernelMsgService implements IKernelMsgService {
        final AtomicInteger nonExtCalls = new AtomicInteger();

        @Override
        public void addLocalJsonGrayTipMsg(Contact contact, JsonGrayElement grayElement,
                                           boolean needStore, boolean needRecentContact,
                                           IAddJsonGrayTipMsgCallback cb) {
            nonExtCalls.incrementAndGet();
        }
    }

    static class MockSession implements IQQNTWrapperSession {
        final IKernelMsgService svc;
        MockSession(IKernelMsgService svc) { this.svc = svc; }
        @Override public IKernelMsgService getMsgService() { return svc; }
        @Override public Object getGroupService() { return null; }
    }

    static byte[] fieldVarint(int fn, long val) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MiniProto.writeVarint(out, ((long) fn << 3) | 0);
        MiniProto.writeVarint(out, val);
        return out.toByteArray();
    }

    static byte[] fieldBytes(int fn, byte[] val) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MiniProto.writeVarint(out, ((long) fn << 3) | 2);
        MiniProto.writeVarint(out, val.length);
        out.write(val, 0, val.length);
        return out.toByteArray();
    }

    static byte[] fieldString(int fn, String s) {
        return fieldBytes(fn, s.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            if (p != null) out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    static byte[] buildNormalMsg(String fromUid, String toUid, String text) {
        byte[] header = concat(fieldString(2, fromUid), fieldString(6, toUid));
        byte[] contentHead = concat(fieldVarint(1, 166), fieldVarint(2, 0));
        byte[] msgBody = fieldString(1, text);
        return concat(fieldBytes(1, header), fieldBytes(2, contentHead), fieldBytes(3, msgBody));
    }

    static byte[] buildC2cRecallQQMsg(String fromUid, String toUid, long seq, long time, long rand) {
        byte[] header = concat(fieldString(2, fromUid), fieldString(6, toUid));
        byte[] contentHead = concat(fieldVarint(1, 0x210), fieldVarint(2, 0x8A));
        byte[] recallInfo = concat(
                fieldString(1, fromUid),
                fieldString(2, toUid),
                fieldVarint(20, seq),
                fieldVarint(4, rand),
                fieldVarint(5, time)
        );
        byte[] op = fieldBytes(1, recallInfo);
        byte[] body = fieldBytes(2, op);
        return concat(fieldBytes(1, header), fieldBytes(2, contentHead), fieldBytes(3, body));
    }

    static byte[] buildGroupRecallQQMsg(long groupCode, String opUid, long[][] itemsSeqTimeRand) {
        byte[] groupHead = fieldVarint(1, groupCode);
        byte[] header = concat(fieldString(2, opUid), fieldBytes(8, groupHead));
        byte[] contentHead = concat(fieldVarint(1, 0x2DC), fieldVarint(2, 0x11));

        ByteArrayOutputStream tag11 = new ByteArrayOutputStream();
        byte[] f1 = fieldString(1, opUid);
        tag11.write(f1, 0, f1.length);
        for (long[] it : itemsSeqTimeRand) {
            byte[] meta = concat(
                    fieldVarint(1, it[0]),
                    fieldVarint(2, it[2]),
                    fieldVarint(3, it[1]),
                    fieldString(6, opUid)
            );
            byte[] f3 = fieldBytes(3, meta);
            tag11.write(f3, 0, f3.length);
        }

        byte[] notifyBody = concat(
                fieldVarint(1, 7),
                fieldVarint(4, groupCode),
                fieldBytes(11, tag11.toByteArray())
        );
        ByteArrayOutputStream op = new ByteArrayOutputStream();
        op.write((int) ((groupCode >>> 24) & 0xFF));
        op.write((int) ((groupCode >>> 16) & 0xFF));
        op.write((int) ((groupCode >>> 8) & 0xFF));
        op.write((int) (groupCode & 0xFF));
        op.write(0);
        op.write((notifyBody.length >>> 8) & 0xFF);
        op.write(notifyBody.length & 0xFF);
        op.write(notifyBody, 0, notifyBody.length);

        byte[] body = fieldBytes(2, op.toByteArray());
        return concat(fieldBytes(1, header), fieldBytes(2, contentHead), fieldBytes(3, body));
    }

    static byte[] buildMsgNotifyStorage(String itemTag, byte[] originMsgPb) {
        return concat(fieldString(1, itemTag), fieldBytes(2, originMsgPb));
    }

    static List<byte[]> collectAllRepeatedField(byte[] data, int targetFn) {
        List<byte[]> res = new ArrayList<>();
        if (data == null) return res;
        MiniProto.Reader r = new MiniProto.Reader(data);
        while (r.hasMore()) {
            long tag = r.readVarint();
            int wire = (int) (tag & 7);
            int fn = (int) (tag >>> 3);
            if (wire == 2) {
                byte[] b = r.readBytes();
                if (b == null) break;
                if (fn == targetFn) res.add(b);
            } else if (wire == 0) {
                r.readVarint();
            } else if (wire == 1) {
                r.skip(8);
            } else if (wire == 5) {
                r.skip(4);
            } else {
                break;
            }
        }
        return res;
    }

    static final class MockContext extends Context {
        private final Map<String, MockSharedPreferences> prefs = new ConcurrentHashMap<>();

        @Override public Context getApplicationContext() { return this; }
        @Override public String getPackageName() { return "com.tencent.mobileqq"; }
        @Override public ClassLoader getClassLoader() { return MockContext.class.getClassLoader(); }
        @Override public AssetManager getAssets() { return null; }
        @Override public Resources getResources() { return null; }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return prefs.computeIfAbsent(name, k -> new MockSharedPreferences());
        }
    }

    static final class MockSharedPreferences implements SharedPreferences {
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
