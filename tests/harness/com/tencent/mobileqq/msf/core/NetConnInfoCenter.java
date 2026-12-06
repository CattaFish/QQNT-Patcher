package com.tencent.mobileqq.msf.core;

public final class NetConnInfoCenter {
    public static volatile long sServerTimeMillis = 0L;

    public static long getServerTimeMillis() {
        return sServerTimeMillis;
    }
}
