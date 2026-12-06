# -*- coding: utf-8 -*-
import os
import sys
from .base import BaseProvider
from ..context import Colors

class DebugSignerProvider(BaseProvider):
    name = "debug"

    def sign(self, ctx, in_apk, out_apk):
        ctx.log("INFO", f"启动 NeoPacker 纯净模式装配 ({Colors.CYAN}合并条目 / Debug签名 / 无Killer壳{Colors.RESET})")
        if not os.path.exists(ctx.fixed_keystore):
            ctx.run_cmd([
                "keytool", "-genkeypair", "-v",
                "-keystore", ctx.fixed_keystore,
                "-alias", "androiddebugkey",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
                "-storepass", "android", "-keypass", "android",
                "-dname", "CN=Android Debug,O=Android,C=US",
            ])

        neoapk_jar = os.path.join(ctx.tools_dir, "neoapk.jar")
        inject_dir = os.path.join(ctx.work_dir, "inject")
        cp = ctx.join_classpath(neoapk_jar, ctx.engine_bin)

        cmd = [
            "java", "-cp", cp, "com.tencent.qqnt.patcher.NeoPacker",
            ctx.input_apk, out_apk, inject_dir, ctx.fixed_keystore, "--no-killer",
        ]
        ret = ctx.run_cmd_stream(cmd)
        if ret != 0 or not os.path.isfile(out_apk):
            ctx.log("ERR", "NeoPacker 纯净装配失败！")
            sys.exit(1)
        ctx.log("OK", "纯净打包签名完成")