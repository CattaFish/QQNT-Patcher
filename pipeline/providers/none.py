# -*- coding: utf-8 -*-
import os
import sys
from .base import BaseProvider

class NoneSignerProvider(BaseProvider):
    name = "none"

    def sign(self, ctx, in_apk, out_apk):
        ctx.log("INFO", "启动 NeoPacker 免签模式装配 (跳过签名流程)")
        neoapk_jar = os.path.join(ctx.tools_dir, "neoapk.jar")
        inject_dir = os.path.join(ctx.work_dir, "inject")
        cp = ctx.join_classpath(neoapk_jar, ctx.engine_bin)

        cmd = [
            "java", "-cp", cp, "com.tencent.qqnt.patcher.NeoPacker",
            ctx.input_apk, out_apk, inject_dir, "--no-killer", "--no-sign",
        ]
        ret = ctx.run_cmd_stream(cmd)
        if ret != 0 or not os.path.isfile(out_apk):
            ctx.log("ERR", "NeoPacker 免签装配失败！")
            sys.exit(1)
        ctx.log("OK", "免签装配完成")