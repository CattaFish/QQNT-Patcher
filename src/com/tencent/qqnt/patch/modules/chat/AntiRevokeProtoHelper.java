package com.tencent.qqnt.patch.modules.chat;

import com.tencent.qqnt.patch.AppContext;
import com.tencent.qqnt.patch.plugin.MsgSender;
import com.tencent.qqnt.patch.util.MiniProto;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 撤回信令的 Protobuf 识别、结构解析与树形剥离重写器。
 */
final class AntiRevokeProtoHelper {

    static final String TAG = "AntiRevoke";

    // 0x857 通知总线中，群消息撤回的专属枚举值 (opt_enum_type == 7)
    static final int ENUM_TYPE_GROUP_RECALL = 7;

    static final int CMD_GROUP_SYS = 0x2DC;
    static final int SUB_GROUP_RECALL = 0x11;
    static final int CMD_C2C_SYS = 0x210;
    static final int SUB_C2C_RECALL = 0x8A;

    private static volatile String sCachedSelfUin = "";
    private static volatile String sCachedSelfUid = "";

    private AntiRevokeProtoHelper() {}

    static final class RecallItem {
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

    static int checkRevokeType(byte[] buf) {
        if (buf == null || buf.length < 5) return 0;
        byte[] qqMsg = MiniProto.getBytes(buf, 1);
        return parseQQMsgRevokeType(qqMsg);
    }

    static int parseQQMsgRevokeType(byte[] qqMsg) {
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

    static boolean hasRecallSignature(byte[] data) {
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

    static String resolveSelfUid(byte[] fallbackHeaderBytes) {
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

    static boolean isSelfOperator(String operatorUid, byte[] fallbackHeaderBytes) {
        if (operatorUid == null || operatorUid.isEmpty()) return false;
        String selfUid = resolveSelfUid(fallbackHeaderBytes);
        return selfUid != null && !selfUid.isEmpty() && selfUid.equals(operatorUid);
    }

    static byte[] unwrapGroup0x2dcBody(byte[] opBytes) {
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

    static long parseGroupCode(byte[] notifyBody, byte[] headerBytes, byte[] rawOpBytes) {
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

    static List<RecallItem> extractGroupRecalls(byte[] qqMsg) {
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

    static List<RecallItem> extractC2CRecalls(byte[] qqMsg) {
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

    static boolean isFirstFieldVarint(byte[] data, int fieldNum) {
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

    static String uinToUidSafe(long uin) {
        if (uin <= 10000L) return "";
        try {
            String uid = MsgSender.getUidFromUin(String.valueOf(uin));
            return uid != null ? uid : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    static byte[] stripMatchingItemsFromSyncLeaf(byte[] qqMsg, int revokeType, Set<Integer> dropIndices) {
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

    static byte[] filterRepeatedSubField(byte[] data, int targetFn, Set<Integer> dropIndices) throws Exception {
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

    static byte[] removeField(byte[] data, int targetFn) {
        if (data == null || data.length == 0) return null;
        try {
            return rewriteFieldBytes(data, targetFn, null);
        } catch (Throwable t) {
            return data;
        }
    }

    static byte[] replaceFieldBytes(byte[] data, int targetFn, byte[] replacement) throws Exception {
        return rewriteFieldBytes(data, targetFn, replacement);
    }

    static byte[] rewriteFieldBytes(byte[] data, int targetFn, byte[] replacement) throws Exception {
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
}
