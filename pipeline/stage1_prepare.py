# -*- coding: utf-8 -*-
import os
import sys
import shutil
import struct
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


def _read_class_source_file(class_path):
    """读取 .class 文件的 SourceFile 属性，用于识别同文件内声明的非 public 顶层类"""
    try:
        with open(class_path, "rb") as f:
            data = f.read()
        if len(data) < 10 or data[:4] != b"\xCA\xFE\xBA\xBE":
            return None
        pos = 8  # magic (4) + minor (2) + major (2)
        cp_count = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        utf8_pool = {}
        i = 1
        while i < cp_count:
            tag = data[pos]
            pos += 1
            if tag == 1:  # CONSTANT_Utf8
                ln = struct.unpack_from(">H", data, pos)[0]
                pos += 2
                utf8_pool[i] = data[pos:pos + ln].decode("utf-8", errors="ignore")
                pos += ln
            elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
                pos += 4
            elif tag in (5, 6):
                pos += 8
                i += 1
            elif tag in (7, 8, 16, 19, 20):
                pos += 2
            elif tag == 15:
                pos += 3
            else:
                return None
            i += 1

        # access_flags (2) + this_class (2) + super_class (2)
        pos += 6
        if_count = struct.unpack_from(">H", data, pos)[0]
        pos += 2 + if_count * 2

        fields_count = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        for _ in range(fields_count):
            pos += 6
            attr_count = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            for _ in range(attr_count):
                attr_len = struct.unpack_from(">I", data, pos + 2)[0]
                pos += 6 + attr_len

        methods_count = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        for _ in range(methods_count):
            pos += 6
            attr_count = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            for _ in range(attr_count):
                attr_len = struct.unpack_from(">I", data, pos + 2)[0]
                pos += 6 + attr_len

        attrs_count = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        for _ in range(attrs_count):
            name_idx, attr_len = struct.unpack_from(">HI", data, pos)
            pos += 6
            if utf8_pool.get(name_idx) == "SourceFile" and attr_len == 2:
                src_idx = struct.unpack_from(">H", data, pos)[0]
                return utf8_pool.get(src_idx)
            pos += attr_len
    except Exception:
        return None
    return None


def _cleanup_stale_classes(src_dir, bin_dir, java_files):
    """清理已被删除或重命名的源码残留的旧 .class 文件（保留同文件内多顶层类）"""
    valid_stems = set()
    valid_dir_sources = {}
    for jf in java_files:
        rel = os.path.relpath(jf, src_dir)
        valid_stems.add(os.path.splitext(rel)[0])
        rel_dir, fname = os.path.split(rel)
        valid_dir_sources.setdefault(rel_dir, set()).add(fname)

    removed = 0
    for r, _, fs in os.walk(bin_dir):
        for fname in fs:
            if not fname.endswith(".class"):
                continue
            cf = os.path.join(r, fname)
            rel = os.path.relpath(cf, bin_dir)
            rel_dir = os.path.dirname(rel)
            rel_stem = os.path.splitext(rel)[0]
            top_stem = rel_stem.split("$", 1)[0]
            if top_stem in valid_stems:
                continue
            src_name = _read_class_source_file(cf)
            if src_name and src_name in valid_dir_sources.get(rel_dir, ()):
                continue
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

    # 一次性自愈标记：强制旧缓存全量重编一次，恢复此前被误删的同文件非 public 顶层类
    bin_schema_stamp = os.path.join(bin_dir, ".bin_schema_v2")
    force_full_src_rebuild = not os.path.exists(bin_schema_stamp)

    # 业务代码增量重编
    latest_stub_mtime = max((os.path.getmtime(f) for f in stub_files), default=0)
    latest_src_mtime = max(max((os.path.getmtime(f) for f in java_files), default=0), latest_stub_mtime)
    if force_full_src_rebuild or stub_rebuilt or removed_stale > 0 or not os.path.exists(target_patch_dex) or os.path.getmtime(target_patch_dex) < latest_src_mtime:
        if force_full_src_rebuild or stub_rebuilt:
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
            if force_full_src_rebuild:
                with open(bin_schema_stamp, "w", encoding="utf-8") as sf:
                    sf.write("v2\n")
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