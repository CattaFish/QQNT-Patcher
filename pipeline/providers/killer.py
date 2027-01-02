# -*- coding: utf-8 -*-
import os
import sys
from .base import BaseProvider
from .apksig_helper import (
    has_release_signing_env,
    is_release_signing_required,
    sign_apk_with_rotation,
    verify_apk,
)
from .. import killer_config as KC
from ..context import Colors


class KillerProvider(BaseProvider):
    name = "killer"

    def get_extra_dexes(self, ctx, start_dex_idx=None):
        if getattr(ctx, "killer_app_dex", None) and os.path.isfile(ctx.killer_app_dex):
            idx = start_dex_idx if start_dex_idx is not None else (ctx.max_dex_idx + 3)
            dex_name = f"classes{idx}.dex"
            return [(dex_name, ctx.killer_app_dex)]
        ctx.log("ERR", "killer_app.dex 缺失，无法注入")
        return []

    def get_extra_sos(self, ctx, target_abis):
        so_list = []
        lib_root = os.path.join(ctx.root_dir, KC.KILLER_LIB_DIR)
        for abi in target_abis:
            src = os.path.join(lib_root, abi, KC.SO_FILE_NAME)
            if os.path.isfile(src):
                so_list.append((abi, f"lib/{abi}/{KC.SO_FILE_NAME}", src))
        if not so_list:
            ctx.log("ERR", f"未找到 {KC.SO_FILE_NAME}，请先编译 killer_native 到 {KC.KILLER_LIB_DIR}/<abi>/")
            raise SystemExit(1)
        return so_list

    def _ensure_keystore(self, ctx):
        if not os.path.exists(ctx.fixed_keystore):
            ctx.log("INFO", "初始化本地签名证书 (keytool)...")
            ctx.run_cmd([
                "keytool", "-genkeypair", "-v",
                "-keystore", ctx.fixed_keystore,
                "-alias", "androiddebugkey",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
                "-storepass", "android", "-keypass", "android",
                "-dname", "CN=Android Debug,O=Android,C=US",
            ])
        return ctx.fixed_keystore

    def sign(self, ctx, in_apk, out_apk):
        if not ctx.host_entry_path:
            ctx.log("ERR", "host_entry_path 为空，终止 Killer 打包")
            sys.exit(1)

        # 检测到正式签名环境变量时，NeoPacker 仅做数据复用装配 (--no-sign)，
        # 避免事后跑 apksigner sign/zipalign 破坏复用偏移，再由 RotationSigner 原地注入 V2/V3 签名块
        use_release = has_release_signing_env()
        if is_release_signing_required() and not use_release:
            ctx.log("ERR", "已启用 PATCH_REQUIRE_RELEASE_SIGN=1，但未检测到正式签名密钥配置")
            sys.exit(1)

        neoapk_jar = os.path.join(ctx.tools_dir, "neoapk.jar")
        inject_dir = os.path.join(ctx.work_dir, "inject")
        cp = ctx.join_classpath(neoapk_jar, ctx.engine_bin)

        if use_release:
            ctx.log("INFO", f"启动 NeoPacker 流式装配引擎 ({Colors.CYAN}Killer模式 / 原包数据复用 / 移交 RotationSigner{Colors.RESET})")
            cmd = [
                "java", "-cp", cp, "com.tencent.qqnt.patcher.NeoPacker",
                ctx.input_apk, out_apk, inject_dir, "--no-sign",
                f"--host-path={ctx.host_entry_path}",
            ]
        else:
            ctx.log("WARN", "未配置正式签名密钥，回退使用本地 debug.keystore (非正式包，无法覆盖正式包)")
            ctx.log("INFO", f"启动 NeoPacker 流式装配引擎 ({Colors.CYAN}Killer模式 / 原包数据复用 / V2原地签名{Colors.RESET})")
            keystore_path = self._ensure_keystore(ctx)
            cmd = [
                "java", "-cp", cp, "com.tencent.qqnt.patcher.NeoPacker",
                ctx.input_apk, out_apk, inject_dir, keystore_path,
                f"--host-path={ctx.host_entry_path}",
            ]

        def handle_packer_output(line):
            if "数据复用完成:" in line:
                m_count = line.split("数据复用完成:")[1].strip()
                print(f"  {Colors.CYAN}│{Colors.RESET} 数据复用映射: {Colors.BOLD}{m_count}{Colors.RESET}")
            elif "V2 签名完成" in line:
                print(f"  {Colors.CYAN}│{Colors.RESET} V2 原地签名: {Colors.GREEN}OK{Colors.RESET}")
            elif use_release and "跳过签名阶段" in line:
                print(f"  {Colors.CYAN}│{Colors.RESET} 签名阶段移交: {Colors.CYAN}RotationSigner (V2 + V3){Colors.RESET}")
            elif "致命异常" in line or "[ERROR]" in line:
                ctx.log("ERR", line)

        ret = ctx.run_cmd_stream(cmd, on_line=handle_packer_output)
        if ret != 0 or not os.path.isfile(out_apk):
            ctx.log("ERR", "NeoPacker 打包流程失败！")
            sys.exit(1)

        if use_release:
            # 正式签名模式：原地注入签名块并强制执行 apksigner 校验
            sign_apk_with_rotation(ctx, out_apk, out_apk)
        else:
            # 调试回退模式：官方 apksigner 验签（仅告警不阻断）
            verify_apk(ctx, out_apk, strict=False)