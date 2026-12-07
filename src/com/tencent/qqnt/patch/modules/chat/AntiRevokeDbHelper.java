package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import android.content.SharedPreferences;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService;
import com.tencent.qqnt.kernel.nativeinterface.IMsgOperateCallback;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.kernelpublic.nativeinterface.Contact;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.plugin.MsgSender;
import com.tencent.qqnt.patch.util.PLog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 防撤回本地状态查询、已撤回持久化缓存及私聊消息排序锚点跟踪器。
 */
final class AntiRevokeDbHelper {

    private static final String TAG = AntiRevokeProtoHelper.TAG;

    static final String PREF_NAME = "qqnt_patch_anti_revoke";
    static final String PREF_KEY_HISTORY = "revoked_keys";
    static final int MAX_REVOKED_CACHE = 500;
    static final int MAX_SEEN_CACHE = 4096;
    static final long DB_QUERY_TIMEOUT_MS = 1500L;

    static final int DB_NOT_FOUND_TRUNCATED = -2;
    static final int DB_QUERY_FAILED = -1;
    static final int LOCAL_NOT_FOUND = 0;
    static final int LOCAL_EXISTS_INTACT = 1;
    static final int LOCAL_EXISTS_GRAYTIP = 2;

    static final class C2cOrderSnapshot {
        final long msgTime;
        final long msgId;
        final long msgSeq;
        final boolean fromLiveRecv;
        final boolean fromOverride;
        final boolean needsDbRefresh;

        C2cOrderSnapshot(long msgTime, long msgId, long msgSeq,
                         boolean fromLiveRecv, boolean fromOverride, boolean needsDbRefresh) {
            this.msgTime = msgTime;
            this.msgId = msgId;
            this.msgSeq = msgSeq;
            this.fromLiveRecv = fromLiveRecv;
            this.fromOverride = fromOverride;
            this.needsDbRefresh = needsDbRefresh;
        }
    }

    private static final Object sPrefsLock = new Object();
    private static final Object sReflectLock = new Object();
    private static final Object sRecordFieldLock = new Object();
    private static final Object sServerTimeLock = new Object();
    private static final Object sClockLock = new Object();

    private static volatile boolean sPrefsLoaded = false;

    private static volatile ClassLoader sCachedKernelCl = null;
    private static volatile Method sQueryMsgsWithFilterExM = null;
    private static volatile Method sGetLatestDbMsgsM = null;
    private static volatile Constructor<?> sChatInfoCtor = null;
    private static volatile Constructor<?> sQueryMsgsParamsCtor = null;

    private static volatile Field sFieldMsgType = null;
    private static volatile Field sFieldSubMsgType = null;
    private static volatile Field sFieldMsgTime = null;
    private static volatile Field sFieldMsgRandom = null;
    private static volatile Field sFieldRecallTime = null;
    private static volatile boolean sRecordFieldsInit = false;

    private static volatile ClassLoader sServerTimeCachedCl = null;
    private static volatile boolean sServerTimeAttempted = false;
    private static volatile Method sGetServerTimeMillisM = null;

    private static long sHighestSrvSec = 0L;
    private static long sRollbackUntilSec = 0L;
    private static final ThreadLocal<String> sSyncDbScannedPeer = new ThreadLocal<String>();

    private static final class PacketDbScope {
        int depth = 0;
        final Map<String, List<MsgRecord>> queryCache = new HashMap<>();
        final Map<String, List<MsgRecord>> latestFallbackCache = new HashMap<>();
        final Set<String> emittedKeys = new HashSet<>();
    }

    private static final ThreadLocal<PacketDbScope> sPacketDbScope = new ThreadLocal<PacketDbScope>();

    private static final Set<String> sRevokedCache = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_REVOKED_CACHE;
                }
            })
    );

    private static final Set<String> sSeenMsgCache = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(512, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_SEEN_CACHE;
                }
            })
    );

    private static final Map<String, C2cOrderSnapshot> sSeenC2cMetaCache = Collections.synchronizedMap(
            new LinkedHashMap<String, C2cOrderSnapshot>(512, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, C2cOrderSnapshot> eldest) {
                    return size() > MAX_SEEN_CACHE * 2;
                }
            }
    );

    private static final Map<String, C2cOrderSnapshot> sC2cTailOrderCache = Collections.synchronizedMap(
            new LinkedHashMap<String, C2cOrderSnapshot>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, C2cOrderSnapshot> eldest) {
                    return size() > 256;
                }
            }
    );

    private AntiRevokeDbHelper() {}

    static void markMsgSeen(String key) {
        if (key != null && !key.isEmpty()) {
            sSeenMsgCache.add(key);
        }
    }

    static void unmarkMsgSeen(String key) {
        if (key != null && !key.isEmpty()) {
            sSeenMsgCache.remove(key);
        }
    }

    static String consumeSyncDbScannedPeer() {
        String peer = sSyncDbScannedPeer.get();
        sSyncDbScannedPeer.remove();
        return peer;
    }

    static void clearSyncDbScannedPeer() {
        sSyncDbScannedPeer.remove();
    }

    static void beginPacketDbCache() {
        PacketDbScope scope = sPacketDbScope.get();
        if (scope == null) {
            scope = new PacketDbScope();
            sPacketDbScope.set(scope);
        }
        scope.depth++;
    }

    static void endPacketDbCache() {
        PacketDbScope scope = sPacketDbScope.get();
        if (scope == null) return;
        scope.depth--;
        if (scope.depth <= 0) {
            sPacketDbScope.remove();
        }
    }

    static void markPacketEmitted(String key) {
        if (key == null || key.isEmpty()) return;
        PacketDbScope scope = sPacketDbScope.get();
        if (scope != null) {
            scope.emittedKeys.add(key);
        }
    }

    static String buildKey(int chatType, String peerUid, long msgSeq) {
        String myUin = AppContext.getCurrentUin();
        return (myUin != null ? myUin : "") + "_" + chatType + "_" + peerUid + "_" + msgSeq;
    }

    static String buildAltTimeKey(int chatType, String peerUid, long msgTime, long msgRandom) {
        String myUin = AppContext.getCurrentUin();
        return (myUin != null ? myUin : "") + "_" + chatType + "_" + peerUid + "_t" + msgTime + "_r" + msgRandom;
    }

    static void ensureRevokedPrefsLoaded(Context context) {
        if (sPrefsLoaded) return;
        Context ctx = context != null ? context : AppContext.get();
        if (ctx == null) return;
        synchronized (sPrefsLock) {
            if (sPrefsLoaded) return;
            try {
                SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                String raw = sp.getString(PREF_KEY_HISTORY, "");
                if (raw != null && !raw.isEmpty()) {
                    String[] parts = raw.split("\\n");
                    for (String p : parts) {
                        if (!p.isEmpty()) {
                            sRevokedCache.add(p);
                        }
                    }
                }
                sPrefsLoaded = true;
            } catch (Throwable t) {
                PLog.d(TAG, "加载防撤回缓存失败: " + t.getMessage());
            }
        }
    }

    static boolean isAlreadyRevoked(String key) {
        if (key == null || key.isEmpty()) return false;
        ensureRevokedPrefsLoaded(null);
        return sRevokedCache.contains(key);
    }

    static boolean markRevoked(String key) {
        if (key == null || key.isEmpty()) return false;
        ensureRevokedPrefsLoaded(null);
        boolean added = sRevokedCache.add(key);
        if (added) {
            Context ctx = AppContext.get();
            if (ctx != null) {
                try {
                    String joined;
                    synchronized (sRevokedCache) {
                        StringBuilder sb = new StringBuilder();
                        int skip = Math.max(0, sRevokedCache.size() - 300);
                        int idx = 0;
                        for (String item : sRevokedCache) {
                            if (idx++ < skip) continue;
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(item);
                        }
                        joined = sb.toString();
                    }
                    ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                            .edit().putString(PREF_KEY_HISTORY, joined).apply();
                } catch (Throwable ignored) {}
            }
        }
        return added;
    }

    static IKernelMsgService resolveMsgService(IQQNTWrapperSession session) {
        if (session != null) {
            try {
                IKernelMsgService svc = session.getMsgService();
                if (svc != null) return svc;
            } catch (Throwable ignored) {}
        }
        return MsgSender.getMsgService();
    }

    static void initRecordFieldsIfNeeded(Class<?> recClz) {
        if (sRecordFieldsInit || recClz == null) return;
        synchronized (sRecordFieldLock) {
            if (sRecordFieldsInit) return;
            sFieldMsgType = findFieldSafe(recClz, "msgType");
            sFieldSubMsgType = findFieldSafe(recClz, "subMsgType");
            sFieldMsgTime = findFieldSafe(recClz, "msgTime");
            sFieldMsgRandom = findFieldSafe(recClz, "msgRandom");
            sFieldRecallTime = findFieldSafe(recClz, "recallTime");
            sRecordFieldsInit = true;
        }
    }

    private static Field findFieldSafe(Class<?> clz, String name) {
        try {
            Field f = clz.getField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            try {
                Field f = clz.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static int getIntFieldSafe(Field f, Object obj, int defVal) {
        if (f == null || obj == null) return defVal;
        try {
            return f.getInt(obj);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static long getLongFieldSafe(Field f, Object obj, long defVal) {
        if (f == null || obj == null) return defVal;
        try {
            return f.getLong(obj);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    static boolean isRecallTipRecord(MsgRecord rec) {
        if (rec == null) return false;
        initRecordFieldsIfNeeded(rec.getClass());
        int msgType = getIntFieldSafe(sFieldMsgType, rec, 0);
        long recallTime = getLongFieldSafe(sFieldRecallTime, rec, 0L);
        return msgType == 5 || recallTime > 0L;
    }

    static void initDbQueryReflectionIfNeeded(IKernelMsgService service) {
        ClassLoader cl = service.getClass().getClassLoader();
        if (cl == sCachedKernelCl && (sQueryMsgsWithFilterExM != null || sGetLatestDbMsgsM != null)) {
            return;
        }
        synchronized (sReflectLock) {
            if (cl == sCachedKernelCl && (sQueryMsgsWithFilterExM != null || sGetLatestDbMsgsM != null)) {
                return;
            }
            try {
                Class<?> chatInfoClz = Class.forName("com.tencent.qqnt.kernel.nativeinterface.ChatInfo", false, cl);
                Class<?> paramsClz = Class.forName("com.tencent.qqnt.kernel.nativeinterface.QueryMsgsParams", false, cl);
                Constructor<?> ciCtor = chatInfoClz.getConstructor(int.class, String.class);
                Constructor<?> qpCtor = paramsClz.getConstructor(
                        chatInfoClz, ArrayList.class, ArrayList.class,
                        long.class, long.class, int.class, boolean.class, boolean.class
                );
                Method qMethod = service.getClass().getMethod(
                        "queryMsgsWithFilterEx",
                        long.class, long.class, long.class, paramsClz, IMsgOperateCallback.class
                );
                qMethod.setAccessible(true);
                sChatInfoCtor = ciCtor;
                sQueryMsgsParamsCtor = qpCtor;
                sQueryMsgsWithFilterExM = qMethod;
            } catch (Throwable t) {
                PLog.d(TAG, "初始化 queryMsgsWithFilterEx 反射失败: " + t.getMessage());
            }
            try {
                Method lMethod = service.getClass().getMethod(
                        "getLatestDbMsgs", Contact.class, int.class, IMsgOperateCallback.class
                );
                lMethod.setAccessible(true);
                sGetLatestDbMsgsM = lMethod;
            } catch (Throwable t) {
                PLog.d(TAG, "初始化 getLatestDbMsgs 反射失败: " + t.getMessage());
            }
            sCachedKernelCl = cl;
        }
    }

    static List<MsgRecord> runQueryFilterExSync(
            IKernelMsgService service, int chatType, String peerUid,
            long fromTime, long toTime, int pageLimit) {
        PacketDbScope scope = sPacketDbScope.get();
        String cacheKey = (scope != null)
                ? (chatType + "_" + peerUid + "_" + fromTime + "_" + toTime + "_" + pageLimit)
                : null;
        if (scope != null && scope.queryCache.containsKey(cacheKey)) {
            return scope.queryCache.get(cacheKey);
        }

        Method qMethod = sQueryMsgsWithFilterExM;
        Constructor<?> ciCtor = sChatInfoCtor;
        Constructor<?> qpCtor = sQueryMsgsParamsCtor;
        if (qMethod == null || ciCtor == null || qpCtor == null) return null;

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<List<MsgRecord>> resultRef = new AtomicReference<>(null);
        try {
            Object chatInfo = ciCtor.newInstance(chatType, peerUid);
            Object params = qpCtor.newInstance(
                    chatInfo, new ArrayList<>(), new ArrayList<>(),
                    fromTime, toTime, pageLimit, false, false
            );
            IMsgOperateCallback cb = (result, errMsg, msgList) -> {
                if (result == 0 && msgList != null) {
                    resultRef.set(msgList);
                }
                latch.countDown();
            };
            qMethod.invoke(service, 0L, 0L, 0L, params, cb);
            latch.await(DB_QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            PLog.d(TAG, "queryMsgsWithFilterEx 异常: " + t.getMessage());
        }
        List<MsgRecord> res = resultRef.get();
        if (scope != null) {
            scope.queryCache.put(cacheKey, res);
        }
        return res;
    }

    static List<MsgRecord> runLatestDbMsgsSync(
            IKernelMsgService service, int chatType, String peerUid, int count) {
        PacketDbScope scope = sPacketDbScope.get();
        String cacheKey = (scope != null) ? (chatType + "_" + peerUid + "_" + count) : null;
        if (scope != null && scope.latestFallbackCache.containsKey(cacheKey)) {
            return scope.latestFallbackCache.get(cacheKey);
        }

        Method lMethod = sGetLatestDbMsgsM;
        if (lMethod == null) return null;

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<List<MsgRecord>> resultRef = new AtomicReference<>(null);
        try {
            Contact contact = new Contact(chatType, peerUid, "");
            IMsgOperateCallback cb = (result, errMsg, msgList) -> {
                if (result == 0 && msgList != null) {
                    resultRef.set(msgList);
                }
                latch.countDown();
            };
            lMethod.invoke(service, contact, count, cb);
            latch.await(DB_QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            PLog.d(TAG, "getLatestDbMsgs 异常: " + t.getMessage());
        }
        List<MsgRecord> res = resultRef.get();
        if (scope != null) {
            scope.latestFallbackCache.put(cacheKey, res);
        }
        return res;
    }

    static int matchInList(List<MsgRecord> list, long msgSeq, long msgTime, long msgRandom) {
        if (list == null || list.isEmpty()) return LOCAL_NOT_FOUND;
        boolean hasIntact = false;
        boolean hasTip = false;
        String revKey = null;
        for (MsgRecord rec : list) {
            if (rec == null) continue;
            initRecordFieldsIfNeeded(rec.getClass());
            if (rec.chatType == 1 && rec.peerUid != null && !rec.peerUid.isEmpty()) {
                recordC2cSnapshot(rec, false);
                sSyncDbScannedPeer.set(rec.peerUid);
            }
            boolean matched = false;
            if (msgSeq > 0) {
                matched = (rec.msgSeq == msgSeq);
            } else if (msgTime > 0) {
                long recTime = getLongFieldSafe(sFieldMsgTime, rec, 0L);
                long recRand = getLongFieldSafe(sFieldMsgRandom, rec, 0L);
                matched = (recTime == msgTime) && (msgRandom <= 0 || recRand == msgRandom);
            }
            if (matched) {
                if (revKey == null && rec.peerUid != null && !rec.peerUid.isEmpty()) {
                    revKey = (msgSeq > 0)
                            ? buildKey(rec.chatType, rec.peerUid, msgSeq)
                            : buildAltTimeKey(rec.chatType, rec.peerUid, msgTime, msgRandom);
                }
                if (isRecallTipRecord(rec)) {
                    hasTip = true;
                } else {
                    hasIntact = true;
                }
            }
        }
        if (hasIntact) {
            if (hasTip && revKey != null && isAlreadyRevoked(revKey)) {
                return LOCAL_EXISTS_GRAYTIP;
            }
            return LOCAL_EXISTS_INTACT;
        }
        if (hasTip) {
            if (revKey != null && msgSeq > 0) {
                sSeenMsgCache.remove(revKey);
            }
            return LOCAL_EXISTS_GRAYTIP;
        }
        return LOCAL_NOT_FOUND;
    }

    static int compareOrderPair(long timeA, long idA, long timeB, long idB) {
        if (timeA != timeB) {
            return Long.compare(timeA, timeB);
        }
        return Long.compare(idA, idB);
    }

    private static String buildC2cSeqKey(String peerUid, long msgSeq) {
        return "seq:" + peerUid + ":" + msgSeq;
    }

    private static String buildC2cTimeRandKey(String peerUid, long msgTime, long msgRandom) {
        return "tr:" + peerUid + ":" + msgTime + ":" + msgRandom;
    }

    private static long getRecordMsgTime(MsgRecord rec) {
        if (rec == null) return 0L;
        if (rec.msgTime > 0L) return rec.msgTime;
        return getLongFieldSafe(sFieldMsgTime, rec, 0L);
    }

    static void recordC2cSnapshot(MsgRecord rec, boolean fromLiveRecv) {
        if (rec == null || rec.peerUid == null || rec.peerUid.isEmpty()) return;
        initRecordFieldsIfNeeded(rec.getClass());
        long recTime = getRecordMsgTime(rec);
        long recId = rec.msgId;
        long recSeq = rec.msgSeq;
        long recRand = getLongFieldSafe(sFieldMsgRandom, rec, 0L);
        if (recTime <= 0L && recId <= 0L) return;

        updateTailSnapshot(rec.peerUid, new C2cOrderSnapshot(
                recTime, recId, recSeq, fromLiveRecv, false, false));

        if (!isRecallTipRecord(rec)) {
            C2cOrderSnapshot snap = new C2cOrderSnapshot(
                    recTime, recId, recSeq, fromLiveRecv, false, false);
            if (recSeq > 0L) {
                putSeenC2cMeta(buildC2cSeqKey(rec.peerUid, recSeq), snap);
            }
            if (recTime > 0L && recRand > 0L) {
                putSeenC2cMeta(buildC2cTimeRandKey(rec.peerUid, recTime, recRand), snap);
            }
        }
    }

    private static void putSeenC2cMeta(String key, C2cOrderSnapshot snap) {
        synchronized (sSeenC2cMetaCache) {
            C2cOrderSnapshot prev = sSeenC2cMetaCache.get(key);
            if (prev != null && prev.fromLiveRecv
                    && prev.msgTime == snap.msgTime && prev.msgId == snap.msgId) {
                return;
            }
            sSeenC2cMetaCache.put(key, snap);
        }
    }

    static void updateTailSnapshot(String peerUid, C2cOrderSnapshot next) {
        if (peerUid == null || peerUid.isEmpty() || next == null) return;
        synchronized (sC2cTailOrderCache) {
            C2cOrderSnapshot cur = sC2cTailOrderCache.get(peerUid);
            if (cur == null) {
                sC2cTailOrderCache.put(peerUid, next);
                return;
            }
            int cmp = compareOrderPair(next.msgTime, next.msgId, cur.msgTime, cur.msgId);
            if (cmp > 0) {
                sC2cTailOrderCache.put(peerUid, next);
            } else if (cmp == 0) {
                boolean live = cur.fromLiveRecv || next.fromLiveRecv;
                boolean override = cur.fromOverride || next.fromOverride;
                boolean pending = cur.needsDbRefresh && next.needsDbRefresh;
                if (!next.needsDbRefresh) {
                    pending = false;
                }
                sC2cTailOrderCache.put(peerUid, new C2cOrderSnapshot(
                        cur.msgTime, cur.msgId, Math.max(cur.msgSeq, next.msgSeq),
                        live, override, pending));
            } else if (cur.needsDbRefresh && !next.needsDbRefresh) {
                sC2cTailOrderCache.put(peerUid, new C2cOrderSnapshot(
                        cur.msgTime, cur.msgId, cur.msgSeq,
                        cur.fromLiveRecv, cur.fromOverride, false));
            }
        }
    }

    static C2cOrderSnapshot findCachedC2cTarget(String peerUid, long msgSeq, long msgTime, long msgRandom) {
        if (peerUid == null || peerUid.isEmpty()) return null;
        synchronized (sSeenC2cMetaCache) {
            if (msgSeq > 0L) {
                C2cOrderSnapshot bySeq = sSeenC2cMetaCache.get(buildC2cSeqKey(peerUid, msgSeq));
                if (bySeq != null) return bySeq;
            }
            if (msgTime > 0L && msgRandom > 0L) {
                return sSeenC2cMetaCache.get(buildC2cTimeRandKey(peerUid, msgTime, msgRandom));
            }
        }
        return null;
    }

    static C2cOrderSnapshot getC2cTailOrder(String peerUid) {
        if (peerUid == null || peerUid.isEmpty()) return null;
        synchronized (sC2cTailOrderCache) {
            return sC2cTailOrderCache.get(peerUid);
        }
    }

    static boolean updateAndCheckClockRollback(long srvSec) {
        if (srvSec <= 0L) return false;
        synchronized (sClockLock) {
            if (srvSec < sHighestSrvSec) {
                sRollbackUntilSec = sHighestSrvSec;
                return true;
            }
            if (srvSec > sHighestSrvSec) {
                sHighestSrvSec = srvSec;
            }
            return srvSec <= sRollbackUntilSec;
        }
    }

    static Class<?> loadClassSafe(ClassLoader cl, String name, Class<?> fallback) {
        if (cl != null) {
            try {
                return cl.loadClass(name);
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    static long getServerTimeSeconds(IKernelMsgService service) {
        ClassLoader cl = (service != null)
                ? service.getClass().getClassLoader()
                : AntiRevokeDbHelper.class.getClassLoader();
        if (!sServerTimeAttempted || cl != sServerTimeCachedCl) {
            synchronized (sServerTimeLock) {
                if (!sServerTimeAttempted || cl != sServerTimeCachedCl) {
                    sGetServerTimeMillisM = null;
                    try {
                        Class<?> cls = loadClassSafe(
                                cl, "com.tencent.mobileqq.msf.core.NetConnInfoCenter", null);
                        if (cls == null) {
                            cls = Class.forName("com.tencent.mobileqq.msf.core.NetConnInfoCenter");
                        }
                        sGetServerTimeMillisM = cls.getMethod("getServerTimeMillis");
                        sGetServerTimeMillisM.setAccessible(true);
                    } catch (Throwable ignored) {
                        sGetServerTimeMillisM = null;
                    }
                    sServerTimeCachedCl = cl;
                    sServerTimeAttempted = true;
                }
            }
        }
        Method m = sGetServerTimeMillisM;
        if (m == null) return 0L;
        try {
            Object res = m.invoke(null);
            if (res instanceof Long) {
                long ms = ((Long) res).longValue();
                return ms > 0L ? (ms / 1000L) : 0L;
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private static long extractMinPositiveMsgTime(List<MsgRecord> list) {
        long minTime = 0L;
        for (MsgRecord rec : list) {
            if (rec == null) continue;
            initRecordFieldsIfNeeded(rec.getClass());
            long t = getLongFieldSafe(sFieldMsgTime, rec, 0L);
            if (t > 0L && (minTime == 0L || t < minTime)) {
                minTime = t;
            }
        }
        return minTime;
    }

    private static int scanWindowAndVerifyBack(
            IKernelMsgService service, AntiRevokeProtoHelper.RecallItem item,
            List<MsgRecord> latest, boolean hasSeenKey, int pageSize) {
        boolean windowMatchedNull = false;
        boolean windowSaturated = false;
        if (item.msgTime > 0) {
            long fromT = Math.max(0L, item.msgTime - 180L);
            long toT = item.msgTime + 180L;
            List<MsgRecord> window = runQueryFilterExSync(service, item.chatType, item.peerUid, fromT, toT, pageSize);
            if (window == null) {
                windowMatchedNull = true;
            } else {
                int hit = matchInList(window, item.msgSeq, item.msgTime, item.msgRandom);
                if (hit != LOCAL_NOT_FOUND) {
                    return hit;
                }
                if (window.size() >= pageSize) {
                    windowSaturated = true;
                    // 仅当 6 分钟窄窗本身超过 200 条刷屏时，在窄窗内再查 1 页，避免全局扫库
                    long winMin = extractMinPositiveMsgTime(window);
                    if (winMin > fromT && winMin < toT) {
                        List<MsgRecord> winExtra = runQueryFilterExSync(
                                service, item.chatType, item.peerUid, fromT, winMin, pageSize);
                        if (winExtra != null) {
                            hit = matchInList(winExtra, item.msgSeq, item.msgTime, item.msgRandom);
                            if (hit != LOCAL_NOT_FOUND) {
                                return hit;
                            }
                            if (winExtra.size() < pageSize) {
                                windowSaturated = false;
                            }
                        }
                    }
                }
                // 未见过该消息且 6 分钟时间窗未饱和并确认无记录，直接返回不存在，跳过全库翻页
                if (!hasSeenKey && !windowSaturated) {
                    return LOCAL_NOT_FOUND;
                }
            }
        }

        if (!hasSeenKey && item.msgTime > 0) {
            return (windowMatchedNull || windowSaturated) ? DB_NOT_FOUND_TRUNCATED : LOCAL_NOT_FOUND;
        }

        // 仅对内存曾见过的消息或极少数无时间戳的同步记录，向前追加最多 2 页（共 ~600 条）核实 DB 真相
        final int MAX_BACK_PAGES = 2;
        long curToTime = extractMinPositiveMsgTime(latest);
        boolean exhaustReached = false;
        boolean pageTruncated = false;
        for (int p = 0; p < MAX_BACK_PAGES && curToTime > 0L; p++) {
            List<MsgRecord> page = runQueryFilterExSync(
                    service, item.chatType, item.peerUid, 0L, curToTime, pageSize);
            if (page == null) {
                pageTruncated = true;
                break;
            }
            int hit = matchInList(page, item.msgSeq, item.msgTime, item.msgRandom);
            if (hit != LOCAL_NOT_FOUND) {
                return hit;
            }
            if (page.size() < pageSize) {
                exhaustReached = true;
                break;
            }
            long nextMin = extractMinPositiveMsgTime(page);
            if (nextMin <= 0L || nextMin >= curToTime) {
                pageTruncated = true;
                break;
            }
            curToTime = nextMin;
        }
        return (exhaustReached && !pageTruncated) ? LOCAL_NOT_FOUND : DB_NOT_FOUND_TRUNCATED;
    }

    /**
     * 查询 QQNT 本地数据库 (nt_msg.db) 与内存接收/拦截缓存，判断原消息是否已存在。
     * 严禁使用会触发网络漫游拉取的接口，也绝不走早已失效的旧版 IMessageFacade。
     */
    static int queryLocalDbOnly(IQQNTWrapperSession session, AntiRevokeProtoHelper.RecallItem item) {
        if (session == null || item == null || item.peerUid == null || item.peerUid.isEmpty()) {
            return DB_QUERY_FAILED;
        }
        IKernelMsgService service = resolveMsgService(session);
        if (service == null) return DB_QUERY_FAILED;

        initDbQueryReflectionIfNeeded(service);

        final int PAGE_SIZE = 200;
        List<MsgRecord> latest = runQueryFilterExSync(service, item.chatType, item.peerUid, 0L, 0L, PAGE_SIZE);
        if (latest != null) {
            int hit = matchInList(latest, item.msgSeq, item.msgTime, item.msgRandom);
            if (hit != LOCAL_NOT_FOUND) {
                return hit;
            }
            if (latest.size() < PAGE_SIZE) {
                return LOCAL_NOT_FOUND;
            }
            boolean hasSeenKey = (item.msgSeq > 0)
                    && sSeenMsgCache.contains(buildKey(item.chatType, item.peerUid, item.msgSeq));
            return scanWindowAndVerifyBack(service, item, latest, hasSeenKey, PAGE_SIZE);
        }

        List<MsgRecord> fallback = runLatestDbMsgsSync(service, item.chatType, item.peerUid, 150);
        if (fallback == null) return DB_QUERY_FAILED;
        int hit = matchInList(fallback, item.msgSeq, item.msgTime, item.msgRandom);
        if (hit != LOCAL_NOT_FOUND) {
            return hit;
        }
        return (fallback.size() >= 150) ? DB_NOT_FOUND_TRUNCATED : LOCAL_NOT_FOUND;
    }

    static int queryLocalMsgState(IQQNTWrapperSession session, AntiRevokeProtoHelper.RecallItem item) {
        if (item == null || item.peerUid == null || item.peerUid.isEmpty()) return LOCAL_NOT_FOUND;

        if (item.msgSeq > 0) {
            String revKey = buildKey(item.chatType, item.peerUid, item.msgSeq);
            PacketDbScope scope = sPacketDbScope.get();
            if (scope != null && scope.emittedKeys.contains(revKey)) {
                return LOCAL_EXISTS_GRAYTIP;
            }
        }

        // 优先查询真实本地 NT 数据库，防止内存缓存掩盖已被原生撤回灰条覆盖的记录
        int dbState = queryLocalDbOnly(session, item);
        if (dbState == LOCAL_EXISTS_INTACT || dbState == LOCAL_EXISTS_GRAYTIP) {
            return dbState;
        }

        if (item.msgSeq > 0) {
            String revKey = buildKey(item.chatType, item.peerUid, item.msgSeq);
            if (isAlreadyRevoked(revKey)) {
                return LOCAL_EXISTS_GRAYTIP;
            }
            if (dbState == DB_NOT_FOUND_TRUNCATED && sSeenMsgCache.contains(revKey)) {
                return LOCAL_EXISTS_INTACT;
            }
        } else if (item.msgTime > 0) {
            String altKey = buildAltTimeKey(item.chatType, item.peerUid, item.msgTime, item.msgRandom);
            if (isAlreadyRevoked(altKey)) {
                return LOCAL_EXISTS_GRAYTIP;
            }
        }
        return LOCAL_NOT_FOUND;
    }
}
