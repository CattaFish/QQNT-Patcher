package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import android.content.SharedPreferences;
import com.tencent.mobileqq.qroute.QRoute;
import com.tencent.qqnt.kernel.nativeinterface.IAddJsonGrayTipMsgCallback;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService;
import com.tencent.qqnt.kernel.nativeinterface.IMsgOperateCallback;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.kernelpublic.nativeinterface.Contact;
import com.tencent.qqnt.kernelpublic.nativeinterface.JsonGrayElement;
import com.tencent.qqnt.ntrelation.friendsinfo.api.IFriendsInfoService;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.plugin.MsgSender;
import com.tencent.qqnt.patch.util.MiniProto;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.relation.common.api.IRelationNTUinAndUidApi;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class AntiRevokeModule implements IPatchModule {

    private static final String TAG = "AntiRevoke";
    private static final String CMD_MSG_PUSH = "trpc.msg.olpush.OlPushService.MsgPush";
    private static final String CMD_SYNC_PUSH = "trpc.msg.register_proxy.RegisterProxy.InfoSyncPush";
    private static final String CMD_GROUP_SYNC_PUSH = "trpc.msg.register_proxy.RegisterProxy.GroupMsgPush";
    private static final String CMD_C2C_SYNC_PUSH = "trpc.msg.register_proxy.RegisterProxy.C2cMsgPush";
    private static final String CMD_SSO_INFO_SYNC = "trpc.msg.register_proxy.RegisterProxy.SsoInfoSync";
    private static final String CMD_SSO_BATCH_GET_C2C = "trpc.msg.register_proxy.RegisterProxy.SsoBatchGetC2cMsg";
    private static final String CMD_SSO_SYNC_GROUP = "trpc.msg.register_proxy.RegisterProxy.SsoSyncGroupMsg";
    private static final String CMD_SSO_SYNC_PUSH_NOTIFY = "trpc.msg.register_proxy.RegisterProxy.SsoSyncPushNotifyMsg";
    private static final String CMD_SSO_SYNC_MSG_NOTIFY = "trpc.msg.register_proxy.RegisterProxy.SsoSyncMsgNotify";
    private static final String CMD_SSO_GET_C2C_MSG = "trpc.msg.register_proxy.RegisterProxy.SsoGetC2cMsg";
    private static final String CMD_SSO_GET_ROAM_MSG = "trpc.msg.register_proxy.RegisterProxy.SsoGetRoamMsg";
    private static final String CMD_SSO_GET_GROUP_MSG = "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupMsg";
    private static final String CMD_SSO_GET_GROUP_SYS_MSG = "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupSysMsg";
    private static final String CMD_SSO_GET_GROUP_MSG_BY_SEQS = "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupMsgBySeqs";
    private static final String CMD_SSO_GET_GROUP_SHARE_MSG = "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupShareMsg";

    private static final long BUSI_ID_C2C = 2021L;
    private static final long BUSI_ID_GROUP = 2022L;

    // 0x857 通知总线中，群消息撤回的专属枚举值 (opt_enum_type == 7)
    private static final int ENUM_TYPE_GROUP_RECALL = 7;

    private static final int CMD_GROUP_SYS = 0x2DC;
    private static final int SUB_GROUP_RECALL = 0x11;
    private static final int CMD_C2C_SYS = 0x210;
    private static final int SUB_C2C_RECALL = 0x8A;

    private static final String PREF_NAME = "qqnt_patch_anti_revoke";
    private static final String PREF_KEY_HISTORY = "revoked_keys";
    private static final int MAX_REVOKED_CACHE = 500;
    private static final int MAX_SEEN_CACHE = 4096;
    private static final long DB_QUERY_TIMEOUT_MS = 1500L;

    private static final int DB_NOT_FOUND_TRUNCATED = -2;
    private static final int DB_QUERY_FAILED = -1;
    private static final int LOCAL_NOT_FOUND = 0;
    private static final int LOCAL_EXISTS_INTACT = 1;
    private static final int LOCAL_EXISTS_GRAYTIP = 2;

    private static volatile String sCachedSelfUin = "";
    private static volatile String sCachedSelfUid = "";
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

    private static volatile Class<?> sGrayTipExtCachedCls = null;
    private static volatile boolean sGrayTipExtAttempted = false;
    private static volatile Constructor<?> sJsonGrayMsgInfoCtor = null;
    private static volatile Method sAddLocalJsonGrayTipMsgExtM = null;

    private static volatile ClassLoader sServerTimeCachedCl = null;
    private static volatile boolean sServerTimeAttempted = false;
    private static volatile Method sGetServerTimeMillisM = null;

    private static final Object sClockLock = new Object();
    private static long sHighestSrvSec = 0L;
    private static long sRollbackUntilSec = 0L;
    private static final ThreadLocal<String> sSyncDbScannedPeer = new ThreadLocal<String>();

    @Override public String getId() { return "anti_revoke"; }
    @Override public String getName() { return "消息防撤回"; }
    @Override public boolean defaultEnabled() { return false; }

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

    private static final class C2cOrderSnapshot {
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

    @Override
    public void onInit(Context context) {
        ensureRevokedPrefsLoaded(context);
    }

    @Override
    public void onRecvMsg(List<MsgRecord> msgList) {
        if (msgList == null || msgList.isEmpty()) return;
        boolean hasC2c = false;
        for (MsgRecord rec : msgList) {
            if (rec == null || rec.peerUid == null || rec.peerUid.isEmpty()) {
                continue;
            }
            if (rec.chatType == 1) {
                hasC2c = true;
                recordC2cSnapshot(rec, true);
            }
            if (rec.msgSeq <= 0) {
                continue;
            }
            String key = buildKey(rec.chatType, rec.peerUid, rec.msgSeq);
            if (!isRecallTipRecord(rec)) {
                sSeenMsgCache.add(key);
            } else {
                sSeenMsgCache.remove(key);
            }
        }
        if (hasC2c) {
            updateAndCheckClockRollback(getServerTimeSeconds(null));
        }
    }

    private static boolean isSyncOrPullReplyCmd(String cmd) {
        return CMD_SSO_INFO_SYNC.equals(cmd)
                || CMD_SSO_BATCH_GET_C2C.equals(cmd)
                || CMD_SSO_SYNC_GROUP.equals(cmd)
                || CMD_SSO_SYNC_PUSH_NOTIFY.equals(cmd)
                || CMD_SSO_SYNC_MSG_NOTIFY.equals(cmd)
                || CMD_SSO_GET_C2C_MSG.equals(cmd)
                || CMD_SSO_GET_ROAM_MSG.equals(cmd)
                || CMD_SSO_GET_GROUP_MSG.equals(cmd)
                || CMD_SSO_GET_GROUP_SYS_MSG.equals(cmd)
                || CMD_SSO_GET_GROUP_MSG_BY_SEQS.equals(cmd)
                || CMD_SSO_GET_GROUP_SHARE_MSG.equals(cmd);
    }

    @Override
    public byte[] onSendSSOReply(IQQNTWrapperSession session, String cmd, int ssoRetCode, byte[] pbBuffer) {
        if (cmd == null || pbBuffer == null || pbBuffer.length < 5) return pbBuffer;
        if (!isSyncOrPullReplyCmd(cmd)) return pbBuffer;
        if (!hasRecallSignature(pbBuffer)) return pbBuffer;
        return filterProtoTree(session, pbBuffer, CMD_SSO_SYNC_MSG_NOTIFY.equals(cmd));
    }

    @Override
    public byte[] onMsfPush(IQQNTWrapperSession session, String cmd, byte[] buf) {
        if (cmd == null || buf == null) return buf;

        // 1. 在线实时推送 (MsgPush)
        if (CMD_MSG_PUSH.equals(cmd)) {
            return handleMsgPushPacket(session, buf);
        }

        // 2. 漫游离线同步与增量补拉推送 (InfoSyncPush / GroupMsgPush / C2cMsgPush)
        if (CMD_SYNC_PUSH.equals(cmd)
                || CMD_GROUP_SYNC_PUSH.equals(cmd)
                || CMD_C2C_SYNC_PUSH.equals(cmd)) {
            if (hasRecallSignature(buf)) {
                return filterProtoTree(session, buf, false);
            }
            return buf;
        }

        return buf;
    }

    private static byte[] handleMsgPushPacket(IQQNTWrapperSession session, byte[] buf) {
        int revokeType = checkRevokeType(buf);
        boolean dropField1 = false;
        if (revokeType != 0) {
            try {
                dropField1 = processRecall(session, buf, revokeType);
            } catch (Throwable t) {
                PLog.e(TAG, "处理实时撤回异常", t);
            }
        }

        byte[] field5 = MiniProto.getBytes(buf, 5);
        byte[] field7 = MiniProto.getBytes(buf, 7);
        boolean hasField7Recall = (field7 != null && hasRecallSignature(field7));

        if (dropField1 && field5 == null && !hasField7Recall) {
            return null;
        }
        if (!dropField1 && !hasField7Recall) {
            return buf;
        }

        byte[] out = buf;
        if (dropField1) {
            byte[] stripped = removeField(out, 1);
            if (stripped != null) out = stripped;
        }
        if (hasField7Recall) {
            out = filterProtoTree(session, out, true);
        }
        if (MiniProto.getBytes(out, 1) == null
                && MiniProto.getBytes(out, 5) == null
                && MiniProto.getBytes(out, 7) == null) {
            return null;
        }
        return out;
    }

    private static int checkRevokeType(byte[] buf) {
        if (buf == null || buf.length < 5) return 0;
        byte[] qqMsg = MiniProto.getBytes(buf, 1);
        return parseQQMsgRevokeType(qqMsg);
    }

    private static int parseQQMsgRevokeType(byte[] qqMsg) {
        if (qqMsg == null || qqMsg.length < 5) return 0;
        byte[] contentHead = null;
        byte[] msgBody = null;
        try {
            MiniProto.Reader reader = new MiniProto.Reader(qqMsg);
            while (reader.hasMore()) {
                long tag = reader.readVarint();
                int wire = (int) (tag & 7);
                int fn = (int) (tag >>> 3);
                if (wire == 2) {
                    byte[] val = reader.readBytes();
                    if (val == null) break;
                    if (fn == 2) contentHead = val;
                    else if (fn == 3) msgBody = val;
                } else if (wire == 0) {
                    reader.readVarint();
                } else if (wire == 1) {
                    reader.skip(8);
                } else if (wire == 5) {
                    reader.skip(4);
                } else {
                    return 0;
                }
            }
        } catch (Throwable ignored) {
            return 0;
        }
        if (contentHead == null || msgBody == null) {
            return 0;
        }
        long cmd = MiniProto.getVarint(contentHead, 1);
        long subCmd = MiniProto.getVarint(contentHead, 2);
        if (cmd == CMD_GROUP_SYS && subCmd == SUB_GROUP_RECALL) return 1;
        if (cmd == CMD_C2C_SYS && subCmd == SUB_C2C_RECALL) return 2;
        return 0;
    }

    private static boolean hasRecallSignature(byte[] data) {
        if (data == null || data.length < 5) return false;
        boolean hasGroupCmd = false;
        boolean hasGroupSub = false;
        boolean hasC2cCmd = false;
        boolean hasC2cSub = false;
        int len = data.length;
        for (int i = 0; i <= len - 2; i++) {
            int b0 = data[i] & 0xFF;
            if (b0 == 0x08 && i + 2 < len) {
                int b1 = data[i + 1] & 0xFF;
                int b2 = data[i + 2] & 0xFF;
                if (b1 == 0xDC && b2 == 0x05) hasGroupCmd = true;
                else if (b1 == 0x90 && b2 == 0x04) hasC2cCmd = true;
            } else if (b0 == 0x10) {
                int b1 = data[i + 1] & 0xFF;
                if (b1 == 0x11) hasGroupSub = true;
                else if (b1 == 0x8A && i + 2 < len && (data[i + 2] & 0xFF) == 0x01) hasC2cSub = true;
            }
            if ((hasGroupCmd && hasGroupSub) || (hasC2cCmd && hasC2cSub)) {
                return true;
            }
        }
        return false;
    }

    private static class RecallItem {
        final int chatType; // 1 = C2C, 2 = Group
        final String peerUid;
        final String operatorUid;
        final String senderUid;
        final long msgSeq;
        final long msgTime;
        final long msgRandom;
        final byte[] rawSubItem;

        RecallItem(int chatType, String peerUid, String operatorUid, String senderUid,
                   long msgSeq, long msgTime, long msgRandom, byte[] rawSubItem) {
            this.chatType = chatType;
            this.peerUid = peerUid;
            this.operatorUid = operatorUid;
            this.senderUid = senderUid;
            this.msgSeq = msgSeq;
            this.msgTime = msgTime;
            this.msgRandom = msgRandom;
            this.rawSubItem = rawSubItem;
        }
    }

    private static String buildKey(int chatType, String peerUid, long msgSeq) {
        String myUin = AppContext.getCurrentUin();
        return (myUin != null ? myUin : "") + "_" + chatType + "_" + peerUid + "_" + msgSeq;
    }

    private static String buildAltTimeKey(int chatType, String peerUid, long msgTime, long msgRandom) {
        String myUin = AppContext.getCurrentUin();
        return (myUin != null ? myUin : "") + "_" + chatType + "_" + peerUid + "_t" + msgTime + "_r" + msgRandom;
    }

    private static void ensureRevokedPrefsLoaded(Context context) {
        if (sPrefsLoaded) return;
        Context ctx = context != null ? context : AppContext.get();
        if (ctx == null) return;
        synchronized (AntiRevokeModule.class) {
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

    private static boolean isAlreadyRevoked(String key) {
        if (key == null || key.isEmpty()) return false;
        ensureRevokedPrefsLoaded(null);
        return sRevokedCache.contains(key);
    }

    private static boolean markRevoked(String key) {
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

    private static String resolveSelfUid(byte[] fallbackHeaderBytes) {
        String myUin = AppContext.getCurrentUin();
        if (myUin != null && !myUin.isEmpty()) {
            if (myUin.equals(sCachedSelfUin) && !sCachedSelfUid.isEmpty()) {
                return sCachedSelfUid;
            }
            try {
                String uid = MsgSender.getUidFromUin(myUin);
                if (uid != null && !uid.isEmpty()) {
                    sCachedSelfUin = myUin;
                    sCachedSelfUid = uid;
                    return uid;
                }
            } catch (Throwable ignored) {}
        }
        if (fallbackHeaderBytes != null) {
            String hTo = MiniProto.getString(fallbackHeaderBytes, 6);
            String hFrom = MiniProto.getString(fallbackHeaderBytes, 2);
            if (myUin != null && !myUin.isEmpty()) {
                long fromUin = MiniProto.getVarint(fallbackHeaderBytes, 1);
                if (myUin.equals(String.valueOf(fromUin)) && !hFrom.isEmpty()) {
                    return hFrom;
                }
            }
            if (!hTo.isEmpty()) return hTo;
        }
        return "";
    }

    private static boolean isSelfOperator(String operatorUid, byte[] fallbackHeaderBytes) {
        if (operatorUid == null || operatorUid.isEmpty()) return false;
        String selfUid = resolveSelfUid(fallbackHeaderBytes);
        return selfUid != null && !selfUid.isEmpty() && selfUid.equals(operatorUid);
    }

    private static byte[] unwrapGroup0x2dcBody(byte[] opBytes) {
        if (opBytes == null || opBytes.length == 0) return opBytes;
        if (opBytes.length > 7) {
            int bodyLen = ((opBytes[5] & 0xFF) << 8) | (opBytes[6] & 0xFF);
            if (bodyLen == opBytes.length - 7) {
                return MiniProto.subArray(opBytes, 7);
            }
            byte[] skipped = MiniProto.subArray(opBytes, 7);
            if (MiniProto.getBytes(skipped, 11) != null
                    || MiniProto.getVarint(skipped, 1) == ENUM_TYPE_GROUP_RECALL) {
                return skipped;
            }
        }
        return opBytes;
    }

    private static long parseGroupCode(byte[] notifyBody, byte[] headerBytes, byte[] rawOpBytes) {
        long g4 = MiniProto.getVarint(notifyBody, 4);
        if (g4 > 10000L) return g4;
        if (headerBytes != null) {
            byte[] groupHead = MiniProto.getBytes(headerBytes, 8);
            if (groupHead != null) {
                long gh = MiniProto.getVarint(groupHead, 1);
                if (gh > 10000L) return gh;
            }
            String gCodeStr = MiniProto.getString(headerBytes, 2);
            if (gCodeStr != null && gCodeStr.matches("\\d+")) {
                try {
                    long parsed = Long.parseLong(gCodeStr);
                    if (parsed > 10000L) return parsed;
                } catch (Throwable ignored) {}
            }
            long gCodeVal = MiniProto.getVarint(headerBytes, 1);
            if (gCodeVal > 10000L) return gCodeVal;
        }
        if (rawOpBytes != null && rawOpBytes.length > 7) {
            long u32 = ((long) (rawOpBytes[0] & 0xFF) << 24)
                    | ((long) (rawOpBytes[1] & 0xFF) << 16)
                    | ((long) (rawOpBytes[2] & 0xFF) << 8)
                    | (long) (rawOpBytes[3] & 0xFF);
            if (u32 > 10000L) return u32;
        }
        return 0L;
    }

    private static List<RecallItem> extractGroupRecalls(byte[] qqMsg) {
        List<RecallItem> items = new ArrayList<>();
        if (qqMsg == null) return items;
        try {
            byte[] headerBytes = MiniProto.getBytes(qqMsg, 1);
            byte[] bodyBytes = MiniProto.getBytes(qqMsg, 3);
            byte[] opBytes = bodyBytes != null ? MiniProto.getBytes(bodyBytes, 2) : null;
            if (opBytes == null || opBytes.length == 0) return items;

            byte[] notifyBody = unwrapGroup0x2dcBody(opBytes);
            long optEnumType = MiniProto.getVarint(notifyBody, 1);
            byte[] tag11 = MiniProto.getBytes(notifyBody, 11);
            if (tag11 == null || tag11.length == 0) return items;
            if (optEnumType != 0 && optEnumType != ENUM_TYPE_GROUP_RECALL) return items;

            long groupCode = parseGroupCode(notifyBody, headerBytes, opBytes);
            if (groupCode <= 10000L) return items;

            String peerUid = String.valueOf(groupCode);
            String operatorUid = MiniProto.getString(tag11, 1);

            MiniProto.Reader r = new MiniProto.Reader(tag11);
            while (r.hasMore()) {
                long tag = r.readVarint();
                int wire = (int) (tag & 7);
                int fn = (int) (tag >>> 3);
                if (wire == 2) {
                    byte[] meta = r.readBytes();
                    if (meta == null) break;
                    if (fn == 3) {
                        long seq = MiniProto.getVarint(meta, 1);
                        long rand = MiniProto.getVarint(meta, 2);
                        long time = MiniProto.getVarint(meta, 3);
                        String senderUid = MiniProto.getString(meta, 6);
                        if (senderUid.isEmpty()) senderUid = operatorUid;
                        if (seq > 0) {
                            items.add(new RecallItem(2, peerUid, operatorUid, senderUid, seq, time, rand, meta));
                        }
                    }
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
        } catch (Throwable ignored) {}
        return items;
    }

    private static List<RecallItem> extractC2CRecalls(byte[] qqMsg) {
        List<RecallItem> items = new ArrayList<>();
        if (qqMsg == null) return items;
        try {
            byte[] headerBytes = MiniProto.getBytes(qqMsg, 1);
            byte[] bodyBytes = MiniProto.getBytes(qqMsg, 3);
            byte[] opBytes = bodyBytes != null ? MiniProto.getBytes(bodyBytes, 2) : null;
            if (opBytes == null || opBytes.length == 0) return items;

            String selfUid = resolveSelfUid(headerBytes);
            String myUin = AppContext.getCurrentUin();

            MiniProto.Reader r = new MiniProto.Reader(opBytes);
            while (r.hasMore()) {
                long tag = r.readVarint();
                int wire = (int) (tag & 7);
                int fn = (int) (tag >>> 3);
                if (wire == 2) {
                    byte[] info = r.readBytes();
                    if (info == null) break;
                    if (fn == 1) {
                        // 区分新版 UID 字符串与旧版 UIN varint 编码
                        boolean legacyNumeric = isFirstFieldVarint(info, 1);
                        String fromUid;
                        String toUid;
                        long seq;
                        long rand;
                        long time;
                        if (!legacyNumeric) {
                            fromUid = MiniProto.getString(info, 1);
                            toUid = MiniProto.getString(info, 2);
                            rand = MiniProto.getVarint(info, 4);
                            time = MiniProto.getVarint(info, 5);
                            seq = MiniProto.getVarint(info, 20);
                            if (seq <= 0) seq = MiniProto.getVarint(info, 3);
                        } else {
                            long fromUin = MiniProto.getVarint(info, 1);
                            long toUin = MiniProto.getVarint(info, 2);
                            seq = MiniProto.getVarint(info, 20);
                            if (seq <= 0) seq = MiniProto.getVarint(info, 3);
                            rand = MiniProto.getVarint(info, 4);
                            time = MiniProto.getVarint(info, 5);
                            fromUid = uinToUidSafe(fromUin);
                            toUid = uinToUidSafe(toUin);
                            if (fromUid.isEmpty() && myUin != null && myUin.equals(String.valueOf(fromUin))) {
                                fromUid = selfUid;
                            }
                            if (toUid.isEmpty() && myUin != null && myUin.equals(String.valueOf(toUin))) {
                                toUid = selfUid;
                            }
                        }

                        if (fromUid.isEmpty() && headerBytes != null) {
                            fromUid = MiniProto.getString(headerBytes, 2);
                            if (fromUid.isEmpty()) {
                                fromUid = uinToUidSafe(MiniProto.getVarint(headerBytes, 1));
                            }
                        }
                        if (toUid.isEmpty() && headerBytes != null) {
                            toUid = MiniProto.getString(headerBytes, 6);
                            if (toUid.isEmpty()) {
                                toUid = uinToUidSafe(MiniProto.getVarint(headerBytes, 5));
                            }
                        }

                        String operatorUid = fromUid;
                        String peerUid;
                        if (selfUid != null && !selfUid.isEmpty() && selfUid.equals(fromUid) && !toUid.isEmpty()) {
                            peerUid = toUid;
                        } else if (!fromUid.isEmpty()) {
                            peerUid = fromUid;
                        } else {
                            peerUid = toUid;
                        }

                        if (!peerUid.isEmpty() && (seq > 0 || time > 0)) {
                            items.add(new RecallItem(1, peerUid, operatorUid, operatorUid, seq, time, rand, info));
                        }
                    }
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
        } catch (Throwable ignored) {}
        return items;
    }

    private static boolean isFirstFieldVarint(byte[] data, int fieldNum) {
        if (data == null || data.length == 0) return false;
        try {
            MiniProto.Reader reader = new MiniProto.Reader(data);
            while (reader.hasMore()) {
                long tag = reader.readVarint();
                int wire = (int) (tag & 7);
                int fn = (int) (tag >>> 3);
                if (fn == fieldNum) {
                    return wire == 0;
                }
                if (wire == 0) reader.readVarint();
                else if (wire == 2) reader.readBytes();
                else if (wire == 1) reader.skip(8);
                else if (wire == 5) reader.skip(4);
                else return false;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static String uinToUidSafe(long uin) {
        if (uin <= 10000L) return "";
        try {
            String uid = MsgSender.getUidFromUin(String.valueOf(uin));
            return uid != null ? uid : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static IKernelMsgService resolveMsgService(IQQNTWrapperSession session) {
        if (session != null) {
            try {
                IKernelMsgService svc = session.getMsgService();
                if (svc != null) return svc;
            } catch (Throwable ignored) {}
        }
        return MsgSender.getMsgService();
    }

    private static void initRecordFieldsIfNeeded(Class<?> recClz) {
        if (sRecordFieldsInit || recClz == null) return;
        synchronized (AntiRevokeModule.class) {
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

    private static boolean isRecallTipRecord(MsgRecord rec) {
        if (rec == null) return false;
        initRecordFieldsIfNeeded(rec.getClass());
        int msgType = getIntFieldSafe(sFieldMsgType, rec, 0);
        long recallTime = getLongFieldSafe(sFieldRecallTime, rec, 0L);
        return msgType == 5 || recallTime > 0L;
    }

    private static void initDbQueryReflectionIfNeeded(IKernelMsgService service) {
        ClassLoader cl = service.getClass().getClassLoader();
        if (cl == sCachedKernelCl && (sQueryMsgsWithFilterExM != null || sGetLatestDbMsgsM != null)) {
            return;
        }
        synchronized (AntiRevokeModule.class) {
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

    private static List<MsgRecord> runQueryFilterExSync(
            IKernelMsgService service, int chatType, String peerUid,
            long fromTime, long toTime, int pageLimit) {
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
        return resultRef.get();
    }

    private static List<MsgRecord> runLatestDbMsgsSync(
            IKernelMsgService service, int chatType, String peerUid, int count) {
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
        return resultRef.get();
    }

    private static int matchInList(List<MsgRecord> list, long msgSeq, long msgTime, long msgRandom) {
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

    private static int compareOrderPair(long timeA, long idA, long timeB, long idB) {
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

    private static void recordC2cSnapshot(MsgRecord rec, boolean fromLiveRecv) {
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

    private static void updateTailSnapshot(String peerUid, C2cOrderSnapshot next) {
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

    private static C2cOrderSnapshot findCachedC2cTarget(String peerUid, long msgSeq, long msgTime, long msgRandom) {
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

    private static C2cOrderSnapshot getC2cTailOrder(String peerUid) {
        if (peerUid == null || peerUid.isEmpty()) return null;
        synchronized (sC2cTailOrderCache) {
            return sC2cTailOrderCache.get(peerUid);
        }
    }

    private static boolean updateAndCheckClockRollback(long srvSec) {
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

    private static Class<?> loadClassSafe(ClassLoader cl, String name, Class<?> fallback) {
        if (cl != null) {
            try {
                return cl.loadClass(name);
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static long getServerTimeSeconds(IKernelMsgService service) {
        ClassLoader cl = (service != null)
                ? service.getClass().getClassLoader()
                : AntiRevokeModule.class.getClassLoader();
        if (!sServerTimeAttempted || cl != sServerTimeCachedCl) {
            synchronized (AntiRevokeModule.class) {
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

    private static void initGrayTipExtReflectionIfNeeded(IKernelMsgService service) {
        if (service == null) return;
        Class<?> serviceCls = service.getClass();
        if (sGrayTipExtAttempted && serviceCls == sGrayTipExtCachedCls) {
            return;
        }
        synchronized (AntiRevokeModule.class) {
            if (sGrayTipExtAttempted && serviceCls == sGrayTipExtCachedCls) {
                return;
            }
            ClassLoader cl = serviceCls.getClassLoader();
            sJsonGrayMsgInfoCtor = null;
            sAddLocalJsonGrayTipMsgExtM = null;
            try {
                Class<?> infoCls = loadClassSafe(
                        cl, "com.tencent.qqnt.kernel.nativeinterface.JsonGrayMsgInfo", null);
                if (infoCls == null) {
                    infoCls = Class.forName("com.tencent.qqnt.kernel.nativeinterface.JsonGrayMsgInfo");
                }
                Class<?> contactCls = loadClassSafe(
                        cl, "com.tencent.qqnt.kernelpublic.nativeinterface.Contact", Contact.class);
                Class<?> elementCls = loadClassSafe(
                        cl, "com.tencent.qqnt.kernelpublic.nativeinterface.JsonGrayElement", JsonGrayElement.class);
                Class<?> cbCls = loadClassSafe(
                        cl, "com.tencent.qqnt.kernel.nativeinterface.IAddJsonGrayTipMsgCallback",
                        IAddJsonGrayTipMsgCallback.class);
                sJsonGrayMsgInfoCtor = infoCls.getConstructor(
                        long.class, long.class, long.class, long.class, long.class);
                sJsonGrayMsgInfoCtor.setAccessible(true);
                sAddLocalJsonGrayTipMsgExtM = serviceCls.getMethod(
                        "addLocalJsonGrayTipMsgExt",
                        contactCls, infoCls, elementCls, boolean.class, boolean.class, cbCls);
                sAddLocalJsonGrayTipMsgExtM.setAccessible(true);
            } catch (Throwable t) {
                PLog.i(TAG, "initGrayTipExtReflectionIfNeeded failed, will fallback: " + t);
                sJsonGrayMsgInfoCtor = null;
                sAddLocalJsonGrayTipMsgExtM = null;
            }
            sGrayTipExtCachedCls = serviceCls;
            sGrayTipExtAttempted = true;
        }
    }

    private static boolean emitViaExtIfAvailable(IKernelMsgService msgService, Contact contact,
                                                 long tipMsgId, long tipMsgTime, JsonGrayElement grayElement) {
        initGrayTipExtReflectionIfNeeded(msgService);
        Constructor<?> infoCtor = sJsonGrayMsgInfoCtor;
        Method extM = sAddLocalJsonGrayTipMsgExtM;
        if (infoCtor == null || extM == null) {
            return false;
        }
        try {
            Object info = infoCtor.newInstance(tipMsgId, 0L, 0L, tipMsgTime, 0L);
            extM.invoke(msgService, contact, info, grayElement, Boolean.TRUE, Boolean.TRUE, null);
            return true;
        } catch (Throwable t) {
            PLog.i(TAG, "addLocalJsonGrayTipMsgExt invoke failed, will fallback: " + t);
            return false;
        }
    }

    /**
     * C2C UI filtering and c2c_msg_table both sort strictly by (msgTime, msgId).
     * Pin gray tip order >= tail message (and recalled target) to prevent live drops,
     * reverse placement above the recalled message, and self-hit on sequence jump.
     */
    private static void emitC2cGrayTip(IKernelMsgService msgService, Contact contact,
                                       JsonGrayElement grayElement, RecallItem item) {
        String peerUid = item.peerUid;
        C2cOrderSnapshot targetSnap = findCachedC2cTarget(peerUid, item.msgSeq, item.msgTime, item.msgRandom);
        C2cOrderSnapshot tailSnap = getC2cTailOrder(peerUid);

        String scannedPeer = sSyncDbScannedPeer.get();
        sSyncDbScannedPeer.remove();
        boolean syncedInThisCall = (peerUid != null && peerUid.equals(scannedPeer));
        boolean needDbQuery = !syncedInThisCall
                || targetSnap == null
                || tailSnap == null
                || tailSnap.needsDbRefresh;

        if (needDbQuery && peerUid != null && !peerUid.isEmpty()) {
            initDbQueryReflectionIfNeeded(msgService);
            List<MsgRecord> latest = runQueryFilterExSync(msgService, 1, peerUid, 0L, 0L, 20);
            if (latest == null || latest.isEmpty()) {
                latest = runLatestDbMsgsSync(msgService, 1, peerUid, 20);
            }
            if (latest != null) {
                for (MsgRecord rec : latest) {
                    if (rec == null || rec.chatType != 1) continue;
                    recordC2cSnapshot(rec, false);
                }
            }
            targetSnap = findCachedC2cTarget(peerUid, item.msgSeq, item.msgTime, item.msgRandom);
            tailSnap = getC2cTailOrder(peerUid);
        }

        long anchorTime = 0L;
        long anchorMsgId = 0L;
        boolean anchorLive = false;
        boolean anchorOverride = false;

        if (targetSnap != null) {
            anchorTime = targetSnap.msgTime;
            anchorMsgId = targetSnap.msgId;
            anchorLive = targetSnap.fromLiveRecv;
            anchorOverride = targetSnap.fromOverride;
        }
        if (tailSnap != null) {
            int cmp = compareOrderPair(tailSnap.msgTime, tailSnap.msgId, anchorTime, anchorMsgId);
            if (cmp > 0) {
                anchorTime = tailSnap.msgTime;
                anchorMsgId = tailSnap.msgId;
                anchorLive = tailSnap.fromLiveRecv;
                anchorOverride = tailSnap.fromOverride;
            } else if (cmp == 0) {
                anchorLive = anchorLive || tailSnap.fromLiveRecv;
                anchorOverride = anchorOverride || tailSnap.fromOverride;
            }
        }
        if (item.msgTime > anchorTime) {
            anchorTime = item.msgTime;
            anchorMsgId = 0L;
            anchorLive = false;
            anchorOverride = false;
        }

        long srvSec = getServerTimeSeconds(msgService);
        boolean rollbackSuspected = updateAndCheckClockRollback(srvSec);
        long nowSec = (srvSec > 0L) ? srvSec : (System.currentTimeMillis() / 1000L);
        long tipMsgTime = (anchorTime > 0L) ? Math.max(anchorTime, nowSec) : nowSec;
        long tipMsgId = 0L;

        if (anchorTime > 0L && tipMsgTime == anchorTime && anchorMsgId > 0L) {
            long anchorSec = anchorMsgId >>> 32;
            boolean canUseCppCreateMsgId = (srvSec > 0L)
                    && (srvSec >= anchorSec)
                    && anchorLive
                    && !anchorOverride
                    && !rollbackSuspected;
            if (!canUseCppCreateMsgId) {
                tipMsgId = (anchorMsgId < Long.MAX_VALUE) ? (anchorMsgId + 1L) : Long.MAX_VALUE;
            }
        }

        if (emitViaExtIfAvailable(msgService, contact, tipMsgId, tipMsgTime, grayElement)) {
            if (tipMsgId > 0L) {
                updateTailSnapshot(peerUid, new C2cOrderSnapshot(
                        tipMsgTime, tipMsgId, 0L, false, true, false));
            } else {
                long estId = (anchorTime == tipMsgTime && anchorMsgId > 0L && anchorMsgId < Long.MAX_VALUE)
                        ? (anchorMsgId + 1L) : 0L;
                updateTailSnapshot(peerUid, new C2cOrderSnapshot(
                        tipMsgTime, estId, 0L, anchorLive, false, true));
            }
            return;
        }

        msgService.addLocalJsonGrayTipMsg(contact, grayElement, true, true, null);
    }

    /**
     * 查询 QQNT 本地数据库 (nt_msg.db) 与内存接收/拦截缓存，判断原消息是否已存在。
     * 严禁使用会触发网络漫游拉取的接口，也绝不走早已失效的旧版 IMessageFacade。
     */
    private static int queryLocalDbOnly(IQQNTWrapperSession session, RecallItem item) {
        if (session == null || item == null || item.peerUid == null || item.peerUid.isEmpty()) {
            return DB_QUERY_FAILED;
        }
        IKernelMsgService service = resolveMsgService(session);
        if (service == null) return DB_QUERY_FAILED;

        initDbQueryReflectionIfNeeded(service);

        List<MsgRecord> latest = runQueryFilterExSync(service, item.chatType, item.peerUid, 0L, 0L, 200);
        if (latest != null) {
            int hit = matchInList(latest, item.msgSeq, item.msgTime, item.msgRandom);
            if (hit != LOCAL_NOT_FOUND) {
                return hit;
            }
            if (latest.size() >= 150 && item.msgTime > 0) {
                long fromT = Math.max(0L, item.msgTime - 180L);
                long toT = item.msgTime + 180L;
                List<MsgRecord> window = runQueryFilterExSync(service, item.chatType, item.peerUid, fromT, toT, 100);
                if (window == null) {
                    return DB_NOT_FOUND_TRUNCATED;
                }
                hit = matchInList(window, item.msgSeq, item.msgTime, item.msgRandom);
                if (hit != LOCAL_NOT_FOUND) {
                    return hit;
                }
                return LOCAL_NOT_FOUND;
            }
            return (latest.size() >= 200 && item.msgTime <= 0) ? DB_NOT_FOUND_TRUNCATED : LOCAL_NOT_FOUND;
        }

        List<MsgRecord> fallback = runLatestDbMsgsSync(service, item.chatType, item.peerUid, 150);
        if (fallback == null) return DB_QUERY_FAILED;
        int hit = matchInList(fallback, item.msgSeq, item.msgTime, item.msgRandom);
        if (hit != LOCAL_NOT_FOUND) {
            return hit;
        }
        return (fallback.size() >= 150) ? DB_NOT_FOUND_TRUNCATED : LOCAL_NOT_FOUND;
    }

    private static int queryLocalMsgState(IQQNTWrapperSession session, RecallItem item) {
        if (item == null || item.peerUid == null || item.peerUid.isEmpty()) return LOCAL_NOT_FOUND;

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
            if (dbState != LOCAL_NOT_FOUND && sSeenMsgCache.contains(revKey)) {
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

    private static byte[] stripMatchingItemsFromSyncLeaf(byte[] qqMsg, int revokeType, Set<Integer> dropIndices) {
        try {
            byte[] bodyBytes = MiniProto.getBytes(qqMsg, 3);
            byte[] opBytes = bodyBytes != null ? MiniProto.getBytes(bodyBytes, 2) : null;
            if (opBytes == null) return null;

            byte[] newOpBytes;
            if (revokeType == 1) {
                byte[] notifyBody = unwrapGroup0x2dcBody(opBytes);
                byte[] tag11 = MiniProto.getBytes(notifyBody, 11);
                if (tag11 == null) return null;

                byte[] newTag11 = filterRepeatedSubField(tag11, 3, dropIndices);
                byte[] newNotifyBody = replaceFieldBytes(notifyBody, 11, newTag11);
                if (opBytes.length > 7 && notifyBody.length != opBytes.length) {
                    ByteArrayOutputStream opOut = new ByteArrayOutputStream();
                    opOut.write(opBytes, 0, 5);
                    opOut.write((newNotifyBody.length >>> 8) & 0xFF);
                    opOut.write(newNotifyBody.length & 0xFF);
                    opOut.write(newNotifyBody);
                    newOpBytes = opOut.toByteArray();
                } else {
                    newOpBytes = newNotifyBody;
                }
            } else {
                newOpBytes = filterRepeatedSubField(opBytes, 1, dropIndices);
            }

            byte[] newBody = replaceFieldBytes(bodyBytes, 2, newOpBytes);
            return replaceFieldBytes(qqMsg, 3, newBody);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] filterRepeatedSubField(byte[] data, int targetFn, Set<Integer> dropIndices) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MiniProto.Reader r = new MiniProto.Reader(data);
        int matchIdx = 0;
        while (r.hasMore()) {
            int start = r.getPos();
            long tag = r.readVarint();
            int wire = (int) (tag & 7);
            int fn = (int) (tag >>> 3);
            if (wire == 2) {
                byte[] sub = r.readBytes();
                if (sub == null) break;
                if (fn == targetFn) {
                    if (!dropIndices.contains(matchIdx++)) {
                        MiniProto.writeVarint(out, tag);
                        MiniProto.writeVarint(out, sub.length);
                        out.write(sub);
                    }
                    continue;
                }
                out.write(data, start, r.getPos() - start);
            } else if (wire == 0) {
                r.readVarint();
                out.write(data, start, r.getPos() - start);
            } else if (wire == 1) {
                r.skip(8);
                out.write(data, start, r.getPos() - start);
            } else if (wire == 5) {
                r.skip(4);
                out.write(data, start, r.getPos() - start);
            } else {
                break;
            }
        }
        return out.toByteArray();
    }

    private static byte[] removeField(byte[] data, int targetFn) {
        if (data == null || data.length == 0) return null;
        try {
            return rewriteFieldBytes(data, targetFn, null);
        } catch (Throwable t) {
            return data;
        }
    }

    private static byte[] replaceFieldBytes(byte[] data, int targetFn, byte[] replacement) throws Exception {
        return rewriteFieldBytes(data, targetFn, replacement);
    }

    private static byte[] rewriteFieldBytes(byte[] data, int targetFn, byte[] replacement) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MiniProto.Reader r = new MiniProto.Reader(data);
        boolean modified = false;
        while (r.hasMore()) {
            int start = r.getPos();
            long tag = r.readVarint();
            int wire = (int) (tag & 7);
            int fn = (int) (tag >>> 3);
            if (wire == 2) {
                int len = (int) r.readVarint();
                int valStart = r.getPos();
                if (len < 0 || valStart + len > data.length) {
                    return data;
                }
                r.skip(len);
                if (fn == targetFn) {
                    modified = true;
                    if (replacement != null) {
                        MiniProto.writeVarint(out, tag);
                        MiniProto.writeVarint(out, replacement.length);
                        out.write(replacement);
                    }
                } else {
                    out.write(data, start, r.getPos() - start);
                }
            } else if (wire == 0) {
                r.readVarint();
                if (fn == targetFn && replacement == null) {
                    modified = true;
                } else {
                    out.write(data, start, r.getPos() - start);
                }
            } else if (wire == 1) {
                r.skip(8);
                if (fn == targetFn && replacement == null) {
                    modified = true;
                } else {
                    out.write(data, start, r.getPos() - start);
                }
            } else if (wire == 5) {
                r.skip(4);
                if (fn == targetFn && replacement == null) {
                    modified = true;
                } else {
                    out.write(data, start, r.getPos() - start);
                }
            } else {
                return data;
            }
        }
        return (replacement != null || modified) ? out.toByteArray() : data;
    }

    /**
     * 过滤同步包内的 QQMsg 撤回叶子节点：
     * - 若整条撤回涉及的原消息均在本地 NT 数据库存在（含在线已拦截的），返回 null 表示整体抹除；
     * - 若同一条撤回包中混合了本地已存在与纯离线消息，仅剥离本地已存在项；
     * - 若本地均不存在（真离线撤回），原样放行让官方画原生灰条。
     */
    private static byte[] processRecallLeafInSync(IQQNTWrapperSession session, byte[] qqMsg, int revokeType) {
        List<RecallItem> items = (revokeType == 1)
                ? extractGroupRecalls(qqMsg)
                : extractC2CRecalls(qqMsg);
        if (items.isEmpty()) return qqMsg;

        byte[] headerBytes = MiniProto.getBytes(qqMsg, 1);
        Set<Integer> dropIndices = new java.util.HashSet<>();
        for (int i = 0; i < items.size(); i++) {
            RecallItem item = items.get(i);
            if (isSelfOperator(item.operatorUid, headerBytes)) {
                PLog.d(TAG, "同步流命中本人撤回 (" + item.peerUid + ", seq=" + item.msgSeq + ")，放行");
                continue;
            }
            sSyncDbScannedPeer.remove();
            int localState = queryLocalMsgState(session, item);
            if (localState != LOCAL_NOT_FOUND) {
                PLog.i(TAG, "同步流命中本地原消息 (type=" + item.chatType + ", peer=" + item.peerUid
                        + ", seq=" + item.msgSeq + ", state=" + localState + ")，拦截撤回");
                if (localState == LOCAL_EXISTS_INTACT) {
                    try {
                        emitInterceptGrayTipOnce(session, item);
                    } finally {
                        sSyncDbScannedPeer.remove();
                    }
                } else {
                    sSyncDbScannedPeer.remove();
                    if (item.msgSeq > 0) {
                        markRevoked(buildKey(item.chatType, item.peerUid, item.msgSeq));
                    }
                }
                dropIndices.add(i);
            } else {
                PLog.i(TAG, "同步流未命中本地原消息 (type=" + item.chatType + ", peer=" + item.peerUid
                        + ", seq=" + item.msgSeq + ")，放行离线撤回");
            }
        }

        if (dropIndices.isEmpty()) {
            return qqMsg;
        }
        if (dropIndices.size() >= items.size()) {
            return null;
        }
        byte[] rebuilt = stripMatchingItemsFromSyncLeaf(qqMsg, revokeType, dropIndices);
        return rebuilt != null ? rebuilt : null;
    }

    private static boolean tryFilterNotifyStorageLeaf(IQQNTWrapperSession session, byte[] sub,
                                                        ByteArrayOutputStream out, long tag) throws Exception {
        if (MiniProto.getBytes(sub, 1) == null || MiniProto.getBytes(sub, 3) != null) {
            return false;
        }
        byte[] originMsg = MiniProto.getBytes(sub, 2);
        int leafType = parseQQMsgRevokeType(originMsg);
        if (leafType == 0) {
            return false;
        }
        byte[] processed = processRecallLeafInSync(session, originMsg, leafType);
        if (processed == null) {
            // 整条 MsgNotifyStorage 的撤回均已拦截或已在本地灰条化，同时丢弃 MsgNotifyItem 与 origin_msg_pb
            return true;
        }
        byte[] rebuilt = (processed == originMsg) ? sub : replaceFieldBytes(sub, 2, processed);
        MiniProto.writeVarint(out, tag);
        MiniProto.writeVarint(out, rebuilt.length);
        out.write(rebuilt);
        return true;
    }

    private static byte[] filterProtoTree(IQQNTWrapperSession session, byte[] data, boolean allowNotifyStorage) {
        if (data == null || data.length == 0 || !hasRecallSignature(data)) return data;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MiniProto.Reader reader = new MiniProto.Reader(data);

            while (reader.hasMore()) {
                int start = reader.getPos();
                long tag = reader.readVarint();
                int wire = (int) (tag & 7);

                if (wire == 2) {
                    int l = (int) reader.readVarint();
                    int subStart = reader.getPos();
                    if (l >= 0 && subStart + l <= data.length) {
                        byte[] sub = MiniProto.subArray(data, subStart, l);
                        reader.skip(l);

                        int leafType = parseQQMsgRevokeType(sub);
                        if (leafType != 0) {
                            byte[] processed = processRecallLeafInSync(session, sub, leafType);
                            if (processed != null) {
                                MiniProto.writeVarint(out, tag);
                                MiniProto.writeVarint(out, processed.length);
                                out.write(processed);
                            }
                            continue;
                        }

                        if (allowNotifyStorage && hasRecallSignature(sub)
                                && tryFilterNotifyStorageLeaf(session, sub, out, tag)) {
                            continue;
                        }

                        if (hasRecallSignature(sub)) {
                            byte[] cleanedSub = filterProtoTree(session, sub, allowNotifyStorage);
                            MiniProto.writeVarint(out, tag);
                            MiniProto.writeVarint(out, cleanedSub.length);
                            out.write(cleanedSub);
                        } else {
                            out.write(data, start, reader.getPos() - start);
                        }
                    } else {
                        return data;
                    }
                } else if (wire == 0) {
                    reader.readVarint();
                    out.write(data, start, reader.getPos() - start);
                } else if (wire == 1) {
                    reader.skip(8);
                    out.write(data, start, reader.getPos() - start);
                } else if (wire == 5) {
                    reader.skip(4);
                    out.write(data, start, reader.getPos() - start);
                } else {
                    return data;
                }
            }
            return out.toByteArray();
        } catch (Throwable t) {
            return data;
        }
    }

    private static void emitInterceptGrayTipOnce(IQQNTWrapperSession session, RecallItem item) {
        if (item == null || item.peerUid == null || item.peerUid.isEmpty()) return;
        String revKey = (item.msgSeq > 0)
                ? buildKey(item.chatType, item.peerUid, item.msgSeq)
                : buildAltTimeKey(item.chatType, item.peerUid, item.msgTime, item.msgRandom);
        if (!markRevoked(revKey)) {
            return;
        }

        IKernelMsgService msgService = resolveMsgService(session);
        if (msgService == null) return;

        try {
            if (item.chatType == 2) {
                String myUin = AppContext.getCurrentUin();
                String selfUid = resolveSelfUid(null);
                String opUid = item.operatorUid != null ? item.operatorUid : "";
                String senderUid = (item.senderUid != null && !item.senderUid.isEmpty()) ? item.senderUid : opUid;
                String opUin = getUin(opUid);
                String opNick = getUserNickName(opUid, opUin);

                String json;
                if (!senderUid.isEmpty() && !senderUid.equals(opUid)) {
                    boolean isSenderSelf = (selfUid != null && !selfUid.isEmpty() && selfUid.equals(senderUid));
                    String senderUin = getUin(senderUid);
                    if (!isSenderSelf && myUin != null && !myUin.isEmpty() && myUin.equals(senderUin)) {
                        isSenderSelf = true;
                    }
                    String senderNick = isSenderSelf ? "我" : getUserNickName(senderUid, senderUin);
                    PLog.i(TAG, "拦截[管理代撤回]: 群=" + item.peerUid + ", 管理=" + opNick + ", 成员=" + senderNick + ", seq=" + item.msgSeq);
                    json = buildGroupAdminRecallJson(opUid, opUin, opNick, senderUid, senderUin, senderNick, item.msgSeq, isSenderSelf);
                } else {
                    PLog.i(TAG, "拦截[群成员撤回]: 群=" + item.peerUid + ", 人员=" + opNick + ", seq=" + item.msgSeq);
                    json = buildGroupClickableJson(opUid, opUin, opNick, item.msgSeq);
                }
                Contact contact = new Contact(2, item.peerUid, "");
                JsonGrayElement grayElement = new JsonGrayElement(BUSI_ID_GROUP, json, "", false, null);
                msgService.addLocalJsonGrayTipMsg(contact, grayElement, true, true, null);
            } else if (item.chatType == 1) {
                PLog.i(TAG, "拦截[私聊撤回]: 对方=" + item.peerUid + ", seq=" + item.msgSeq);
                String json = buildC2CClickableJson(item.msgSeq);
                Contact contact = new Contact(1, item.peerUid, "");
                JsonGrayElement grayElement = new JsonGrayElement(BUSI_ID_C2C, json, "", false, null);
                emitC2cGrayTip(msgService, contact, grayElement, item);
            }
        } catch (Throwable t) {
            PLog.d(TAG, "生成防撤回灰条异常: " + t.getMessage());
        }
    }

    /**
     * 解析撤回通知并实施拦截与灰条构建
     * @return true 代表确为他人发起的合法撤回，已成功拦截并生成灰条；
     *         false 代表非撤回通知、本人主动撤回或解析不合法，放行原包。
     */
    private static boolean processRecall(IQQNTWrapperSession session, byte[] buf, int revokeType) {
        if (session == null) return false;
        IKernelMsgService msgService = resolveMsgService(session);
        if (msgService == null) return false;

        byte[] qqMsgBytes = MiniProto.getBytes(buf, 1);
        if (qqMsgBytes == null) return false;

        byte[] headerBytes = MiniProto.getBytes(qqMsgBytes, 1);
        List<RecallItem> items = (revokeType == 1)
                ? extractGroupRecalls(qqMsgBytes)
                : extractC2CRecalls(qqMsgBytes);
        if (items.isEmpty()) return false;

        boolean interceptedAny = false;
        for (RecallItem item : items) {
            if (isSelfOperator(item.operatorUid, headerBytes)) {
                PLog.d(TAG, "本人主动执行撤回操作，放行原包");
                continue;
            }
            if (item.chatType == 2 && (item.operatorUid == null || item.operatorUid.isEmpty())) {
                continue;
            }
            if (item.msgSeq <= 0 && item.msgTime <= 0) {
                continue;
            }
            sSyncDbScannedPeer.remove();
            int dbState = queryLocalDbOnly(session, item);
            if (dbState == LOCAL_EXISTS_GRAYTIP) {
                sSyncDbScannedPeer.remove();
                PLog.i(TAG, "实时推流命中本地已撤回灰条 (type=" + item.chatType + ", peer=" + item.peerUid
                        + ", seq=" + item.msgSeq + ")，跳过重复灰条");
                if (item.msgSeq > 0) {
                    markRevoked(buildKey(item.chatType, item.peerUid, item.msgSeq));
                }
                interceptedAny = true;
                continue;
            }
            try {
                emitInterceptGrayTipOnce(session, item);
            } finally {
                sSyncDbScannedPeer.remove();
            }
            interceptedAny = true;
        }
        return interceptedAny;
    }

    private static String getUin(String uid) {
        if (uid == null || uid.isEmpty()) return "";
        try {
            IRelationNTUinAndUidApi api = QRoute.api(IRelationNTUinAndUidApi.class);
            if (api != null) {
                String uin = api.getUinFromUid(uid);
                if (uin != null && !uin.isEmpty() && !uin.equals("0")) return uin;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String getUserNickName(String uid, String uin) {
        if (uid == null || uid.isEmpty()) return "群成员";
        try {
            IFriendsInfoService service = QRoute.api(IFriendsInfoService.class);
            if (service != null) {
                String remark = service.getRemarkWithUid(uid, "");
                if (remark != null && !remark.isEmpty()) return remark;
                String nick = service.getNickWithUid(uid, "");
                if (nick != null && !nick.isEmpty()) return nick;
            }
        } catch (Throwable ignored) {}
        return (uin != null && !uin.isEmpty() && !uin.equals("0")) ? uin : "群成员";
    }

    private static String buildGroupClickableJson(String operatorUid, String uin, String nickName, long msgSeq) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"align\":\"center\",\"items\":[");
        String displayNick = escapeJson(nickName);
        String uinVal = (uin != null) ? uin : "";

        sb.append("{\"col\":\"3\",\"jp\":\"").append(operatorUid).append("\",\"nm\":\"").append(displayNick)
          .append("\",\"tp\":\"0\",\"type\":\"qq\",\"uid\":\"").append(operatorUid).append("\",\"uin\":\"").append(uinVal).append("\"},");
        sb.append("{\"txt\":\" 尝试撤回 \",\"type\":\"nor\"},");
        sb.append("{\"col\":\"3\",\"local_jp\":58,");
        sb.append("\"param\":{\"seq\":\"").append(msgSeq).append("\"},");
        sb.append("\"txt\":\"一条消息\",\"type\":\"url\"}");
        sb.append("]}");
        return sb.toString();
    }

    private static String buildGroupAdminRecallJson(String opUid, String opUin, String opNick,
                                                    String senderUid, String senderUin, String senderNick,
                                                    long msgSeq, boolean isSenderSelf) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"align\":\"center\",\"items\":[");

        sb.append("{\"col\":\"3\",\"jp\":\"").append(opUid).append("\",\"nm\":\"").append(escapeJson(opNick))
          .append("\",\"tp\":\"0\",\"type\":\"qq\",\"uid\":\"").append(opUid).append("\",\"uin\":\"").append(opUin != null ? opUin : "").append("\"},");
        sb.append("{\"txt\":\" 尝试撤回 \",\"type\":\"nor\"},");

        if (isSenderSelf) {
            sb.append("{\"txt\":\"我\",\"type\":\"nor\"},");
        } else {
            sb.append("{\"col\":\"3\",\"jp\":\"").append(senderUid).append("\",\"nm\":\"").append(escapeJson(senderNick))
              .append("\",\"tp\":\"0\",\"type\":\"qq\",\"uid\":\"").append(senderUid).append("\",\"uin\":\"").append(senderUin != null ? senderUin : "").append("\"},");
        }
        sb.append("{\"txt\":\" 的 \",\"type\":\"nor\"},");

        sb.append("{\"col\":\"3\",\"local_jp\":58,");
        sb.append("\"param\":{\"seq\":\"").append(msgSeq).append("\"},");
        sb.append("\"txt\":\"一条消息\",\"type\":\"url\"}");
        sb.append("]}");
        return sb.toString();
    }

    private static String buildC2CClickableJson(long msgSeq) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"align\":\"center\",\"items\":[");
        sb.append("{\"txt\":\"对方 尝试撤回 \",\"type\":\"nor\"},");
        sb.append("{\"col\":\"3\",\"local_jp\":58,");
        sb.append("\"param\":{\"seq\":\"").append(msgSeq).append("\"},");
        sb.append("\"txt\":\"一条消息\",\"type\":\"url\"}");
        sb.append("]}");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}