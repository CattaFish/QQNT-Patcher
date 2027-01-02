# -*- coding: utf-8 -*-
import hashlib
import os
import shutil
import subprocess
import sys


def _env(key):
    return (os.environ.get(key) or "").strip()


def has_release_signing_env():
    return bool(_env("PATCH_SIGN_KS") or (_env("PATCH_SIGN_PK8") and _env("PATCH_SIGN_CERT")))


def is_release_signing_required():
    return _env("PATCH_REQUIRE_RELEASE_SIGN") == "1"


def _ensure_rotation_signer_compiled(ctx):
    apksig_jar = os.path.join(ctx.tools_dir, "apksig.jar")
    src_java = os.path.join(ctx.tools_dir, "RotationSigner.java")

    if not os.path.isfile(apksig_jar):
        ctx.log(
            "ERR",
            "缺少 tools/apksig.jar，请下载: "
            "https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.3.0/apksig-8.3.0.jar"
        )
        sys.exit(1)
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


def sign_apk_with_rotation(ctx, in_apk, out_apk):
    bin_dir, apksig_jar = _ensure_rotation_signer_compiled(ctx)
    cp = ctx.join_classpath(bin_dir, apksig_jar)

    cmd = [
        "java", "-cp", cp,
        "com.tencent.qqnt.patcher.RotationSigner",
        in_apk, out_apk,
    ]
    ret = ctx.run_cmd_stream(cmd)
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
            if s.startswith("Signer #") or "Verified using" in s:
                print(f"    {s}")
    else:
        msg = (res.stderr or res.stdout).strip()
        if strict:
            ctx.log("ERR", f"apksigner (min-sdk={min_sdk}) 校验失败:\n{msg}")
            sys.exit(1)
        ctx.log("WARN", f"apksigner 校验提示: {msg}")