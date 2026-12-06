package com.tencent.qqnt.patch.modules.chat;

import com.tencent.mobileqq.qroute.QRoute;
import com.tencent.qqnt.kernel.nativeinterface.IAddJsonGrayTipMsgCallback;
import com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService;
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession;
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord;
import com.tencent.qqnt.kernelpublic.nativeinterface.Contact;
import com.tencent.qqnt.kernelpublic.nativeinterface.JsonGrayElement;
import com.tencent.qqnt.ntrelation.friendsinfo.api.IFriendsInfoService;
import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.util.PLog;
import com.tencent.relation.common.api.IRelationNTUinAndUidApi;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;

/**
 * 防撤回本地灰条构建、昵称补全及私聊保序插入器。
 */
final class AntiRevokeGrayTipHelper {

    private static final String TAG = AntiRevokeProtoHelper.TAG;
    private static final long BUSI_ID_C2C = 2021L;
    private static final long BUSI_ID_GROUP = 2022L;

    private static final Object sExtLock = new Object();
    private static volatile Class<?> sGrayTipExtCachedCls = null;
    private static volatile boolean sGrayTipExtAttempted = false;
    private static volatile Constructor<?> sJsonGrayMsgInfoCtor = null;
    private static volatile Method sAddLocalJsonGrayTipMsgExtM = null;

    private AntiRevokeGrayTipHelper() {}

    static void initGrayTipExtReflectionIfNeeded(IKernelMsgService service) {
        if (service == null) return;
        Class<?> serviceCls = service.getClass();
        if (sGrayTipExtAttempted && serviceCls == sGrayTipExtCachedCls) {
            return;
        }
        synchronized (sExtLock) {
            if (sGrayTipExtAttempted && serviceCls == sGrayTipExtCachedCls) {
                return;
            }
            ClassLoader cl = serviceCls.getClassLoader();
            sJsonGrayMsgInfoCtor = null;
            sAddLocalJsonGrayTipMsgExtM = null;
            try {
                Class<?> infoCls = AntiRevokeDbHelper.loadClassSafe(
                        cl, "com.tencent.qqnt.kernel.nativeinterface.JsonGrayMsgInfo", null);
                if (infoCls == null) {
                    infoCls = Class.forName("com.tencent.qqnt.kernel.nativeinterface.JsonGrayMsgInfo");
                }
                Class<?> contactCls = AntiRevokeDbHelper.loadClassSafe(
                        cl, "com.tencent.qqnt.kernelpublic.nativeinterface.Contact", Contact.class);
                Class<?> elementCls = AntiRevokeDbHelper.loadClassSafe(
                        cl, "com.tencent.qqnt.kernelpublic.nativeinterface.JsonGrayElement", JsonGrayElement.class);
                Class<?> cbCls = AntiRevokeDbHelper.loadClassSafe(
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

    static boolean emitViaExtIfAvailable(IKernelMsgService msgService, Contact contact,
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
    static void emitC2cGrayTip(IKernelMsgService msgService, Contact contact,
                               JsonGrayElement grayElement, AntiRevokeProtoHelper.RecallItem item) {
        String peerUid = item.peerUid;
        AntiRevokeDbHelper.C2cOrderSnapshot targetSnap =
                AntiRevokeDbHelper.findCachedC2cTarget(peerUid, item.msgSeq, item.msgTime, item.msgRandom);
        AntiRevokeDbHelper.C2cOrderSnapshot tailSnap =
                AntiRevokeDbHelper.getC2cTailOrder(peerUid);

        String scannedPeer = AntiRevokeDbHelper.consumeSyncDbScannedPeer();
        boolean syncedInThisCall = (peerUid != null && peerUid.equals(scannedPeer));
        boolean needDbQuery = !syncedInThisCall
                || targetSnap == null
                || tailSnap == null
                || tailSnap.needsDbRefresh;

        if (needDbQuery && peerUid != null && !peerUid.isEmpty()) {
            AntiRevokeDbHelper.initDbQueryReflectionIfNeeded(msgService);
            List<MsgRecord> latest = AntiRevokeDbHelper.runQueryFilterExSync(msgService, 1, peerUid, 0L, 0L, 20);
            if (latest == null || latest.isEmpty()) {
                latest = AntiRevokeDbHelper.runLatestDbMsgsSync(msgService, 1, peerUid, 20);
            }
            if (latest != null) {
                for (MsgRecord rec : latest) {
                    if (rec == null || rec.chatType != 1) continue;
                    AntiRevokeDbHelper.recordC2cSnapshot(rec, false);
                }
            }
            targetSnap = AntiRevokeDbHelper.findCachedC2cTarget(peerUid, item.msgSeq, item.msgTime, item.msgRandom);
            tailSnap = AntiRevokeDbHelper.getC2cTailOrder(peerUid);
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
            int cmp = AntiRevokeDbHelper.compareOrderPair(tailSnap.msgTime, tailSnap.msgId, anchorTime, anchorMsgId);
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

        long srvSec = AntiRevokeDbHelper.getServerTimeSeconds(msgService);
        boolean rollbackSuspected = AntiRevokeDbHelper.updateAndCheckClockRollback(srvSec);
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
                AntiRevokeDbHelper.updateTailSnapshot(peerUid, new AntiRevokeDbHelper.C2cOrderSnapshot(
                        tipMsgTime, tipMsgId, 0L, false, true, false));
            } else {
                long estId = (anchorTime == tipMsgTime && anchorMsgId > 0L && anchorMsgId < Long.MAX_VALUE)
                        ? (anchorMsgId + 1L) : 0L;
                AntiRevokeDbHelper.updateTailSnapshot(peerUid, new AntiRevokeDbHelper.C2cOrderSnapshot(
                        tipMsgTime, estId, 0L, anchorLive, false, true));
            }
            return;
        }

        msgService.addLocalJsonGrayTipMsg(contact, grayElement, true, true, null);
    }

    static void emitInterceptGrayTipOnce(IQQNTWrapperSession session, AntiRevokeProtoHelper.RecallItem item) {
        if (item == null || item.peerUid == null || item.peerUid.isEmpty()) return;
        String revKey = (item.msgSeq > 0)
                ? AntiRevokeDbHelper.buildKey(item.chatType, item.peerUid, item.msgSeq)
                : AntiRevokeDbHelper.buildAltTimeKey(item.chatType, item.peerUid, item.msgTime, item.msgRandom);
        if (!AntiRevokeDbHelper.markRevoked(revKey)) {
            return;
        }

        IKernelMsgService msgService = AntiRevokeDbHelper.resolveMsgService(session);
        if (msgService == null) return;

        try {
            if (item.chatType == 2) {
                String myUin = AppContext.getCurrentUin();
                String selfUid = AntiRevokeProtoHelper.resolveSelfUid(null);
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

    static String getUin(String uid) {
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

    static String getUserNickName(String uid, String uin) {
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

    static String buildGroupClickableJson(String operatorUid, String uin, String nickName, long msgSeq) {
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

    static String buildGroupAdminRecallJson(String opUid, String opUin, String opNick,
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

    static String buildC2CClickableJson(long msgSeq) {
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
