package com.tencent.qqnt.kernel.nativeinterface;

public final class JsonGrayMsgInfo {
    public long msgId;
    public long msgSeq;
    public long msgRandom;
    public long msgTime;
    public long senderUin;

    public JsonGrayMsgInfo(long msgId, long msgSeq, long msgRandom, long msgTime, long senderUin) {
        this.msgId = msgId;
        this.msgSeq = msgSeq;
        this.msgRandom = msgRandom;
        this.msgTime = msgTime;
        this.senderUin = senderUin;
    }
}
