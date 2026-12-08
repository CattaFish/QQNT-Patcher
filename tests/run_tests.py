#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Offline JVM regression test runner for QQNT-Patcher."""

import argparse
import os
import shutil
import subprocess
import sys
import time

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TOOLS_DIR = os.path.join(ROOT_DIR, "tools")
COMPILE_STUBS_DIR = os.path.join(ROOT_DIR, "compile_stubs")
SRC_DIR = os.path.join(ROOT_DIR, "src")
TESTS_DIR = os.path.join(ROOT_DIR, "tests")
HARNESS_DIR = os.path.join(TESTS_DIR, "harness")

TEST_SUITES = [
    "com.tencent.qqnt.patch.modules.chat.C2cAntiRevokeOrderTest",
    "com.tencent.qqnt.patch.modules.chat.BackgroundRecallSyncTest",
    "com.tencent.qqnt.patch.modules.chat.ModifyPicSummaryTest",
    "com.tencent.qqnt.patch.modules.chat.EmotionSaveModuleTest",
]


def collect_java_files(base_dir, skip_prefix=None):
    out = []
    if not os.path.isdir(base_dir):
        return out
    for r, _, files in os.walk(base_dir):
        if skip_prefix and os.path.abspath(r).startswith(os.path.abspath(skip_prefix)):
            continue
        for fname in sorted(files):
            if fname.endswith(".java"):
                out.append(os.path.join(r, fname))
    return sorted(out)


def write_argfile(path, files):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        for fp in files:
            escaped = fp.replace("\\", "/").replace('"', '\\"')
            f.write(f'"{escaped}"\n')
    return path


def compile_layer(name, files, out_dir, cp_entries, work_dir, sourcepath=None):
    if not files:
        os.makedirs(out_dir, exist_ok=True)
        return
    os.makedirs(out_dir, exist_ok=True)
    argfile = write_argfile(os.path.join(work_dir, f"{name}.args"), files)
    cmd = ["javac", "-encoding", "UTF-8", "-cp", os.pathsep.join(cp_entries)]
    if sourcepath:
        cmd.extend(["-sourcepath", sourcepath])
    cmd.extend(["-d", out_dir, f"@{argfile}"])
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if res.returncode != 0:
        sys.stderr.write(f"[FAIL] javac {name} failed:\n")
        sys.stderr.write(res.stderr.decode("utf-8", errors="replace"))
        sys.stderr.write(res.stdout.decode("utf-8", errors="replace"))
        raise SystemExit(res.returncode)


def run_suite(main_class, cp_entries):
    t0 = time.time()
    cmd = ["java", "-cp", os.pathsep.join(cp_entries), main_class]
    try:
        res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)
    except subprocess.TimeoutExpired as exc:
        print(f"[FAIL] {main_class} timed out after 30s")
        if exc.stdout:
            print(exc.stdout.decode("utf-8", errors="replace").strip())
        if exc.stderr:
            print(exc.stderr.decode("utf-8", errors="replace").strip(), file=sys.stderr)
        return False
    out = res.stdout.decode("utf-8", errors="replace").strip()
    err = res.stderr.decode("utf-8", errors="replace").strip()
    elapsed = time.time() - t0
    if res.returncode != 0:
        print(f"[FAIL] {main_class} ({elapsed:.2f}s)")
        if out:
            print(out)
        if err:
            print(err, file=sys.stderr)
        return False
    print(f"[PASS] {main_class} ({elapsed:.2f}s)")
    if out:
        for line in out.splitlines():
            print(f"       {line}")
    return True


def main():
    parser = argparse.ArgumentParser(description="Compile and run offline QQNT-Patcher regression tests")
    parser.add_argument("--clean", action="store_true", help="Clean compiled test cache before compiling")
    parser.add_argument("--suite", action="append", default=[], help="Specific test class name(s) to run")
    args = parser.parse_args()

    android_jar = os.path.join(TOOLS_DIR, "android.jar")
    dx_jar = os.path.join(TOOLS_DIR, "dx.jar")
    protobuf_jar = os.path.join(TOOLS_DIR, "protobuf.jar")
    for req in (android_jar, dx_jar, protobuf_jar):
        if not os.path.isfile(req):
            raise SystemExit(
                f"[FAIL] Missing required JAR dependency: {req}\n"
                "       Download dependencies per README.md into tools/ first."
            )

    work_dir = os.path.join(ROOT_DIR, "build_cache", "tests_run")
    if args.clean and os.path.exists(work_dir):
        shutil.rmtree(work_dir, ignore_errors=True)
    os.makedirs(work_dir, exist_ok=True)

    stubs_bin = os.path.join(work_dir, "compile_stubs_bin")
    app_bin = os.path.join(work_dir, "app_bin")
    harness_bin = os.path.join(work_dir, "harness_bin")
    tests_bin = os.path.join(work_dir, "tests_bin")

    stub_files = collect_java_files(COMPILE_STUBS_DIR)
    src_files = collect_java_files(SRC_DIR)
    harness_files = collect_java_files(HARNESS_DIR)
    test_files = collect_java_files(TESTS_DIR, skip_prefix=HARNESS_DIR)

    def needs_rebuild(files, stamp_file, extra_deps=()):
        if args.clean or not os.path.isfile(stamp_file):
            return True
        stamp_m = os.path.getmtime(stamp_file)
        latest = max([os.path.getmtime(f) for f in files] + list(extra_deps), default=0)
        return latest > stamp_m

    def mark_stamp(stamp_file):
        with open(stamp_file, "w", encoding="utf-8") as f:
            f.write(str(time.time()))

    t_compile = time.time()
    stubs_stamp = os.path.join(work_dir, "stubs.stamp")
    app_stamp = os.path.join(work_dir, "app.stamp")
    harness_stamp = os.path.join(work_dir, "harness.stamp")
    tests_stamp = os.path.join(work_dir, "tests.stamp")

    stubs_changed = needs_rebuild(stub_files, stubs_stamp)
    if stubs_changed:
        shutil.rmtree(stubs_bin, ignore_errors=True)
        compile_layer("compile_stubs", stub_files, stubs_bin, [android_jar], work_dir)
        mark_stamp(stubs_stamp)

    app_changed = stubs_changed or needs_rebuild(src_files, app_stamp)
    if app_changed:
        shutil.rmtree(app_bin, ignore_errors=True)
        compile_layer(
            "src",
            src_files,
            app_bin,
            [android_jar, stubs_bin, dx_jar, protobuf_jar],
            work_dir,
            sourcepath=SRC_DIR,
        )
        mark_stamp(app_stamp)

    harness_changed = app_changed or needs_rebuild(harness_files, harness_stamp)
    if harness_changed:
        shutil.rmtree(harness_bin, ignore_errors=True)
        compile_layer(
            "harness",
            harness_files,
            harness_bin,
            [stubs_bin, app_bin, android_jar],
            work_dir,
        )
        mark_stamp(harness_stamp)

    tests_changed = harness_changed or needs_rebuild(test_files, tests_stamp)
    if tests_changed:
        shutil.rmtree(tests_bin, ignore_errors=True)
        compile_layer(
            "tests",
            test_files,
            tests_bin,
            [harness_bin, tests_bin, app_bin, stubs_bin, android_jar, dx_jar, protobuf_jar],
            work_dir,
        )
        mark_stamp(tests_stamp)

    if any((stubs_changed, app_changed, harness_changed, tests_changed)):
        print(
            f"[BUILD] Compiled test workspace ({len(stub_files)} stubs, {len(src_files)} src, "
            f"{len(harness_files)} harness, {len(test_files)} test files) in {time.time() - t_compile:.2f}s"
        )
    else:
        print(f"[BUILD] Cached test workspace ready ({time.time() - t_compile:.2f}s)")

    runtime_cp = [harness_bin, tests_bin, app_bin, stubs_bin, android_jar, dx_jar, protobuf_jar]
    suites = args.suite if args.suite else TEST_SUITES

    all_ok = True
    for cls_name in suites:
        if not run_suite(cls_name, runtime_cp):
            all_ok = False

    if not all_ok:
        raise SystemExit(1)
    print(f"[OK]   All {len(suites)} offline regression test suite(s) passed.")


if __name__ == "__main__":
    main()
