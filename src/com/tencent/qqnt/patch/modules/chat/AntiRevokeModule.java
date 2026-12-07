package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.util.MiniProto;
import com.tencent.qqnt.patch.util.PLog;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 消息防撤回主模块：调度在线推送拦截、漫游/补拉同步流过滤及离线撤回精准放行。
 */
public class AntiRevokeModule implements IPatchModule {

    private static final String TAG = AntiRevokeProtoHelper.TAG;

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

    @Override public String getId() { return "anti_revoke"; }
    @Override public String getName() { return "消息防撤回"; }
    @Override public boolean defaultEnabled() { return false; }

    @Override
    public void onInit(Context context) {
        AntiRevokeDbHelper.ensureRevokedPrefsLoaded(context);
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
                AntiRevokeDbHelper.recordC2cSnapshot(rec, true);
            }
            if (rec.msgSeq <= 0) {
                continue;
            }
            String key = AntiRevokeDbHelper.buildKey(rec.chatType, rec.peerUid, rec.msgSeq);
            if (!AntiRevokeDbHelper.isRecallTipRecord(rec)) {
                AntiRevokeDbHelper.markMsgSeen(key);
            } else {
                AntiRevokeDbHelper.unmarkMsgSeen(key);
            }
        }
        if (hasC2c) {
            AntiRevokeDbHelper.updateAndCheckClockRollback(AntiRevokeDbHelper.getServerTimeSeconds(null));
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
        if (!AntiRevokeProtoHelper.hasRecallSignature(pbBuffer)) return pbBuffer;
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
            if (AntiRevokeProtoHelper.hasRecallSignature(buf)) {
                return filterProtoTree(session, buf, false);
            }
            return buf;
        }

        return buf;
    }

    private static byte[] handleMsgPushPacket(IQQNTWrapperSession session, byte[] buf) {
        AntiRevokeDbHelper.beginPacketDbCache();
        try {
            byte[] field1Bytes = MiniProto.getBytes(buf, 1);
            int f1Type = (field1Bytes != null) ? AntiRevokeProtoHelper.parseQQMsgRevokeType(field1Bytes) : 0;
            byte[] processedF1 = field1Bytes;
            if (f1Type != 0) {
                try {
                    processedF1 = processRecallLeafInSync(session, field1Bytes, f1Type);
                } catch (Throwable t) {
                    PLog.e(TAG, "处理实时撤回异常", t);
                    processedF1 = field1Bytes;
                }
            }

            byte[] field5 = MiniProto.getBytes(buf, 5);
            byte[] field7 = MiniProto.getBytes(buf, 7);
            boolean hasField7Recall = (field7 != null && AntiRevokeProtoHelper.hasRecallSignature(field7));
            boolean f1Changed = (f1Type != 0 && processedF1 != field1Bytes);

            if (f1Type != 0 && processedF1 == null && field5 == null && !hasField7Recall) {
                return null;
            }
            if (!f1Changed && !hasField7Recall) {
                return buf;
            }

            byte[] out = buf;
            if (f1Changed) {
                if (processedF1 == null) {
                    byte[] stripped = AntiRevokeProtoHelper.removeField(out, 1);
                    if (stripped != null) out = stripped;
                } else {
                    byte[] replaced = replaceFieldBytesSafe(out, 1, processedF1);
                    if (replaced != null) out = replaced;
                }
            }
            if (hasField7Recall) {
                out = filterMsgPushField7(session, out, field7);
            }
            if (MiniProto.getBytes(out, 1) == null
                    && MiniProto.getBytes(out, 5) == null
                    && MiniProto.getBytes(out, 7) == null) {
                return null;
            }
            return out;
        } finally {
            AntiRevokeDbHelper.endPacketDbCache();
        }
    }

    private static byte[] replaceFieldBytesSafe(byte[] raw, int targetField, byte[] newBytes) {
        try {
            return AntiRevokeProtoHelper.replaceFieldBytes(raw, targetField, newBytes);
        } catch (Throwable t) {
            PLog.d(TAG, "重建 Proto 字段异常: " + t.getMessage());
            return null;
        }
    }

    private static byte[] filterMsgPushField7(IQQNTWrapperSession session, byte[] packet, byte[] field7) {
        byte[] originMsg = (MiniProto.getBytes(field7, 1) != null && MiniProto.getBytes(field7, 3) == null)
                ? MiniProto.getBytes(field7, 2)
                : null;
        int leafType = (originMsg != null) ? AntiRevokeProtoHelper.parseQQMsgRevokeType(originMsg) : 0;
        if (leafType != 0) {
            byte[] processed = processRecallLeafInSync(session, originMsg, leafType);
            if (processed == null) {
                byte[] stripped = AntiRevokeProtoHelper.removeField(packet, 7);
                return stripped != null ? stripped : packet;
            }
            if (processed != originMsg) {
                byte[] rebuilt7 = replaceFieldBytesSafe(field7, 2, processed);
                if (rebuilt7 != null) {
                    byte[] replaced = replaceFieldBytesSafe(packet, 7, rebuilt7);
                    return replaced != null ? replaced : packet;
                }
            }
            return packet;
        }
        byte[] cleanedF7 = filterProtoTree(session, field7, true);
        if (cleanedF7 == null || cleanedF7.length == 0) {
            byte[] stripped = AntiRevokeProtoHelper.removeField(packet, 7);
            return stripped != null ? stripped : packet;
        }
        if (!Arrays.equals(cleanedF7, field7)) {
            byte[] replaced = replaceFieldBytesSafe(packet, 7, cleanedF7);
            return replaced != null ? replaced : packet;
        }
        return packet;
    }

    /**
     * 过滤撤回叶子节点（统一覆盖 MsgPush field 1 与各同步/补拉包）：
     * - 若原消息在本地 NT 数据库存在（或已在本地生成过防撤回/官方灰条），剥离对应撤回项并按需补写灰条；
     * - 若同一条撤回包中混合了本地已存在与未收到/离线消息，仅剥离本地已存在项；
     * - 若本地不存在该原消息（真离线或锁屏期间漏收原消息），原样放行让官方展示“撤回了一条消息”。
     */
    static byte[] processRecallLeafInSync(IQQNTWrapperSession session, byte[] qqMsg, int revokeType) {
        if (session == null || qqMsg == null) return qqMsg;
        List<AntiRevokeProtoHelper.RecallItem> items = (revokeType == 1)
                ? AntiRevokeProtoHelper.extractGroupRecalls(qqMsg)
                : AntiRevokeProtoHelper.extractC2CRecalls(qqMsg);
        if (items.isEmpty()) return qqMsg;

        byte[] headerBytes = MiniProto.getBytes(qqMsg, 1);
        Set<Integer> dropIndices = new HashSet<>();
        AntiRevokeDbHelper.beginPacketDbCache();
        try {
            for (int i = 0; i < items.size(); i++) {
                AntiRevokeProtoHelper.RecallItem item = items.get(i);
                if (AntiRevokeProtoHelper.isSelfOperator(item.operatorUid, headerBytes)) {
                    PLog.d(TAG, "同步流命中本人撤回 (" + item.peerUid + ", seq=" + item.msgSeq + ")，放行");
                    continue;
                }
                if (item.chatType == 2 && (item.operatorUid == null || item.operatorUid.isEmpty())) {
                    continue;
                }
                if (item.msgSeq <= 0 && (item.chatType == 2 || item.msgTime <= 0)) {
                    continue;
                }
                AntiRevokeDbHelper.clearSyncDbScannedPeer();
                int localState = AntiRevokeDbHelper.queryLocalMsgState(session, item);
                if (localState != AntiRevokeDbHelper.LOCAL_NOT_FOUND) {
                    PLog.i(TAG, "同步流命中本地原消息 (type=" + item.chatType + ", peer=" + item.peerUid
                            + ", seq=" + item.msgSeq + ", state=" + localState + ")，拦截撤回");
                    if (localState == AntiRevokeDbHelper.LOCAL_EXISTS_INTACT) {
                        try {
                            AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(session, item);
                            if (item.msgSeq > 0) {
                                AntiRevokeDbHelper.markPacketEmitted(
                                        AntiRevokeDbHelper.buildKey(item.chatType, item.peerUid, item.msgSeq));
                            }
                        } finally {
                            AntiRevokeDbHelper.clearSyncDbScannedPeer();
                        }
                    } else {
                        AntiRevokeDbHelper.clearSyncDbScannedPeer();
                        if (item.msgSeq > 0) {
                            String revKey = AntiRevokeDbHelper.buildKey(item.chatType, item.peerUid, item.msgSeq);
                            AntiRevokeDbHelper.markRevoked(revKey);
                            AntiRevokeDbHelper.markPacketEmitted(revKey);
                        }
                    }
                    dropIndices.add(i);
                } else {
                    PLog.i(TAG, "同步流未命中本地原消息 (type=" + item.chatType + ", peer=" + item.peerUid
                            + ", seq=" + item.msgSeq + ")，放行离线撤回");
                }
            }
        } finally {
            AntiRevokeDbHelper.endPacketDbCache();
        }

        if (dropIndices.isEmpty()) {
            return qqMsg;
        }
        if (dropIndices.size() >= items.size()) {
            return null;
        }
        byte[] rebuilt = AntiRevokeProtoHelper.stripMatchingItemsFromSyncLeaf(qqMsg, revokeType, dropIndices);
        return rebuilt != null ? rebuilt : null;
    }

    private static boolean tryFilterNotifyStorageLeaf(IQQNTWrapperSession session, byte[] sub,
                                                        ByteArrayOutputStream out, long tag) throws Exception {
        if (MiniProto.getBytes(sub, 1) == null || MiniProto.getBytes(sub, 3) != null) {
            return false;
        }
        byte[] originMsg = MiniProto.getBytes(sub, 2);
        int leafType = AntiRevokeProtoHelper.parseQQMsgRevokeType(originMsg);
        if (leafType == 0) {
            return false;
        }
        byte[] processed = processRecallLeafInSync(session, originMsg, leafType);
        if (processed == null) {
            // 整条 MsgNotifyStorage 的撤回均已拦截或已在本地灰条化，同时丢弃 MsgNotifyItem 与 origin_msg_pb
            return true;
        }
        byte[] rebuilt = (processed == originMsg) ? sub : AntiRevokeProtoHelper.replaceFieldBytes(sub, 2, processed);
        MiniProto.writeVarint(out, tag);
        MiniProto.writeVarint(out, rebuilt.length);
        out.write(rebuilt);
        return true;
    }

    private static byte[] filterProtoTree(IQQNTWrapperSession session, byte[] data, boolean allowNotifyStorage) {
        if (data == null || data.length == 0 || !AntiRevokeProtoHelper.hasRecallSignature(data)) return data;
        AntiRevokeDbHelper.beginPacketDbCache();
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

                        int leafType = AntiRevokeProtoHelper.parseQQMsgRevokeType(sub);
                        if (leafType != 0) {
                            byte[] processed = processRecallLeafInSync(session, sub, leafType);
                            if (processed != null) {
                                MiniProto.writeVarint(out, tag);
                                MiniProto.writeVarint(out, processed.length);
                                out.write(processed);
                            }
                            continue;
                        }

                        if (allowNotifyStorage && AntiRevokeProtoHelper.hasRecallSignature(sub)
                                && tryFilterNotifyStorageLeaf(session, sub, out, tag)) {
                            continue;
                        }

                        if (AntiRevokeProtoHelper.hasRecallSignature(sub)) {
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
        } finally {
            AntiRevokeDbHelper.endPacketDbCache();
        }
    }
}
