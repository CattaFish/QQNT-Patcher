package com.tencent.qqnt.patch.modules.chat;

import com.tencent.mobileqq.msf.core.NetConnInfoCenter;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.FallbackOnlyKernelMsgService;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.MockKernelMsgService;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.MockSession;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.TestMsgRecord;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.assertEquals;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.assertTrue;
import static com.tencent.qqnt.patch.modules.chat.AntiRevokeTestSupport.compareC2cMsgOrder;

/**
 * Offline regression tests for C2C recall gray-tip ordering, clock rollback protection, and DB state authority.
 */
public class C2cAntiRevokeOrderTest {

    private static AntiRevokeProtoHelper.RecallItem makeRecallItem(
            int chatType, String peerUid, long seq, long time, long rand) {
        return new AntiRevokeProtoHelper.RecallItem(chatType, peerUid, "op1", "sender1", seq, time, rand, new byte[0]);
    }

    private static void testIsRecallTipRecord() {
        assertTrue(!AntiRevokeDbHelper.isRecallTipRecord(new TestMsgRecord(1, "p", 1, 1, 1, 1, 2, 1, "")), "msgType=2 is intact");
        assertTrue(AntiRevokeDbHelper.isRecallTipRecord(new TestMsgRecord(1, "p", 1, 1, 1, 1, 5, 1, "")), "msgType=5 sub=1 is tip");
        assertTrue(AntiRevokeDbHelper.isRecallTipRecord(new TestMsgRecord(1, "p", 1, 1, 1, 1, 5, 4, "")), "msgType=5 sub=4 is tip");
        assertTrue(AntiRevokeDbHelper.isRecallTipRecord(new TestMsgRecord(1, "p", 1, 1, 1, 1, 5, 17, "")), "msgType=5 sub=17 is tip");
        TestMsgRecord recRecallTime = new TestMsgRecord(1, "p", 1, 1, 1, 1, 2, 1, "");
        recRecallTime.recallTime = 123L;
        assertTrue(AntiRevokeDbHelper.isRecallTipRecord(recRecallTime), "recallTime > 0 is tip");
    }

    private static void testNormalSameSecondRecallAndFollowUp(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_normal";
        NetConnInfoCenter.sServerTimeMillis = 2000_200L;
        TestMsgRecord m1 = svc.simulateIncomingPeerMsg(mod, peer, 10, 2000L, "M1");
        NetConnInfoCenter.sServerTimeMillis = 2000_400L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 10, 2000L, m1.msgRandom));
        assertEquals(1, svc.extCalls.get(), "T1 should use Ext");
        assertEquals(0, svc.liveDropCount.get(), "T1 live drop count == 0");

        NetConnInfoCenter.sServerTimeMillis = 2000_700L;
        svc.simulateIncomingPeerMsg(mod, peer, 11, 2000L, "M2");
        assertEquals(0, svc.liveDropCount.get(), "T2 follow-up M2 in same second should not drop live");

        List<TestMsgRecord> rows = svc.reloadAioTopToBottom(peer);
        assertEquals(3, rows.size(), "T2 db count == 3");
        assertTrue("M1".equals(rows.get(0).label), "T2 M1 at top");
        assertEquals(5, rows.get(1).msgType, "T2 grayTip strictly below M1");
        assertTrue("M2".equals(rows.get(2).label), "T2 M2 strictly below grayTip");
        assertTrue(svc.simulateNavigateBySeq(peer, 10).msgType != 5, "T1 navigate hits M1, not grayTip");
    }

    private static void testSkewedServerTime(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_skew";
        NetConnInfoCenter.sServerTimeMillis = 2000_500L;
        TestMsgRecord m1 = svc.simulateIncomingPeerMsg(mod, peer, 20, 2001L, "M1_ahead");
        NetConnInfoCenter.sServerTimeMillis = 2000_800L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 20, 2001L, m1.msgRandom));
        assertEquals(0, svc.liveDropCount.get(), "T3 skewed server time must not drop live");

        NetConnInfoCenter.sServerTimeMillis = 2000_900L;
        svc.simulateIncomingPeerMsg(mod, peer, 21, 2001L, "M2_ahead");
        assertEquals(0, svc.liveDropCount.get(), "T3 follow-up M2 must not drop live");

        List<TestMsgRecord> rows = svc.reloadAioTopToBottom(peer);
        assertTrue("M1_ahead".equals(rows.get(0).label), "T3 M1 first");
        assertEquals(5, rows.get(1).msgType, "T3 grayTip second");
        assertTrue("M2_ahead".equals(rows.get(2).label), "T3 M2 third");
        assertTrue(svc.simulateNavigateBySeq(peer, 20) == m1, "T3 click jump hits M1");
    }

    private static void testClockRollbackRecoveryWindow(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_rollback";
        NetConnInfoCenter.sServerTimeMillis = 2005_500L;
        TestMsgRecord m1 = svc.simulateIncomingPeerMsg(mod, peer, 30, 2005L, "M1_hi");
        svc.forceSmallReseed = true;
        NetConnInfoCenter.sServerTimeMillis = 2004_900L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 30, 2005L, m1.msgRandom));
        assertEquals(0, svc.liveDropCount.get(), "T4 rollback recall must not drop live");

        TestMsgRecord m2 = new TestMsgRecord(1, peer, (2005L << 32) | 0x60000000L, 31, 2005L, 999L, 2, 1, "M2_hi");
        svc.db.add(m2);
        svc.liveList.add(m2);
        mod.onRecvMsg(Collections.singletonList(m2));
        NetConnInfoCenter.sServerTimeMillis = 2005_800L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 31, 2005L, 999L));
        assertEquals(0, svc.liveDropCount.get(), "T4 rollback recovery window recall must not drop live");

        List<TestMsgRecord> rows = svc.reloadAioTopToBottom(peer);
        assertTrue("M1_hi".equals(rows.get(0).label), "T4 M1 above tip1");
        assertEquals(5, rows.get(1).msgType, "T4 tip1 below M1");
        assertTrue("M2_hi".equals(rows.get(2).label), "T4 M2 above tip2");
        assertEquals(5, rows.get(3).msgType, "T4 tip2 below M2");
        assertTrue(svc.simulateNavigateBySeq(peer, 30) == m1, "T4 jump 30 hits M1");
        assertTrue(svc.simulateNavigateBySeq(peer, 31) == m2, "T4 jump 31 hits M2");
    }

    private static void testMultiMessageResetSequence(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_repro4";
        NetConnInfoCenter.sServerTimeMillis = 2020_000L;
        svc.simulateSelfMsgWithoutOnRecv(peer, 1, 2020L, "self1");

        String[] labels = {"kk", "kk2", "pp", "hh", "1", "hjk"};
        long[] localClocks = {2021_600L, 2022_700L, 2023_800L, 2024_900L, 2025_500L, 2026_100L};
        long[] pushTimes   = {2021L,     2022L,     2023L,     2024L,     2025L,     2027L};
        long seq = 2;
        for (int i = 0; i < labels.length; i++) {
            NetConnInfoCenter.sServerTimeMillis = localClocks[i];
            TestMsgRecord rec = svc.simulateIncomingPeerMsg(mod, peer, seq, pushTimes[i], labels[i]);
            NetConnInfoCenter.sServerTimeMillis = localClocks[i] + 50L;
            AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, seq, pushTimes[i], rec.msgRandom));
            seq++;
        }

        NetConnInfoCenter.sServerTimeMillis = 2030_000L;
        svc.simulateSelfMsgWithoutOnRecv(peer, seq++, 2030L, "self2");

        NetConnInfoCenter.sServerTimeMillis = 2031_500L;
        TestMsgRecord hjk2 = svc.simulateIncomingPeerMsg(mod, peer, seq, 2031L, "hjk_reset");
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, seq++, 2031L, hjk2.msgRandom));

        TestMsgRecord one2 = svc.simulateIncomingPeerMsg(mod, peer, seq, 2032L, "one_fail_case");
        svc.forceSmallReseed = true;
        NetConnInfoCenter.sServerTimeMillis = 2031_900L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, seq++, 2032L, one2.msgRandom));

        assertEquals(0, svc.liveDropCount.get(), "T5 zero live drops");
        List<TestMsgRecord> rows = svc.reloadAioTopToBottom(peer);
        for (int i = 0; i < rows.size(); i++) {
            TestMsgRecord r = rows.get(i);
            if (r.msgType == 2 && !"self1".equals(r.label) && !"self2".equals(r.label)) {
                assertTrue(i + 1 < rows.size() && rows.get(i + 1).msgType == 5,
                        "T5 grayTip must immediately follow recalled msg: " + r.label);
                assertTrue(svc.simulateNavigateBySeq(peer, r.msgSeq) == r,
                        "T5 jump must hit original msg: " + r.label);
            }
        }
    }

    private static void testSelfTailAnchor(AntiRevokeModule mod) {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_self_tail";
        NetConnInfoCenter.sServerTimeMillis = 2040_500L;
        TestMsgRecord p1 = svc.simulateIncomingPeerMsg(mod, peer, 100, 2040L, "P1");
        svc.simulateSelfMsgWithoutOnRecv(peer, 101, 2042L, "S1_tail");

        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 100, 2040L, p1.msgRandom));
        assertEquals(0, svc.liveDropCount.get(), "T6 grayTip must beat self tail S1 in live AIO");
        List<TestMsgRecord> rows = svc.reloadAioTopToBottom(peer);
        assertTrue("P1".equals(rows.get(0).label), "T6 P1 first");
        assertTrue("S1_tail".equals(rows.get(1).label), "T6 S1 second");
        assertEquals(5, rows.get(2).msgType, "T6 grayTip at tail after S1");
        assertTrue(svc.simulateNavigateBySeq(peer, 100) == p1, "T6 jump 100 hits P1");
    }

    private static void testSyncDbReuseAndLatestFallback() {
        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        String peer = "u_sync";
        TestMsgRecord a = new TestMsgRecord(1, peer, (3000L << 32) | 0x70000000L, 201, 3000L, 11L, 2, 1, "syncA");
        TestMsgRecord b = new TestMsgRecord(1, peer, (3000L << 32) | 0x70000005L, 202, 3000L, 12L, 2, 1, "syncB");
        svc.db.add(a);
        svc.db.add(b);
        svc.liveList.add(a);
        svc.liveList.add(b);

        svc.forceSmallReseed = true;
        NetConnInfoCenter.sServerTimeMillis = 3000_500L;

        AntiRevokeProtoHelper.RecallItem itemA = makeRecallItem(1, peer, 201, 3000L, 11L);
        assertEquals(1, AntiRevokeDbHelper.queryLocalMsgState(sess, itemA), "T7 queryLocalMsgState finds syncA");
        int queriesBeforeEmitA = svc.queryFilterCalls.get();
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, itemA);
        AntiRevokeDbHelper.clearSyncDbScannedPeer();
        assertEquals(queriesBeforeEmitA, svc.queryFilterCalls.get(),
                "T7 should skip duplicate queryMsgsWithFilterEx after sync scan");

        AntiRevokeProtoHelper.RecallItem itemB = makeRecallItem(1, peer, 202, 3000L, 12L);
        assertEquals(1, AntiRevokeDbHelper.queryLocalMsgState(sess, itemB), "T7 queryLocalMsgState finds syncB");
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, itemB);
        AntiRevokeDbHelper.clearSyncDbScannedPeer();

        assertEquals(0, svc.liveDropCount.get(), "T7 sync consecutive recalls zero live drops");
        List<TestMsgRecord> rows = svc.reloadAioTopToBottom(peer);
        assertTrue("syncA".equals(rows.get(0).label), "T7 syncA idx 0");
        assertTrue("syncB".equals(rows.get(1).label), "T7 syncB idx 1");
        assertEquals(5, rows.get(2).msgType, "T7 tipA after syncB");
        assertEquals(5, rows.get(3).msgType, "T7 tipB strictly after tipA");
        assertTrue(compareC2cMsgOrder(rows.get(3), rows.get(2)) > 0, "T7 tipB > tipA");
        assertTrue(svc.simulateNavigateBySeq(peer, 201) == a, "T7 jump 201 hits syncA");
        assertTrue(svc.simulateNavigateBySeq(peer, 202) == b, "T7 jump 202 hits syncB");

        MockKernelMsgService fbSvc = new MockKernelMsgService();
        fbSvc.simulateEmptyFilterQuery = true;
        MockSession fbSess = new MockSession(fbSvc);
        String peerFb = "u_latest_fb";
        fbSvc.simulateSelfMsgWithoutOnRecv(peerFb, 250, 3050L, "self_latest");
        fbSvc.forceSmallReseed = true;
        NetConnInfoCenter.sServerTimeMillis = 3049_500L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(fbSess, makeRecallItem(1, peerFb, 249, 3048L, 19L));
        assertEquals(1, fbSvc.latestDbCalls.get(), "T7b fell back to getLatestDbMsgs");
        assertEquals(0, fbSvc.liveDropCount.get(), "T7b grayTip beats self_latest in live AIO");
        List<TestMsgRecord> fbRows = fbSvc.reloadAioTopToBottom(peerFb);
        assertTrue("self_latest".equals(fbRows.get(0).label), "T7b self_latest first");
        assertEquals(5, fbRows.get(1).msgType, "T7b grayTip strictly after self_latest");
    }

    private static void testFallbacksAndStateSemantics() {
        FallbackOnlyKernelMsgService fbOnly = new FallbackOnlyKernelMsgService();
        MockSession fbOnlySess = new MockSession(fbOnly);
        NetConnInfoCenter.sServerTimeMillis = 3100_000L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(fbOnlySess, makeRecallItem(1, "u_fallback", 301, 3100L, 55L));
        assertEquals(1, fbOnly.nonExtCalls.get(), "T8 fallback invokes addLocalJsonGrayTipMsg once");

        MockKernelMsgService svc = new MockKernelMsgService();
        MockSession sess = new MockSession(svc);
        NetConnInfoCenter.sServerTimeMillis = 3200_000L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(2, "g_123456", 401, 3200L, 77L));
        assertEquals(1, svc.nonExtCalls.get(), "T9 group recall calls regular addLocalJsonGrayTipMsg");
        assertEquals(0, svc.extCalls.get(), "T9 group recall does not call C2C Ext path");

        assertEquals(0, AntiRevokeDbHelper.queryLocalMsgState(sess, makeRecallItem(1, "u_missing", 999, 3300L, 88L)),
                "T10 missing msg returns LOCAL_NOT_FOUND (0)");

        String peer = "u_dup_native";
        TestMsgRecord intact = new TestMsgRecord(1, peer, (3400L << 32) | 0x1000L, 501, 3400L, 666L, 2, 1, "dupMsg");
        svc.db.add(intact);
        NetConnInfoCenter.sServerTimeMillis = 3400_500L;
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 501, 3400L, 666L));
        int callsAfterFirst = svc.extCalls.get();
        AntiRevokeGrayTipHelper.emitInterceptGrayTipOnce(sess, makeRecallItem(1, peer, 501, 3400L, 666L));
        assertEquals(callsAfterFirst, svc.extCalls.get(), "T11a duplicate emit suppressed");
        assertEquals(2, AntiRevokeDbHelper.queryLocalMsgState(sess, makeRecallItem(1, peer, 501, 3400L, 666L)),
                "T11a queryLocalMsgState returns LOCAL_EXISTS_GRAYTIP (2)");

        TestMsgRecord nativeRecalled = new TestMsgRecord(1, peer, (3410L << 32) | 0x2000L, 502, 3410L, 777L, 5, 4, "nativeRevoked");
        svc.db.add(nativeRecalled);
        assertEquals(2, AntiRevokeDbHelper.queryLocalMsgState(sess, makeRecallItem(1, peer, 502, 3410L, 777L)),
                "T11b native recalled row returns LOCAL_EXISTS_GRAYTIP (2)");

        TestMsgRecord borrowedTip = new TestMsgRecord(1, peer, (3420L << 32) | 0x3000L, 503, 3420L, 888L, 5, 17, "priorTip");
        TestMsgRecord intactTarget = new TestMsgRecord(1, peer, (3420L << 32) | 0x2000L, 503, 3420L, 889L, 2, 1, "intact503");
        assertEquals(1, AntiRevokeDbHelper.matchInList(Arrays.asList(borrowedTip, intactTarget), 503L, 3420L, 889L),
                "T11c borrowed tip must not shadow unrevoked intact msg");
        assertEquals(2, AntiRevokeDbHelper.matchInList(Arrays.asList(svc.db.get(svc.db.size() - 2), intact), 501L, 3400L, 666L),
                "T11c already-revoked seq with both intact+tip returns LOCAL_EXISTS_GRAYTIP (2)");
    }

    public static void main(String[] args) {
        AntiRevokeTestSupport.ensurePatchEnvironment();
        AntiRevokeModule mod = new AntiRevokeModule();
        testIsRecallTipRecord();
        testNormalSameSecondRecallAndFollowUp(mod);
        testSkewedServerTime(mod);
        testClockRollbackRecoveryWindow(mod);
        testMultiMessageResetSequence(mod);
        testSelfTailAnchor(mod);
        testSyncDbReuseAndLatestFallback();
        testFallbacksAndStateSemantics();
        System.out.println("PASS: C2cAntiRevokeOrderTest (all scenarios passed)");
    }
}
