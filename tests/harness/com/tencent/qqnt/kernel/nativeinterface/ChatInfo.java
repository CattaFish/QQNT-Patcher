package com.tencent.qqnt.kernel.nativeinterface;

public final class ChatInfo {
    public int chatType;
    public String peerUid;

    public ChatInfo(int chatType, String peerUid) {
        this.chatType = chatType;
        this.peerUid = peerUid;
    }
}
