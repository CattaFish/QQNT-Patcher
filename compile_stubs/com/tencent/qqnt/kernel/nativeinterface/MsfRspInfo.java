package com.tencent.qqnt.kernel.nativeinterface;

import java.util.HashMap;

/**
 * Compile-only stub for QQNT kernel MsfRspInfo (never packaged into patch_classes.dex).
 */
public final class MsfRspInfo {
    public int result;
    public int rspCode;
    public String errMsg;
    public byte[] pbBuffer;
    public HashMap<String, byte[]> transInfoMap;

    public byte[] getPbBuffer() {
        return this.pbBuffer;
    }

    public String getErrMsg() {
        return this.errMsg;
    }

    public int getRspCode() {
        return this.rspCode;
    }

    public int getResult() {
        return this.result;
    }

    public HashMap<String, byte[]> getTransInfoMap() {
        return this.transInfoMap;
    }
}
