# -*- coding: utf-8 -*-
"""群文件下载次数动态规则引擎"""

import struct
from .parser import FastDexParser

RULE_ID = "group_file"
RULE_NAME = "群文件下载次数"
RULE_DESC = "群文件显示下载次数"
RULE_ALIASES = ["group_file", "群文件", "下载次数"]
RULE_ENABLED = True

COLLECTIONS_KT_CLS = "Lkotlin/collections/CollectionsKt;"


def _parse_proto(proto_desc: str):
    if not proto_desc or not proto_desc.startswith("("):
        return [], ""
    end = proto_desc.find(")")
    if end == -1:
        return [], ""
    params_str = proto_desc[1:end]
    ret_str = proto_desc[end + 1 :]
    params = []
    i = 0
    n = len(params_str)
    while i < n:
        start = i
        while i < n and params_str[i] == "[":
            i += 1
        if i < n and params_str[i] == "L":
            semi = params_str.find(";", i)
            if semi == -1:
                return [], ""
            i = semi + 1
        elif i < n:
            i += 1
        params.append(params_str[start:i])
    return params, ret_str


def _is_ref_type(type_desc: str) -> bool:
    return bool(type_desc) and type_desc[0] in ("L", "[")


def _prepare_string_match(p, target_string):
    s_id = p.find_string_id(target_string)
    if s_id == -1:
        return -1, None, None
    s_16 = struct.pack("<H", s_id) if s_id <= 65535 else None
    s_32 = struct.pack("<I", s_id)
    return s_id, s_16, s_32


def _code_references_string_id(p, code_off, s_id, s_16, s_32) -> bool:
    if s_id == -1 or code_off == 0 or code_off + 16 >= len(p.data):
        return False
    insns_size = struct.unpack_from("<I", p.data, code_off + 12)[0]
    end_off = code_off + 16 + insns_size * 2
    if end_off > len(p.data):
        return False
    insns = p.data[code_off + 16 : end_off]

    if b"\x1a" not in insns and b"\x1b" not in insns:
        return False
    if (s_16 and s_16 not in insns) and (s_32 not in insns):
        return False

    k = 0
    len_insns = len(insns)
    while k < len_insns - 1:
        op = insns[k]
        if op == 0x1A and k + 4 <= len_insns:
            if s_16 and insns[k + 2 : k + 4] == s_16:
                return True
            k += 4
            continue
        elif op == 0x1B and k + 6 <= len_insns:
            if insns[k + 2 : k + 6] == s_32:
                return True
            k += 6
            continue
        k += 2
    return False


def _find_method_strictly_referencing_string(p, class_idx, target_string):
    s_id, s_16, s_32 = _prepare_string_match(p, target_string)
    if s_id == -1:
        return None

    methods = p.get_class_methods(class_idx)
    for m_name, proto_desc, _, code_off, access_flags in methods:
        if not _code_references_string_id(p, code_off, s_id, s_16, s_32):
            continue
        if access_flags & 0x0008:
            continue
        params, _ = _parse_proto(proto_desc)
        # 非静态方法: p0=this, params[0] 占 1 个槽位时 params[1] 才准确落在 p2
        if len(params) < 2 or params[0] in ("J", "D") or not _is_ref_type(params[1]):
            continue
        return f"{m_name}{proto_desc}"
    return None


def _find_methods_calling_named_method(
    p,
    class_idx,
    target_method_name,
    target_owner_class=None,
    range_only=False,
):
    s_id = p.find_string_id(target_method_name)
    if s_id == -1:
        return []

    owner_type_id = -1
    if target_owner_class:
        owner_type_id = p.find_type_id(target_owner_class)
        if owner_type_id == -1:
            return []

    target_m_indices = set()
    for m_idx in range(p.method_ids_size):
        m_off = p.method_ids_off + m_idx * 8
        if owner_type_id != -1:
            c_idx = struct.unpack_from("<H", p.data, m_off)[0]
            if c_idx != owner_type_id:
                continue
        name_idx = struct.unpack_from("<I", p.data, m_off + 4)[0]
        if name_idx == s_id:
            target_m_indices.add(m_idx)

    if not target_m_indices:
        return []
    patterns_16 = [struct.pack("<H", idx) for idx in target_m_indices]
    target_ops = (0x77,) if range_only else (0x71, 0x77)

    matched = []
    for m_name, proto_desc, _, code_off, access_flags in p.get_class_methods(class_idx):
        if code_off == 0 or code_off + 16 >= len(p.data):
            continue
        insns_size = struct.unpack_from("<I", p.data, code_off + 12)[0]
        end_off = code_off + 16 + insns_size * 2
        if end_off > len(p.data):
            continue
        insns = p.data[code_off + 16 : end_off]

        if range_only:
            if b"\x77" not in insns:
                continue
        elif b"\x71" not in insns and b"\x77" not in insns:
            continue
        if not any(pat in insns for pat in patterns_16):
            continue

        k = 0
        len_insns = len(insns)
        while k + 6 <= len_insns:
            op = insns[k]
            if op in target_ops:
                m_ref = struct.unpack_from("<H", insns, k + 2)[0]
                if m_ref in target_m_indices:
                    matched.append((m_name, proto_desc, code_off, access_flags))
                    break
            k += 2
    return matched


def _select_status_span_method(p, calling_methods):
    dl_match = _prepare_string_match(p, "已下载")
    ndl_match = _prepare_string_match(p, "未下载")

    best_score = 0
    best_candidate = None
    for m_name, proto_desc, code_off, access_flags in calling_methods:
        if access_flags & 0x0008:
            continue
        params, ret_desc = _parse_proto(proto_desc)
        # 必须为实例方法，p1 为文件项引用，且返回引用类型（排除返回 Z 的辅助方法）
        if len(params) < 1 or not _is_ref_type(params[0]) or not _is_ref_type(ret_desc):
            continue
        has_dl = _code_references_string_id(p, code_off, *dl_match)
        has_ndl = _code_references_string_id(p, code_off, *ndl_match)
        score = int(has_dl) + int(has_ndl)
        if score > best_score:
            best_score = score
            best_candidate = (m_name, proto_desc, code_off, access_flags)
            if score == 2:
                break
    return best_candidate


def build_group_file_rules(dex_data_dict):
    rules_list = []
    repo_cls = "Lgroup_file/group_file_common/repo/GroupFileListRepo;"
    slot_cls = "Lgroup_file/group_file_common/abstraction/slot/GroupFileCellSlotProvider;"
    old_f_cls = "Lqqfile_common/components/f;"

    for _, dex_bytes in dex_data_dict.items():
        if b"GroupFileListRepo" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(repo_cls)
            if c_idx != -1:
                m1 = _find_method_strictly_referencing_string(p, c_idx, "[syncExtraInfo]: start")
                m2 = _find_method_strictly_referencing_string(p, c_idx, "[syncExtraInfoV2]: start")
                for m in [m1, m2]:
                    if m:
                        rules_list.append({
                            "name": f"群文件回包拦截 (GroupFileListRepo->{m.split('(')[0]})",
                            "target_class": repo_cls,
                            "target_method": m,
                            "type": "INSERT_BEFORE",
                            "smali": """
    invoke-static/range {p2 .. p2}, Lcom/tencent/qqnt/patch/PatchBridge;->handleGroupFileListResponse(Ljava/lang/Object;)V
""",
                        })
                break

    for _, dex_bytes in dex_data_dict.items():
        if b"GroupFileCellSlotProvider" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(slot_cls)
            if c_idx != -1:
                calling_methods = _find_methods_calling_named_method(
                    p,
                    c_idx,
                    "joinToString$default",
                    target_owner_class=COLLECTIONS_KT_CLS,
                    range_only=True,
                )
                target = _select_status_span_method(p, calling_methods)
                if target:
                    m_name, proto_desc, _, _ = target
                    target_full_method = f"{m_name}{proto_desc}"
                    rules_list.append({
                        "name": f"群文件项上下文暂存 (GroupFileCellSlotProvider->{m_name})",
                        "target_class": slot_cls,
                        "target_method": target_full_method,
                        "type": "INSERT_BEFORE",
                        "smali": """
    invoke-static/range {p1 .. p1}, Lcom/tencent/qqnt/patch/PatchBridge;->setCurrentFileItem(Ljava/lang/Object;)V
""",
                    })
                    rules_list.append({
                        "name": f"群文件状态文字追加 (GroupFileCellSlotProvider->{m_name})",
                        "target_class": slot_cls,
                        "target_method": target_full_method,
                        "type": "REGEX_REPLACE",
                        "regex": r"(invoke-static/range\s+\{[^}]+\},\s+Lkotlin/collections/CollectionsKt;->joinToString\$default\([^)]+\)Ljava/lang/String;\s+move-result-object\s+([vp]\d+))",
                        "smali": r"""\1
    invoke-static/range {\2 .. \2}, Lcom/tencent/qqnt/patch/PatchBridge;->appendDownloadCountToStatusText(Ljava/lang/String;)Ljava/lang/String;
    move-result-object \2""",
                    })
                break

    for _, dex_bytes in dex_data_dict.items():
        if b"qqfile_common/components/f" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(old_f_cls)
            if c_idx != -1:
                calling_methods = _find_methods_calling_named_method(
                    p,
                    c_idx,
                    "joinToString$default",
                    target_owner_class=COLLECTIONS_KT_CLS,
                    range_only=True,
                )
                for m_name, proto_desc, _, _ in calling_methods:
                    rules_list.append({
                        "name": f"群文件状态文字追加 (components.f->{m_name})",
                        "target_class": old_f_cls,
                        "target_method": f"{m_name}{proto_desc}",
                        "type": "REGEX_REPLACE",
                        "regex": r"(invoke-static/range\s+\{[^}]+\},\s+Lkotlin/collections/CollectionsKt;->joinToString\$default\([^)]+\)Ljava/lang/String;\s+move-result-object\s+([vp]\d+))",
                        "smali": r"""\1
    move-object/16 v8, p0
    invoke-static {\2, v8}, Lcom/tencent/qqnt/patch/PatchBridge;->appendDownloadCountToStatusText(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/String;
    move-result-object \2""",
                    })
                    break
                break

    return rules_list


def resolve_rules(dex_data_dict, meta=None):
    return build_group_file_rules(dex_data_dict)