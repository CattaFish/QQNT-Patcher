package com.tencent.qqnt.patch.modules.chat;

import com.tencent.mobileqq.msf.core.NetConnInfoCenter;
import com.tencent.qqnt.kernel.nativeinterface.MsfRspInfo;
import com.tencent.qqnt.patch.PatchBridge;
import com.tencent.qqnt.patch.util.MiniProto;

import java.util.Arrays;
import java.util.List;

import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.MockKernelMsgService;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.MockSession;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.TestMsgRecord;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.assertEquals;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.assertTrue;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.buildC2cRecallQQMsg;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.buildGroupRecallQQMsg;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.buildMsgNotifyStorage;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.buildNormalMsg;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.collectAllRepeatedField;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.concat;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.fieldBytes;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.fieldString;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.fieldVarint;

/**
 * End-to-end PatchBridge tests for RegisterProxy pull RPC filtering, MsgNotifyStorage stripping,
 * stale sSeenMsgCache prevention against native DB recalls, offline pass-through, and mixed batches.
 */
public class BackgroundRecallSyncTest {

    private static void testPullRpcFiltering(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String c2cPeer = "u_bg_c2c";
        long grpCode = 987654321L;
        String grpUid = String.valueOf(grpCode);

        NetConnInfoCenter.sServerTimeMillis = 5000_500L;
        TestMsgRecord c1 = svc.addPeerMsg(mod, 1, c2cPeer, 100L, 5000L, "C2C_Intact", true);
        TestMsgRecord g1 = svc.addPeerMsg(mod, 2, grpUid, 200L, 5000L, "Group_Intact", true);

        String[] c2cPullCmds = {
                "trpc.msg.register_proxy.RegisterProxy.SsoInfoSync",
                "trpc.msg.register_proxy.RegisterProxy.SsoBatchGetC2cMsg",
                "trpc.msg.register_proxy.RegisterProxy.SsoGetC2cMsg",
                "trpc.msg.register_proxy.RegisterProxy.SsoGetRoamMsg",
                "trpc.msg.register_proxy.RegisterProxy.SsoSyncPushNotifyMsg"
        };
        byte[] c2cNormal = buildNormalMsg(c2cPeer, "u_self", "keep_me");
        byte[] c2cRecall = buildC2cRecallQQMsg(c2cPeer, "u_self", 100L, 5000L, c1.msgRandom);
        byte[] c2cNode = concat(fieldString(2, c2cPeer), fieldBytes(8, c2cNormal), fieldBytes(8, c2cRecall));
        byte[] outerC2cRsp = concat(fieldVarint(1, 0), fieldBytes(4, c2cNode));

        for (String cmd : c2cPullCmds) {
            MsfRspInfo rsp = new MsfRspInfo();
            rsp.pbBuffer = outerC2cRsp.clone();
            PatchBridge.handleSendSSOReply(sess, cmd, 0, rsp);
            byte[] nodeOut = MiniProto.getBytes(rsp.pbBuffer, 4);
            List<byte[]> msgs = collectAllRepeatedField(nodeOut, 8);
            assertEquals(1, msgs.size(), cmd + " strips recall msg, keeps normal msg");
            assertTrue(Arrays.equals(msgs.get(0), c2cNormal), cmd + " normal msg intact");
            assertTrue(MiniProto.getString(nodeOut, 2).equals(c2cPeer), cmd + " peer_uid preserved");
        }
        assertEquals(1, svc.extCalls.get(), "C2C pull RPCs emit grayTip ONCE total across 5 retries");
        assertTrue(svc.simulateNavigateBySeq(1, c2cPeer, 100L) == c1, "C2C msg stays intact for click navigation");

        String[] grpPullCmds = {
                "trpc.msg.register_proxy.RegisterProxy.SsoSyncGroupMsg",
                "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupMsg",
                "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupSysMsg",
                "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupMsgBySeqs",
                "trpc.msg.register_proxy.RegisterProxy.SsoGetGroupShareMsg"
        };
        byte[] grpRecall = buildGroupRecallQQMsg(grpCode, "u_op1", new long[][]{{200L, 5000L, g1.msgRandom}});
        byte[] grpNode = concat(fieldVarint(1, grpCode), fieldBytes(6, c2cNormal), fieldBytes(6, grpRecall));
        byte[] outerGrpRsp = concat(fieldVarint(1, 0), fieldBytes(3, grpNode));

        for (String cmd : grpPullCmds) {
            MsfRspInfo rsp = new MsfRspInfo();
            rsp.pbBuffer = outerGrpRsp.clone();
            PatchBridge.handleSendSSOReply(sess, cmd, 0, rsp);
            byte[] nodeOut = MiniProto.getBytes(rsp.pbBuffer, 3);
            List<byte[]> msgs = collectAllRepeatedField(nodeOut, 6);
            assertEquals(1, msgs.size(), cmd + " strips group recall, keeps normal msg");
        }
        assertEquals(1, svc.nonExtCalls.get(), "Group pull RPCs emit grayTip ONCE total");

        MsfRspInfo ignoredRsp = new MsfRspInfo();
        byte[] origRef = outerC2cRsp.clone();
        ignoredRsp.pbBuffer = origRef;
        PatchBridge.handleSendSSOReply(sess, "trpc.msg.msg_svc.MsgService.SsoReadedReport", 0, ignoredRsp);
        assertTrue(ignoredRsp.pbBuffer == origRef, "Unrelated cmd pbBuffer reference untouched");
    }

    private static void testNotifyStorageAndMsgPushField7(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_notify_test";
        NetConnInfoCenter.sServerTimeMillis = 5100_500L;
        TestMsgRecord localMsg = svc.addPeerMsg(mod, 1, peer, 10L, 5100L, "Local10", true);
        TestMsgRecord msgPush7Msg = svc.addPeerMsg(mod, 1, peer, 12L, 5101L, "Local12", true);
        TestMsgRecord f1Plus5Msg = svc.addPeerMsg(mod, 1, peer, 14L, 5102L, "Local14", true);

        byte[] recallLocal10 = buildC2cRecallQQMsg(peer, "u_self", 10L, 5100L, localMsg.msgRandom);
        byte[] recallOffline11 = buildC2cRecallQQMsg(peer, "u_self", 11L, 5100L, 99999L);
        byte[] notifyItemLocal = buildMsgNotifyStorage("notify_item_local_10", recallLocal10);
        byte[] notifyItemOffline = buildMsgNotifyStorage("notify_item_offline_11", recallOffline11);

        byte[] syncMsgNotifyRsp = concat(
                fieldVarint(1, 0),
                fieldBytes(4, notifyItemLocal),
                fieldBytes(4, notifyItemOffline)
        );
        MsfRspInfo rsp = new MsfRspInfo();
        rsp.pbBuffer = syncMsgNotifyRsp;
        PatchBridge.handleSendSSOReply(sess, "trpc.msg.register_proxy.RegisterProxy.SsoSyncMsgNotify", 0, rsp);

        List<byte[]> remainingStorages = collectAllRepeatedField(rsp.pbBuffer, 4);
        assertEquals(1, remainingStorages.size(), "SsoSyncMsgNotify dropped ENTIRE MsgNotifyStorage for local msg");
        assertTrue(Arrays.equals(remainingStorages.get(0), notifyItemOffline),
                "SsoSyncMsgNotify kept offline MsgNotifyStorage verbatim");
        assertEquals(1, svc.extCalls.get(), "SsoSyncMsgNotify emitted grayTip once for local10");

        byte[] recallLocal12 = buildC2cRecallQQMsg(peer, "u_self", 12L, 5101L, msgPush7Msg.msgRandom);
        byte[] msgPushOnlyF7 = fieldBytes(7, buildMsgNotifyStorage("item12", recallLocal12));
        byte[] f7Res = PatchBridge.handleMsfPush(sess, "trpc.msg.olpush.OlPushService.MsgPush", msgPushOnlyF7);
        assertTrue(f7Res == null, "MsgPush with only field 7 MsgNotifyStorage recall drops cleanly");
        assertEquals(2, svc.extCalls.get(), "MsgPush field 7 emitted grayTip for local12");

        byte[] normalF1 = buildNormalMsg(peer, "u_self", "hello_normal");
        byte[] pushF1NormalAndF7Local = concat(
                fieldBytes(1, normalF1),
                fieldBytes(7, buildMsgNotifyStorage("item12_dup", recallLocal12))
        );
        byte[] resF1Normal = PatchBridge.handleMsfPush(sess, "trpc.msg.olpush.OlPushService.MsgPush", pushF1NormalAndF7Local);
        assertTrue(resF1Normal != null, "MsgPush with normal f1 + recalled f7 must keep normal f1");
        assertTrue(Arrays.equals(MiniProto.getBytes(resF1Normal, 1), normalF1), "normal f1 preserved");
        assertTrue(MiniProto.getBytes(resF1Normal, 7) == null, "recalled f7 removed");
        assertEquals(2, svc.extCalls.get(), "duplicate local12 recall does NOT re-emit grayTip");

        byte[] recallLocal14 = buildC2cRecallQQMsg(peer, "u_self", 14L, 5102L, f1Plus5Msg.msgRandom);
        byte[] pushNotifyPayload = fieldVarint(1, 123456L);
        byte[] pushF1AndF5 = concat(fieldBytes(1, recallLocal14), fieldBytes(5, pushNotifyPayload));
        byte[] resF1F5 = PatchBridge.handleMsfPush(sess, "trpc.msg.olpush.OlPushService.MsgPush", pushF1AndF5);
        assertTrue(resF1F5 != null && MiniProto.getBytes(resF1F5, 1) == null
                && Arrays.equals(MiniProto.getBytes(resF1F5, 5), pushNotifyPayload),
                "MsgPush field 1 recall stripped while preserving field 5 push_notify");
        assertEquals(3, svc.extCalls.get(), "MsgPush field 1 emitted grayTip for local14");
    }

    private static void testStaleSeenCacheVsNativeRecall(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_stale_cache";
        NetConnInfoCenter.sServerTimeMillis = 5200_500L;

        TestMsgRecord m1 = svc.addPeerMsg(mod, 1, peer, 200L, 5200L, "DestroyedByNative1", true);
        TestMsgRecord m2 = svc.addPeerMsg(mod, 1, peer, 201L, 5201L, "DestroyedByNative2", true);
        svc.simulateNativeRecallDestroy(1, peer, 200L, 5205L);
        svc.simulateNativeRecallDestroy(1, peer, 201L, 5206L);

        byte[] syncRecall = concat(
                fieldVarint(1, 0),
                fieldBytes(4, concat(
                        fieldString(2, peer),
                        fieldBytes(8, buildC2cRecallQQMsg(peer, "u_self", 200L, 5200L, m1.msgRandom))
                ))
        );
        MsfRspInfo rsp = new MsfRspInfo();
        rsp.pbBuffer = syncRecall;
        PatchBridge.handleSendSSOReply(sess, "trpc.msg.register_proxy.RegisterProxy.SsoInfoSync", 0, rsp);
        assertEquals(0, svc.extCalls.get(), "DB LOCAL_EXISTS_GRAYTIP must suppress dangling grayTip despite sSeenMsgCache");
        assertTrue(collectAllRepeatedField(MiniProto.getBytes(rsp.pbBuffer, 4), 8).isEmpty(),
                "duplicate sync recall still stripped");

        byte[] msgPush201 = fieldBytes(1, buildC2cRecallQQMsg(peer, "u_self", 201L, 5201L, m2.msgRandom));
        byte[] res201 = PatchBridge.handleMsfPush(sess, "trpc.msg.olpush.OlPushService.MsgPush", msgPush201);
        assertEquals(0, svc.extCalls.get(), "MsgPush DB LOCAL_EXISTS_GRAYTIP must NOT emit dangling grayTip");
        assertTrue(res201 == null, "redundant MsgPush dropped cleanly");
    }

    private static void testOfflinePassThroughAndMixedGroupBatch(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        long grpCode = 11223344L;
        String grpUid = String.valueOf(grpCode);
        NetConnInfoCenter.sServerTimeMillis = 5300_500L;
        TestMsgRecord gOnline = svc.addPeerMsg(mod, 2, grpUid, 50L, 5300L, "OnlineGroupMsg", true);

        byte[] offlineC2c = concat(
                fieldVarint(1, 0),
                fieldBytes(4, concat(
                        fieldString(2, "u_offline_peer"),
                        fieldBytes(8, buildC2cRecallQQMsg("u_offline_peer", "u_self", 777L, 5299L, 888L))
                ))
        );
        MsfRspInfo offlineRsp = new MsfRspInfo();
        byte[] origOffline = offlineC2c.clone();
        offlineRsp.pbBuffer = origOffline;
        PatchBridge.handleSendSSOReply(sess, "trpc.msg.register_proxy.RegisterProxy.SsoInfoSync", 0, offlineRsp);
        assertTrue(Arrays.equals(offlineRsp.pbBuffer, origOffline), "True offline recall passes through untouched");
        assertEquals(0, svc.extCalls.get(), "Offline recall emits no patch grayTip");

        byte[] mixedGrp = concat(
                fieldVarint(1, 0),
                fieldBytes(3, concat(
                        fieldVarint(1, grpCode),
                        fieldBytes(6, buildGroupRecallQQMsg(grpCode, "u_op_mix", new long[][]{
                                {50L, 5300L, gOnline.msgRandom},
                                {51L, 5301L, 4321L}
                        }))
                ))
        );
        MsfRspInfo mixRsp = new MsfRspInfo();
        mixRsp.pbBuffer = mixedGrp;
        PatchBridge.handleSendSSOReply(sess, "trpc.msg.register_proxy.RegisterProxy.SsoSyncGroupMsg", 0, mixRsp);
        assertEquals(1, svc.nonExtCalls.get(), "Mixed batch emitted patch tip ONLY for local seq=50");
        byte[] remGrpNode = MiniProto.getBytes(mixRsp.pbBuffer, 3);
        List<byte[]> remLeaves = collectAllRepeatedField(remGrpNode, 6);
        assertEquals(1, remLeaves.size(), "Mixed batch rebuilt partial recall leaf");
        List<AntiRevokeProtoHelper.RecallItem> remItems = AntiRevokeProtoHelper.extractGroupRecalls(remLeaves.get(0));
        assertEquals(1, remItems.size(), "Mixed batch leaves exactly offline item seq=51");
        assertEquals(51L, remItems.get(0).msgSeq, "Remaining item seq == 51");
    }

    private static void testTruncatedGroupFallbackAndDbAuthority(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String grpUid = "7777777";
        NetConnInfoCenter.sServerTimeMillis = 5400_500L;
        TestMsgRecord gDeep = svc.addPeerMsg(mod, 2, grpUid, 1L, 5350L, "DeepMsg1", true);
        for (int i = 2; i <= 210; i++) {
            svc.addPeerMsg(mod, 2, grpUid, i, 5350L + i, "Newer" + i, false);
        }
        byte[] deepRecall = fieldBytes(6, buildGroupRecallQQMsg(7777777L, "u_op_deep", new long[][]{{1L, 0L, gDeep.msgRandom}}));
        byte[] busyRecall = concat(
                fieldVarint(1, 0),
                fieldBytes(3, concat(fieldVarint(1, 7777777L), deepRecall))
        );
        MsfRspInfo busyRsp = new MsfRspInfo();
        busyRsp.pbBuffer = busyRecall;
        PatchBridge.handleSendSSOReply(sess, "trpc.msg.register_proxy.RegisterProxy.SsoSyncGroupMsg", 0, busyRsp);
        assertEquals(1, svc.nonExtCalls.get(), "Truncated >200 msgs fallback rescues seen deep message");
        assertTrue(collectAllRepeatedField(MiniProto.getBytes(busyRsp.pbBuffer, 3), 6).isEmpty(),
                "Rescued deep recall stripped cleanly");

        MockKernelMsgService dbSvc = new MockKernelMsgService();
        MockSession dbSess = new MockSession(dbSvc);
        String peer = "u_db_auth";
        NetConnInfoCenter.sServerTimeMillis = 5500_500L;
        TestMsgRecord intact = dbSvc.addPeerMsg(mod, 1, peer, 901L, 5500L, "Intact901", true);
        AntiRevokeProtoHelper.RecallItem item =
                new AntiRevokeProtoHelper.RecallItem(1, peer, "op", "s", 901L, 5500L, intact.msgRandom, new byte[0]);
        assertEquals(1, AntiRevokeDbHelper.queryLocalMsgState(dbSess, item), "Intact returns 1");
        dbSvc.simulateNativeRecallDestroy(1, peer, 901L, 5502L);
        assertEquals(2, AntiRevokeDbHelper.queryLocalMsgState(dbSess, item),
                "After native recall destroys row, queryLocalMsgState MUST return 2 despite sSeenMsgCache");
    }

    private static void testMsgPushMissedOriginalAndLockscreenGroup(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        long grpCode = 33445566L;
        String grpUid = String.valueOf(grpCode);
        String c2cPeer = "u_lock_c2c";
        NetConnInfoCenter.sServerTimeMillis = 5600_500L;

        // 1. Group MsgPush field 1 when original msg is missing in DB -> pass through untouched, 0 fake grayTips
        byte[] missingGrpPush = fieldBytes(1,
                buildGroupRecallQQMsg(grpCode, "u_op_miss", new long[][]{{301L, 5600L, 12345L}}));
        byte[] resMissingGrp = PatchBridge.handleMsfPush(
                sess, "trpc.msg.olpush.OlPushService.MsgPush", missingGrpPush);
        assertTrue(resMissingGrp == missingGrpPush,
                "Missing group MsgPush recall MUST pass through untouched for official tip");
        assertEquals(0, svc.nonExtCalls.get(),
                "Missing group MsgPush recall MUST emit 0 patch grayTips");

        // 2. C2C MsgPush field 1 when original msg is missing in DB -> pass through untouched, 0 fake grayTips
        byte[] missingC2cPush = fieldBytes(1,
                buildC2cRecallQQMsg(c2cPeer, "u_self", 401L, 5600L, 54321L));
        byte[] resMissingC2c = PatchBridge.handleMsfPush(
                sess, "trpc.msg.olpush.OlPushService.MsgPush", missingC2cPush);
        assertTrue(resMissingC2c == missingC2cPush,
                "Missing C2C MsgPush recall MUST pass through untouched");
        assertEquals(0, svc.extCalls.get(),
                "Missing C2C MsgPush recall MUST emit 0 patch grayTips");

        // 3. Mixed batch in MsgPush field 1: seq=302 exists locally, seq=303 missing -> strip 302, keep 303
        TestMsgRecord gLocal302 = svc.addPeerMsg(mod, 2, grpUid, 302L, 5601L, "Local302", true);
        byte[] mixedGrpPush = fieldBytes(1, buildGroupRecallQQMsg(grpCode, "u_op_mix2", new long[][]{
                {302L, 5601L, gLocal302.msgRandom},
                {303L, 5602L, 99887L}
        }));
        byte[] resMixed = PatchBridge.handleMsfPush(
                sess, "trpc.msg.olpush.OlPushService.MsgPush", mixedGrpPush);
        assertTrue(resMixed != null && resMixed != mixedGrpPush,
                "Mixed MsgPush field 1 should rebuild without missing item");
        assertEquals(1, svc.nonExtCalls.get(),
                "Mixed MsgPush emits patch tip ONLY for local seq=302");
        List<AntiRevokeProtoHelper.RecallItem> remMixed =
                AntiRevokeProtoHelper.extractGroupRecalls(MiniProto.getBytes(resMixed, 1));
        assertEquals(1, remMixed.size(), "Mixed MsgPush keeps missed seq=303");
        assertEquals(303L, remMixed.get(0).msgSeq, "Remaining MsgPush seq == 303");

        // 4. Combined MsgPush: missing f1 recall + local f7 MsgNotifyStorage + f5 -> keep f1 & f5, strip f7
        TestMsgRecord c2cF7 = svc.addPeerMsg(mod, 1, c2cPeer, 402L, 5603L, "Local402", true);
        byte[] pushNotify = fieldVarint(1, 789L);
        byte[] combinedPush = concat(
                fieldBytes(1, buildGroupRecallQQMsg(grpCode, "u_op_miss", new long[][]{{304L, 5604L, 11111L}})),
                fieldBytes(5, pushNotify),
                fieldBytes(7, buildMsgNotifyStorage("notify402",
                        buildC2cRecallQQMsg(c2cPeer, "u_self", 402L, 5603L, c2cF7.msgRandom)))
        );
        byte[] resCombined = PatchBridge.handleMsfPush(
                sess, "trpc.msg.olpush.OlPushService.MsgPush", combinedPush);
        assertTrue(resCombined != null, "Combined push preserves missing f1 and f5");
        assertTrue(MiniProto.getBytes(resCombined, 1) != null, "Missing f1 kept");
        assertTrue(Arrays.equals(MiniProto.getBytes(resCombined, 5), pushNotify), "f5 kept");
        assertTrue(MiniProto.getBytes(resCombined, 7) == null, "Local f7 stripped");
        assertEquals(1, svc.extCalls.get(), "Combined push emitted tip ONLY for local f7");

        // 5. Busy morning group (>250 msgs) where native already recalled deep msg at shifted recallTime
        // outside latest-200 and outside origMsgTime +/- 180s window -> backward pagination catches DB grayTip
        MockKernelMsgService busySvc = new MockKernelMsgService();
        MockSession busySess = new MockSession(busySvc);
        long busyGrpCode = 88990011L;
        String busyGrpUid = String.valueOf(busyGrpCode);
        NetConnInfoCenter.sServerTimeMillis = 5950_000L;
        TestMsgRecord seenOld = busySvc.addPeerMsg(mod, 2, busyGrpUid, 1L, 5400L, "OldSeen", true);
        for (int i = 2; i <= 260; i++) {
            busySvc.addPeerMsg(mod, 2, busyGrpUid, i, 5650L + i, "Msg" + i, false);
        }
        // Admin recalled msg 1 later (5690L is >180s beyond origMsgTime=5400L and behind latest 200 msgs 5711..5910)
        busySvc.simulateNativeRecallDestroy(2, busyGrpUid, 1L, 5690L);
        byte[] lateDupPush = fieldBytes(1,
                buildGroupRecallQQMsg(busyGrpCode, "u_admin", new long[][]{{1L, 5400L, seenOld.msgRandom}}));
        byte[] resLateDup = PatchBridge.handleMsfPush(
                busySess, "trpc.msg.olpush.OlPushService.MsgPush", lateDupPush);
        assertTrue(resLateDup == null, "Already native-recalled deep msg suppressed cleanly");
        assertEquals(0, busySvc.nonExtCalls.get(),
                "DB pagination finds native grayTip in >250-msg group despite sSeenMsgCache");

        // 6. DB failure must NOT fall back to sSeenMsgCache to fabricate intact state
        TestMsgRecord seenNotRevoked = busySvc.addPeerMsg(mod, 2, busyGrpUid, 999L, 5920L, "SeenLive", true);
        busySvc.simulateDbFailure = true;
        AntiRevokeProtoHelper.RecallItem seenFailItem = new AntiRevokeProtoHelper.RecallItem(
                2, busyGrpUid, "u_admin", "s", 999L, 5920L, seenNotRevoked.msgRandom, new byte[0]);
        assertEquals(0, AntiRevokeDbHelper.queryLocalMsgState(busySess, seenFailItem),
                "DB_QUERY_FAILED must not let sSeenMsgCache rescue unknown DB state");
        AntiRevokeProtoHelper.RecallItem alreadyRevItem = new AntiRevokeProtoHelper.RecallItem(
                2, busyGrpUid, "u_admin", "s", 1L, 5400L, seenOld.msgRandom, new byte[0]);
        assertEquals(2, AntiRevokeDbHelper.queryLocalMsgState(busySess, alreadyRevItem),
                "Already revoked item still suppressed as 2 even during DB_QUERY_FAILED");

        // 7. Extreme busy group (>600 msgs exceeding 2 back-pages cap) with intact seen msg -> truncated fallback
        MockKernelMsgService megaSvc = new MockKernelMsgService();
        MockSession megaSess = new MockSession(megaSvc);
        long megaGrpCode = 99001122L;
        String megaGrpUid = String.valueOf(megaGrpCode);
        NetConnInfoCenter.sServerTimeMillis = 7000_000L;
        TestMsgRecord megaSeen = megaSvc.addPeerMsg(mod, 2, megaGrpUid, 1L, 5000L, "MegaSeen", true);
        for (int i = 2; i <= 700; i++) {
            megaSvc.addPeerMsg(mod, 2, megaGrpUid, i, 5600L + i, "Mega" + i, false);
        }
        AntiRevokeProtoHelper.RecallItem megaItem = new AntiRevokeProtoHelper.RecallItem(
                2, megaGrpUid, "u_admin", "s", 1L, 0L, megaSeen.msgRandom, new byte[0]);
        assertEquals(1, AntiRevokeDbHelper.queryLocalMsgState(megaSess, megaItem),
                "DB_NOT_FOUND_TRUNCATED beyond back-page cap still rescues seen intact msg");

        // 8. Performance guard:
        //    8a. Single uncached offline miss with msgTime > 0 in 700-msg group runs ONLY 2 queries (latest + window)
        int callsBeforeMiss = megaSvc.queryFilterCalls.get();
        AntiRevokeProtoHelper.RecallItem missedFastItem = new AntiRevokeProtoHelper.RecallItem(
                2, megaGrpUid, "u_admin", "s", 88888L, 4500L, 123L, new byte[0]);
        assertEquals(0, AntiRevokeDbHelper.queryLocalMsgState(megaSess, missedFastItem),
                "Uncached offline miss returns 0");
        assertEquals(2, megaSvc.queryFilterCalls.get() - callsBeforeMiss,
                "Uncached offline miss bails after latest + window (2 queries, no back-page sweep)");

        //    8b. Multi-item batch in one packet shares DB query results (5 items -> only 2 queries total)
        megaSvc.queryFilterCalls.set(0);
        TestMsgRecord recent1 = megaSvc.addPeerMsg(mod, 2, megaGrpUid, 701L, 6305L, "Rec701", false);
        TestMsgRecord recent2 = megaSvc.addPeerMsg(mod, 2, megaGrpUid, 702L, 6306L, "Rec702", false);
        byte[] batchPush = fieldBytes(1, buildGroupRecallQQMsg(megaGrpCode, "u_admin", new long[][]{
                {701L, 6305L, recent1.msgRandom},
                {702L, 6306L, recent2.msgRandom},
                {9001L, 4500L, 11L},
                {9002L, 4500L, 12L},
                {9003L, 4500L, 13L}
        }));
        byte[] batchOut = PatchBridge.handleMsfPush(
                megaSess, "trpc.msg.olpush.OlPushService.MsgPush", batchPush);
        assertEquals(2, megaSvc.nonExtCalls.get(), "Batch emitted 2 tips for recent local msgs");
        assertEquals(3, AntiRevokeProtoHelper.extractGroupRecalls(MiniProto.getBytes(batchOut, 1)).size(),
                "Batch preserved 3 offline misses");
        assertEquals(2, megaSvc.queryFilterCalls.get(),
                "5-item same-group batch executed ONLY 2 DB queries (1 latest + 1 shared window)");
    }

    public static void main(String[] args) {
        AntiRevokeTestSupport.ensurePatchEnvironment();
        AntiRevokeModule mod = new AntiRevokeModule();
        testPullRpcFiltering(mod);
        testNotifyStorageAndMsgPushField7(mod);
        testStaleSeenCacheVsNativeRecall(mod);
        testOfflinePassThroughAndMixedGroupBatch(mod);
        testTruncatedGroupFallbackAndDbAuthority(mod);
        testMsgPushMissedOriginalAndLockscreenGroup(mod);
        System.out.println("PASS: BackgroundRecallSyncTest (all scenarios passed)");
    }
}
