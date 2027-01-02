# -*- coding: utf-8 -*-
import getpass
import hashlib
import os
import shutil
import subprocess
import sys

APKSIG_DOWNLOAD_URL = (
    "https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.3.0/apksig-8.3.0.jar"
)


def _env(key):
    return (os.environ.get(key) or "").strip()


def has_release_signing_env():
    return bool(_env("PATCH_SIGN_KS") or (_env("PATCH_SIGN_PK8") and _env("PATCH_SIGN_CERT")))


def is_release_signing_required():
    return _env("PATCH_REQUIRE_RELEASE_SIGN") == "1"


def _check_apksig_jar(ctx):
    apksig_jar = os.path.join(ctx.tools_dir, "apksig.jar")
    if not os.path.isfile(apksig_jar):
        ctx.log("ERR", f"缺少 tools/apksig.jar，请下载: {APKSIG_DOWNLOAD_URL}")
        sys.exit(1)
    return apksig_jar


def prepare_release_signing(ctx):
    """
    决议本次构建是否启用正式签名，返回 (use_release, env_overrides)。
    优先级: 显式环境变量 PATCH_SIGN_* > 项目根目录 .signing/ > 回退 debug.keystore。
    """
    if has_release_signing_env():
        _check_apksig_jar(ctx)
        return True, {}

    sign_dir = os.path.join(ctx.root_dir, ".signing")
    ks_path = ""
    for cand in ("release.p12", "release.jks"):
        p = os.path.join(sign_dir, cand)
        if os.path.isfile(p):
            ks_path = p
            break

    if not ks_path:
        if is_release_signing_required():
            ctx.log("ERR", "已启用 PATCH_REQUIRE_RELEASE_SIGN=1，但未检测到正式签名密钥或 .signing/")
            sys.exit(1)
        return False, {}

    # 检测到密钥库后强制校验配套轮换文件和 apksig.jar，避免静默回退误签
    old_pk8 = os.path.join(sign_dir, "testkey.pk8")
    old_cert = os.path.join(sign_dir, "testkey.x509.pem")
    lineage = os.path.join(sign_dir, "lineage.bin")
    missing = [
        os.path.basename(p) for p in (old_pk8, old_cert, lineage) if not os.path.isfile(p)
    ]
    if missing:
        ctx.log("ERR", f"检测到 .signing/ 密钥库，但缺少配套文件: {', '.join(missing)}")
        sys.exit(1)

    _check_apksig_jar(ctx)

    ks_pass = _env("PATCH_SIGN_KS_PASS")
    if not ks_pass:
        if not sys.stdin.isatty():
            ctx.log("ERR", "检测到 .signing/，但未设置 PATCH_SIGN_KS_PASS 且当前为非交互终端")
            sys.exit(1)
        ks_pass = getpass.getpass(f"输入 {os.path.basename(ks_path)} 密码: ")
        if not ks_pass:
            ctx.log("ERR", "密钥库密码不能为空")
            sys.exit(1)

    ctx.log("INFO", "检测到 .signing/，启用正式 V2+V3 轮换签名")
    overrides = {
        "PATCH_SIGN_KS": ks_path,
        "PATCH_SIGN_KS_PASS": ks_pass,
        "PATCH_OLD_PK8": old_pk8,
        "PATCH_OLD_CERT": old_cert,
        "PATCH_SIGN_LINEAGE": lineage,
        "PATCH_MIN_SDK": _env("PATCH_MIN_SDK") or "24",
        "PATCH_ROTATION_MIN_SDK": _env("PATCH_ROTATION_MIN_SDK") or "28",
    }
    return True, overrides


def _ensure_rotation_signer_compiled(ctx):
    apksig_jar = _check_apksig_jar(ctx)
    src_java = os.path.join(ctx.tools_dir, "RotationSigner.java")

    if not os.path.isfile(src_java):
        ctx.log("ERR", f"缺少 {src_java}")
        sys.exit(1)

    h = hashlib.sha256()
    with open(src_java, "rb") as f:
        h.update(f.read())
    st = os.stat(apksig_jar)
    h.update(f"|{st.st_size}|{int(st.st_mtime)}".encode("utf-8"))
    cache_key = h.hexdigest()[:16]

    bin_dir = os.path.join(ctx.work_dir, "signer_bin")
    key_file = os.path.join(bin_dir, "cache_key.txt")
    cls_file = os.path.join(bin_dir, "com", "tencent", "qqnt", "patcher", "RotationSigner.class")

    if os.path.isfile(cls_file) and os.path.isfile(key_file):
        try:
            with open(key_file, "r", encoding="utf-8") as f:
                if f.read().strip() == cache_key:
                    return bin_dir, apksig_jar
        except Exception:
            pass

    shutil.rmtree(bin_dir, ignore_errors=True)
    os.makedirs(bin_dir, exist_ok=True)

    ctx.log("INFO", "编译 RotationSigner (基于 tools/apksig.jar)...")
    ctx.run_cmd([
        "javac", "-encoding", "UTF-8",
        "-cp", apksig_jar,
        "-d", bin_dir,
        src_java,
    ])
    with open(key_file, "w", encoding="utf-8") as f:
        f.write(cache_key)
    return bin_dir, apksig_jar


def sign_apk_with_rotation(ctx, in_apk, out_apk, env_overrides=None):
    bin_dir, apksig_jar = _ensure_rotation_signer_compiled(ctx)
    cp = ctx.join_classpath(bin_dir, apksig_jar)

    cmd = [
        "java", "-cp", cp,
        "com.tencent.qqnt.patcher.RotationSigner",
        in_apk, out_apk,
    ]

    # 仅在子进程调用期间注入临时环境变量，结束后立即恢复，避免密码残留
    saved = {}
    if env_overrides:
        for k, v in env_overrides.items():
            saved[k] = os.environ.get(k)
            os.environ[k] = str(v)
    try:
        ret = ctx.run_cmd_stream(cmd)
    finally:
        for k, old_v in saved.items():
            if old_v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = old_v

    if ret != 0 or not os.path.isfile(out_apk):
        ctx.log("ERR", "RotationSigner 原地签名失败")
        sys.exit(1)

    verify_apk(ctx, out_apk, strict=True)


def verify_apk(ctx, apk_path, strict=False):
    min_sdk = _env("PATCH_MIN_SDK") or "24"
    apksigner_bin = ctx.find_tool("apksigner")
    if not (os.path.isfile(apksigner_bin) or shutil.which(apksigner_bin)):
        if strict:
            ctx.log("WARN", "未找到 apksigner，跳过签名校验")
        return

    res = subprocess.run(
        [apksigner_bin, "verify", "--min-sdk-version", min_sdk, "--print-certs", apk_path],
        capture_output=True, text=True
    )
    if res.returncode == 0:
        ctx.log("OK", f"官方 apksigner (min-sdk={min_sdk}) 签名链校验通过")
        for line in res.stdout.splitlines():
            s = line.strip()
            if s.startswith(("Signer #", "V2 Signer", "V3", "Verified using")):
                print(f"    {s}")
    else:
        msg = (res.stderr or res.stdout).strip()
        if strict:
            ctx.log("ERR", f"apksigner (min-sdk={min_sdk}) 校验失败:\n{msg}")
            sys.exit(1)
        ctx.log("WARN", f"apksigner 校验提示: {msg}")