# -*- coding: utf-8 -*-
import os
import sys
from .base import BaseProvider
from .apksig_helper import (
    has_release_signing_env,
    is_release_signing_required,
    sign_apk_with_rotation,
)
from ..context import Colors


class DebugSignerProvider(BaseProvider):
    name = "debug"

    def sign(self, ctx, in_apk, out_apk):
        # 纯净模式（无 Killer 壳）在配置了正式签名环境变量时，同样统一走 RotationSigner 签名
        use_release = has_release_signing_env()
        if is_release_signing_required() and not use_release:
            ctx.log("ERR", "已启用 PATCH_REQUIRE_RELEASE_SIGN=1，但未检测到正式签名密钥配置")
            sys.exit(1)

        neoapk_jar = os.path.join(ctx.tools_dir, "neoapk.jar")
        inject_dir = os.path.join(ctx.work_dir, "inject")
        cp = ctx.join_classpath(neoapk_jar, ctx.engine_bin)

        if use_release:
            ctx.log("INFO", f"启动 NeoPacker 纯净模式装配 ({Colors.CYAN}合并条目 / 无Killer壳 / 正式签名{Colors.RESET})")
            cmd = [
                "java", "-cp", cp, "com.tencent.qqnt.patcher.NeoPacker",
                ctx.input_apk, out_apk, inject_dir, "--no-killer", "--no-sign",
            ]
        else:
            ctx.log("WARN", "未配置正式签名密钥，回退使用本地 debug.keystore (非正式包)")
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
            cmd = [
                "java", "-cp", cp, "com.tencent.qqnt.patcher.NeoPacker",
                ctx.input_apk, out_apk, inject_dir, ctx.fixed_keystore, "--no-killer",
            ]

        ret = ctx.run_cmd_stream(cmd)
        if ret != 0 or not os.path.isfile(out_apk):
            ctx.log("ERR", "NeoPacker 纯净装配失败！")
            sys.exit(1)

        if use_release:
            sign_apk_with_rotation(ctx, out_apk, out_apk)
        else:
            ctx.log("OK", "纯净打包签名完成")