package com.tencent.qqnt.patch.modules.chat;

import android.content.Context;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.patch.IPatchModule;
import com.tencent.qqnt.patch.util.MiniProto;
import com.tencent.qqnt.patch.util.PLog;

import java.io.ByteArrayOutputStream;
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
        int revokeType = AntiRevokeProtoHelper.checkRevokeType(buf);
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
        boolean hasField7Recall = (field7 != null && AntiRevokeProtoHelper.hasRecallSignature(field7));

        if (dropField1 && field5 == null && !hasField7Recall) {
            return null;
        }
        if (!dropField1 && !hasField7Recall) {
            return buf;
        }

        byte[] out = buf;
        if (dropField1) {
            byte[] stripped = AntiRevokeProtoHelper.removeField(out, 1);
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

    /**
     * 过滤同步包内的 QQMsg 撤回叶子节点：
     * - 若整条撤回涉及的原消息均在本地 NT 数据库存在（含在线已拦截的），返回 null 表示整体抹除；
     * - 若同一条撤回包中混合了本地已存在与纯离线消息，仅剥离本地已存在项；
     * - 若本地均不存在（真离线撤回），原样放行让官方画原生灰条。
     */
    static byte[] processRecallLeafInSync(IQQNTWrapperSession session, byte[] qqMsg, int revokeType) {
        List<AntiRevokeProtoHelper.RecallItem> items = (revokeType == 1)
                ? AntiRevokeProtoHelper.extractGroupRecalls(qqMsg)
                : AntiRevokeProtoHelper.extractC2CRecalls(qqMsg);
        if (items.isEmpty()) return qqMsg;

        byte[] headerBytes = MiniProto.getBytes(qqMsg, 1);
        Set<Integer> dropIndices = new HashSet<>();
        for (int i = 0; i < items.size(); i++) {
            AntiRevokeProtoHelper.RecallItem item = items.get(i);
            if (AntiRevokeProtoHelper.isSelfOperator(item.operatorUid, headerBytes)) {
                PLog.d(TAG, "同步流命中本人撤回 (" + item.peerUid + ", seq=" + item.msgSeq + ")，放行");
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
                    } finally {
                        AntiRevokeDbHelper.clearSyncDbScannedPeer();
                    }
                } else {
                    AntiRevokeDbHelper.clearSyncDbScannedPeer();
                    if (item.msgSeq > 0) {
                        AntiRevokeDbHelper.markRevoked(
                                AntiRevokeDbHelper.buildKey(item.chatType, item.peerUid, item.msgSeq));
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
        }
    }

    /**
     * 解析撤回通知并实施拦截与灰条构建。
     * @return true 代表确为他人发起的合法撤回，已成功拦截并生成灰条；
     *         false 代表非撤回通知、本人主动撤回或解析不合法，放行原包。
     */
    private static boolean processRecall(IQQNTWrapperSession session, byte[] buf, int revokeType) {
        if (session == null) return false;
        IKernelMsgService msgService = AntiRevokeDbHelper.resolveMsgService(session);
        if (msgService == null) return false;

        byte[] qqMsgBytes = MiniProto.getBytes(buf, 1);
        if (qqMsgBytes == null) return false;

        byte[] headerBytes = MiniProto.getBytes(qqMsgBytes, 1);
        List<AntiRevokeProtoHelper.RecallItem> items = (revokeType == 1)
                ? AntiRevokeProtoHelper.extractGroupRecalls(qqMsgBytes)
                : AntiRevokeProtoHelper.extractC2CRecalls(qqMsgBytes);
        if (items.isEmpty()) return false;

        boolean interceptedAny = false;
        for (AntiRevokeProtoHelper.RecallItem item : items) {
            if (AntiRevokeProtoHelper.isSelfOperator(item.operatorUid, headerBytes)) {
                PLog.d(TAG, "本人主动执行撤回操作，放行原包");
                continue;
            }
            if (item.chatType == 2 && (item.operatorUid == null || item.operatorUid.isEmpty())) {
                continue;
            }
            if (item.msgSeq <= 0 && item.msgTime <= 0) {
                continue;
            }
            AntiRevokeDbHelper.clearSyncDbScannedPeer();
            int dbState = AntiRevokeDbHelper.queryLocalDbOnly(session, item);
            if (dbState == AntiRevokeDbHelper.LOCAL_EXISTS_GRAYTIP) {
                AntiRevokeDbHelper.clearSyncDbScannedPeer();
                PLog.i(TAG, "实时推流命中本地已撤回灰条 (type=" + item.chatType + ", peer=" + item.peerUid
                        + ", seq=" + item.msgSeq + ")，跳过重复灰条");
                if (item.msgSeq > 0) {
                    AntiRevokeDbHelper.markRevoked(
                            AntiRevokeDbHelper.buildKey(item.chatType, item.peerUid, item.msgSeq));
                }
                interceptedAny = true;
                continue;
            }
            try {
                AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(session, item);
            } finally {
                AntiRevokeDbHelper.clearSyncDbScannedPeer();
            }
            interceptedAny = true;
        }
        return interceptedAny;
    }
}
