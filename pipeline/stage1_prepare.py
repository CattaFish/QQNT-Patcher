# -*- coding: utf-8 -*-
import os
import sys
import shutil
import zipfile
from .subid_sync import sync_subid_incremental
from .context import Colors


def _resolve_tool(ctx, name):
    p = ctx.find_tool(name)
    if (p == name) and not os.path.isfile(p) and (shutil.which(name) is None):
        ctx.log("ERR", f"未找到 {name}，请安装 Android SDK build-tools 并加入 PATH")
        sys.exit(1)
    return p


def _write_javac_argfile(args_path, paths):
    os.makedirs(os.path.dirname(args_path), exist_ok=True)
    with open(args_path, "w", encoding="utf-8") as f:
        for p in paths:
            escaped = p.replace("\\", "/").replace('"', '\\"')
            f.write(f'"{escaped}"\n')
    return args_path


def _compile_java_tree(ctx, source_files, out_dir, cp_entries, sourcepath=None, argfile_path=None):
    os.makedirs(out_dir, exist_ok=True)
    cmd = ["javac", "-encoding", "UTF-8", "-cp", ctx.join_classpath(*cp_entries)]
    if sourcepath:
        cmd.extend(["-sourcepath", sourcepath])
    cmd.extend(["-d", out_dir])
    if argfile_path:
        _write_javac_argfile(argfile_path, source_files)
        cmd.append(f"@{argfile_path}")
    else:
        cmd.extend(source_files)
    ctx.run_cmd(cmd)


def _cleanup_stale_classes(src_dir, bin_dir, java_files):
    """清理已被删除或重命名的源码残留的旧 .class 文件"""
    valid_stems = {
        os.path.splitext(os.path.relpath(jf, src_dir))[0]
        for jf in java_files
    }
    removed = 0
    for r, _, fs in os.walk(bin_dir):
        for fname in fs:
            if not fname.endswith(".class"):
                continue
            cf = os.path.join(r, fname)
            rel_stem = os.path.splitext(os.path.relpath(cf, bin_dir))[0]
            top_stem = rel_stem.split("$", 1)[0]
            if top_stem not in valid_stems:
                try:
                    os.remove(cf)
                    removed += 1
                except OSError:
                    pass
    return removed


def run_stage1(ctx):
    ctx.print_stage_header(1, 5, "Prepare Environment & Extension Dex")

    d8_bin = _resolve_tool(ctx, "d8")
    ctx.log("INFO", f"构建工具就绪: d8 -> {Colors.CYAN}{d8_bin}{Colors.RESET}")

    # 增量对齐 SubID 字典
    try:
        sync_subid_incremental(ctx)
    except Exception as e:
        ctx.log("WARN", f"增量同步 SubID 异常: {e}")

    # 1. 编译 DexPatcher.java
    engine_src = os.path.join(ctx.root_dir, "DexPatcher.java")
    ctx.engine_bin = os.path.join(ctx.work_dir, "patcher_bin")
    engine_class = os.path.join(ctx.engine_bin, "com/tencent/qqnt/patcher/DexPatcher.class")

    if not (os.path.exists(engine_class) and os.path.getmtime(engine_class) >= os.path.getmtime(engine_src)):
        _compile_java_tree(
            ctx,
            [engine_src],
            ctx.engine_bin,
            [ctx.dexlib2_jar, ctx.smali_jar, ctx.baksmali_jar],
        )
        ctx.log("OK", "编译字节码重构引擎 (DexPatcher.java)")

    # 1.5 编译 compile_stubs（仅编译期 classpath 桩类，绝不打包进 patch_classes.dex）
    stub_rebuilt = False
    ctx.compile_stubs_bin = os.path.join(ctx.work_dir, "compile_stubs_bin")
    os.makedirs(ctx.compile_stubs_bin, exist_ok=True)
    stub_files = (
        [os.path.join(r, f) for r, _, fs in os.walk(ctx.compile_stubs_dir) for f in fs if f.endswith(".java")]
        if os.path.isdir(ctx.compile_stubs_dir) else []
    )
    removed_stubs = _cleanup_stale_classes(ctx.compile_stubs_dir, ctx.compile_stubs_bin, stub_files) if os.path.isdir(ctx.compile_stubs_dir) else 0
    if stub_files:
        modified_stubs = []
        for sf in stub_files:
            rel = os.path.relpath(sf, ctx.compile_stubs_dir)
            cf = os.path.join(ctx.compile_stubs_bin, os.path.splitext(rel)[0] + ".class")
            if not os.path.exists(cf) or os.path.getmtime(sf) > os.path.getmtime(cf):
                modified_stubs.append(sf)
        if modified_stubs or removed_stubs > 0:
            _compile_java_tree(
                ctx,
                stub_files if removed_stubs > 0 else modified_stubs,
                ctx.compile_stubs_bin,
                [ctx.android_jar, ctx.compile_stubs_bin],
                sourcepath=ctx.compile_stubs_dir,
                argfile_path=os.path.join(ctx.work_dir, "compile_stubs_sources.args"),
            )
            stub_rebuilt = True
            ctx.log("OK", f"增量编译期桩类 ({len(stub_files)} 个，仅参与 javac 不入包)")

    # 2. 增量编译纯 Java 扩展 (src -> classes)
    src_dir = os.path.join(ctx.root_dir, "src")
    bin_dir = os.path.join(ctx.work_dir, "bin")
    dex_out = os.path.join(ctx.work_dir, "dex_out")
    target_patch_dex = os.path.join(dex_out, "patch_classes.dex")
    libs_cached_dex = os.path.join(ctx.work_dir, "libs_cached.dex")

    java_files = [os.path.join(r, f) for r, _, fs in os.walk(src_dir) for f in fs if f.endswith(".java")]
    os.makedirs(bin_dir, exist_ok=True)
    os.makedirs(dex_out, exist_ok=True)

    # 预编译基础依赖 Dex (dx + protobuf)
    dep_mtime = max(
        os.path.getmtime(ctx.dx_jar) if os.path.exists(ctx.dx_jar) else 0,
        os.path.getmtime(ctx.protobuf_jar) if os.path.exists(ctx.protobuf_jar) else 0
    )
    if not os.path.exists(libs_cached_dex) or os.path.getmtime(libs_cached_dex) < dep_mtime:
        ctx.log("INFO", "检测到依赖更新，正在预编译基础类库 (dx + protobuf)...")
        libs_temp_dir = os.path.join(ctx.work_dir, "libs_temp")
        os.makedirs(libs_temp_dir, exist_ok=True)
        ctx.run_cmd([d8_bin, "--min-api", "26", "--output", libs_temp_dir, ctx.dx_jar, ctx.protobuf_jar])
        temp_out = os.path.join(libs_temp_dir, "classes.dex")
        if os.path.exists(temp_out):
            shutil.move(temp_out, libs_cached_dex)
        shutil.rmtree(libs_temp_dir, ignore_errors=True)
        ctx.log("OK", "基础类库预编译完成 (libs_cached.dex)")

    # 清理已删除/重命名源码遗留的旧 .class 文件
    removed_stale = _cleanup_stale_classes(src_dir, bin_dir, java_files)
    if removed_stale > 0:
        ctx.log("INFO", f"已清理 {removed_stale} 个过期 .class 文件")

    # 业务代码增量重编
    latest_stub_mtime = max((os.path.getmtime(f) for f in stub_files), default=0)
    latest_src_mtime = max(max((os.path.getmtime(f) for f in java_files), default=0), latest_stub_mtime)
    if stub_rebuilt or removed_stale > 0 or not os.path.exists(target_patch_dex) or os.path.getmtime(target_patch_dex) < latest_src_mtime:
        if stub_rebuilt:
            modified_java = list(java_files)
        else:
            modified_java = []
            for jf in java_files:
                rel = os.path.relpath(jf, src_dir)
                cf = os.path.join(bin_dir, os.path.splitext(rel)[0] + ".class")
                if not os.path.exists(cf) or os.path.getmtime(jf) > os.path.getmtime(cf):
                    modified_java.append(jf)

        if modified_java:
            _compile_java_tree(
                ctx,
                modified_java,
                bin_dir,
                [ctx.android_jar, ctx.compile_stubs_bin, bin_dir, ctx.dx_jar, ctx.protobuf_jar],
                sourcepath=src_dir,
                argfile_path=os.path.join(ctx.work_dir, "src_sources.args"),
            )

        patch_classes = [os.path.join(r, f) for r, _, fs in os.walk(bin_dir) for f in fs if f.endswith(".class")]
        if patch_classes:
            temp_patch_dir = os.path.join(ctx.work_dir, "patch_temp")
            os.makedirs(temp_patch_dir, exist_ok=True)
            patch_classes_jar = os.path.join(ctx.work_dir, "patch_classes.jar")
            with zipfile.ZipFile(patch_classes_jar, "w", compression=zipfile.ZIP_STORED) as zf:
                for cf in sorted(patch_classes):
                    zf.write(cf, os.path.relpath(cf, bin_dir).replace(os.sep, "/"))
            ctx.run_cmd([d8_bin, "--min-api", "26", "--output", temp_patch_dir, patch_classes_jar])
            t_out = os.path.join(temp_patch_dir, "classes.dex")
            if os.path.exists(t_out):
                shutil.move(t_out, target_patch_dex)
            shutil.rmtree(temp_patch_dir, ignore_errors=True)
            if os.path.exists(patch_classes_jar):
                os.remove(patch_classes_jar)
            ctx.log("OK", f"增量编译扩展业务类: {len(modified_java)} 个源码变更")

    ctx.libs_dex_path = libs_cached_dex if os.path.exists(libs_cached_dex) else None
    ctx.patch_dex_path = target_patch_dex if os.path.exists(target_patch_dex) else None

    # 3. 编译 bsh 资产 Dex
    bsh_dex_dir = os.path.join(ctx.work_dir, "bsh_dex")
    target_bsh_dex = os.path.join(bsh_dex_dir, "classes.dex")
    final_bsh_dex = os.path.join(ctx.work_dir, "bsh.dex")
    bsh_dep_mtime = max(os.path.getmtime(ctx.bsh_jar), dep_mtime)

    if not (os.path.exists(final_bsh_dex) and os.path.getmtime(final_bsh_dex) >= bsh_dep_mtime):
        os.makedirs(bsh_dex_dir, exist_ok=True)
        ctx.run_cmd([d8_bin, "--min-api", "26", "--output", bsh_dex_dir, ctx.bsh_jar, ctx.dx_jar, ctx.protobuf_jar])
        if os.path.exists(target_bsh_dex):
            shutil.copyfile(target_bsh_dex, final_bsh_dex)
        ctx.log("OK", "编译 BeanShell 独立运行时 (bsh.dex)")

    ctx.bsh_standalone_dex = final_bsh_dex if os.path.exists(final_bsh_dex) else None

    # 4. 打包预设插件
    valid_files = [os.path.join(r, f) for r, _, fs in os.walk(ctx.preset_plugins_dir) for f in fs if f not in (".gitkeep", "README.md")]
    if valid_files:
        p_zip = os.path.join(ctx.work_dir, "preset_plugins.zip")
        latest_p_mtime = max(os.path.getmtime(f) for f in valid_files)
        if not (os.path.exists(p_zip) and os.path.getmtime(p_zip) >= latest_p_mtime):
            with zipfile.ZipFile(p_zip, 'w', compression=zipfile.ZIP_DEFLATED) as zf:
                for fp in valid_files:
                    zf.write(fp, os.path.relpath(fp, ctx.preset_plugins_dir))
            ctx.log("OK", f"打包预设动态脚本: {len(valid_files)} 项资源")
        ctx.preset_plugins_zip = p_zip

    # 5. 编译 NeoPacker.java
    packer_src = os.path.join(ctx.tools_dir, "NeoPacker.java")
    packer_class = os.path.join(ctx.engine_bin, "com/tencent/qqnt/patcher/NeoPacker.class")
    neoapk_jar = os.path.join(ctx.tools_dir, "neoapk.jar")

    if os.path.isfile(packer_src) and not (os.path.exists(packer_class) and os.path.getmtime(packer_class) >= os.path.getmtime(packer_src)):
        _compile_java_tree(ctx, [packer_src], ctx.engine_bin, [neoapk_jar])
        ctx.log("OK", "编译 NeoPacker 流式装配引擎")

    # 6. 编译 IconManifestPatcher.java
    icon_patcher_src = os.path.join(ctx.tools_dir, "IconManifestPatcher.java")
    icon_patcher_class = os.path.join(ctx.engine_bin, "com/tencent/qqnt/patcher/IconManifestPatcher.class")

    if os.path.isfile(icon_patcher_src) and os.path.isfile(ctx.arsclib_jar):
        if not (os.path.exists(icon_patcher_class) and os.path.getmtime(icon_patcher_class) >= os.path.getmtime(icon_patcher_src)):
            _compile_java_tree(ctx, [icon_patcher_src], ctx.engine_bin, [ctx.arsclib_jar])
            ctx.log("OK", "编译 IconManifestPatcher 图标/Manifest 修补引擎")