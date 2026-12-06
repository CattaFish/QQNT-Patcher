package com.tencent.qqnt.kernel.nativeinterface;

import java.util.ArrayList;

public final class QueryMsgsParams {
    public ChatInfo chatInfo;
    public ArrayList<?> filterMsgType;
    public ArrayList<String> filterSendersUid;
    public long filterMsgFromTime;
    public long filterMsgToTime;
    public int pageLimit;
    public boolean isIncludeCurrent;
    public boolean isReverseOrder;

    public QueryMsgsParams(ChatInfo chatInfo,
                           ArrayList<?> filterMsgType,
                           ArrayList<String> filterSendersUid,
                           long filterMsgFromTime,
                           long filterMsgToTime,
                           int pageLimit,
                           boolean isIncludeCurrent,
                           boolean isReverseOrder) {
        this.chatInfo = chatInfo;
        this.filterMsgType = filterMsgType;
        this.filterSendersUid = filterSendersUid;
        this.filterMsgFromTime = filterMsgFromTime;
        this.filterMsgToTime = filterMsgToTime;
        this.pageLimit = pageLimit;
        this.isIncludeCurrent = isIncludeCurrent;
        this.isReverseOrder = isReverseOrder;
    }
}
