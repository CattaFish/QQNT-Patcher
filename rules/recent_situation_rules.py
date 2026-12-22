# -*- coding: utf-8 -*-
"""开启联系人页隐藏功能「好友近况」动态规则插件"""

import re
import struct
from .parser import FastDexParser

RULE_ID = "recent_situation"
RULE_NAME = "开启好友近况"
RULE_DESC = "开启联系人页面顶部的隐藏功能「好友近况」入口"
RULE_ALIASES = ["recent_situation", "friend_updates", "好友近况", "近况", "好友动态"]
RULE_ENABLED = True


def _has_field(p, owner_cls, field_name, field_type):
    owner_tid = p.find_type_id(owner_cls)
    type_tid = p.find_type_id(field_type)
    name_sid = p.find_string_id(field_name)
    if owner_tid == -1 or type_tid == -1 or name_sid == -1:
        return False
    field_ids_size, field_ids_off = struct.unpack_from("<II", p.data, 0x50)
    for f_idx in range(field_ids_size):
        f_off = field_ids_off + f_idx * 8
        if f_off + 8 > len(p.data):
            break
        c_idx, t_idx, n_idx = struct.unpack_from("<HHI", p.data, f_off)
        if c_idx == owner_tid and t_idx == type_tid and n_idx == name_sid:
            return True
    return False


def _has_method(p, class_idx, target_name, target_proto, require_instance=True):
    for m_name, proto_desc, _, _, access_flags in p.get_class_methods(class_idx):
        if m_name == target_name and proto_desc == target_proto:
            if require_instance and (access_flags & 0x8):
                return False
            return True
    return False


def _find_group_field_in_method(p, owner_cls, group_cls, code_off):
    if code_off == 0 or code_off + 16 >= len(p.data):
        return None
    owner_tid = p.find_type_id(owner_cls)
    group_tid = p.find_type_id(group_cls)
    if owner_tid == -1 or group_tid == -1:
        return None
    field_ids_size, field_ids_off = struct.unpack_from("<II", p.data, 0x50)
    insns_size = struct.unpack_from("<I", p.data, code_off + 12)[0]
    end_off = code_off + 16 + insns_size * 2
    if end_off > len(p.data):
        return None
    insns = p.data[code_off + 16 : end_off]
    k = 0
    len_insns = len(insns)
    while k + 4 <= len_insns:
        if insns[k] == 0x62:  # sget-object vAA, field@BBBB
            f_idx = struct.unpack_from("<H", insns, k + 2)[0]
            if f_idx < field_ids_size:
                f_off = field_ids_off + f_idx * 8
                if f_off + 8 <= len(p.data):
                    c_idx, t_idx, name_idx = struct.unpack_from("<HHI", p.data, f_off)
                    if c_idx == owner_tid and t_idx == group_tid:
                        return p.get_string(name_idx)
            k += 4
            continue
        k += 2
    return None


def _inspect_legacy_abtest_class(parser, cls_name, c_idx):
    t_info = parser.find_method_info_referencing_string(c_idx, "isExperiment, isHitUnited=")
    if not t_info or not t_info[1].endswith(")Z"):
        return None
    t_name, t_proto, _, t_flags = t_info
    t_method = f"{t_name}{t_proto}"
    t_is_static = bool(t_flags & 0x8)

    p_method = parser.find_method_referencing_string(
        c_idx, "106425", required_proto="(Lkotlin/jvm/functions/Function2;)V"
    )
    if not p_method:
        for m_name, proto_desc, _, _, access_flags in parser.get_class_methods(c_idx):
            if proto_desc == "(Lkotlin/jvm/functions/Function2;)V" and (access_flags & 0x8) == 0:
                p_method = f"{m_name}{proto_desc}"
                break

    u_method = None
    for m_name, proto_desc, is_virt, _, access_flags in parser.get_class_methods(c_idx):
        if is_virt and (access_flags & 0x9) == 0x1 and proto_desc == "()Z":
            u_method = f"{m_name}{proto_desc}"
            break

    return {
        "mode": "legacy",
        "cls": cls_name,
        "t_method": t_method,
        "t_is_static": t_is_static,
        "p_method": p_method,
        "u_method": u_method,
    }


def _inspect_group_abtest_class(parser, cls_name, c_idx):
    # 9.5.0+ 通过 Group 枚举收口，必须包含 exp_recent_version_0_5 实验标识
    if not parser.find_method_info_referencing_string(c_idx, "exp_recent_version_0_5"):
        return None

    direct_match = None
    virt_match = None
    for m_name, proto_desc, is_virt, code_off, access_flags in parser.get_class_methods(c_idx):
        if access_flags & 0x8:
            continue
        if not (proto_desc.startswith("()L") and proto_desc.endswith(";")):
            continue
        group_cls = proto_desc[2:]
        g_idx = parser.find_class_index(group_cls)
        if g_idx == -1:
            continue
        if not _has_field(parser, group_cls, "B", group_cls):
            continue
        if not _has_method(parser, g_idx, "shouldShowEntry", "()Z", require_instance=True):
            continue
        group_field = _find_group_field_in_method(parser, cls_name, group_cls, code_off)
        if not group_field:
            continue
        candidate = {
            "mode": "group",
            "cls": cls_name,
            "p_method": f"{m_name}{proto_desc}",
            "group_cls": group_cls,
            "group_field": group_field,
        }
        if not is_virt:
            direct_match = candidate
            break
        if virt_match is None:
            virt_match = candidate

    return direct_match or virt_match


def _locate_abtest_helper(dex_data_dict):
    default_cls = "Lcom/tencent/relation/common/recent_situation/abtest/RecentSituationABTestHelper;"

    # 1. 优先按默认类名嗅探 (同时兼容旧版与 9.5.0+ Group 版，避免全量扫 DEX)
    for _, dex_bytes in dex_data_dict.items():
        if b"RecentSituationABTestHelper" not in dex_bytes:
            continue
        if b"isExperiment, isHitUnited=" not in dex_bytes and b"exp_recent_version_0_5" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        c_idx = p.find_class_index(default_cls)
        if c_idx == -1:
            continue
        info = _inspect_legacy_abtest_class(p, default_cls, c_idx)
        if info:
            return info
        info = _inspect_group_abtest_class(p, default_cls, c_idx)
        if info:
            return info

    # 2. 回退全 DEX 嗅探旧版锚点
    for _, dex_bytes in dex_data_dict.items():
        if b"isExperiment, isHitUnited=" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, c_idx in p.find_classes_referencing_string_strictly(
            "isExperiment, isHitUnited=", exclude=()
        ):
            if "$" in cls_name:
                continue
            info = _inspect_legacy_abtest_class(p, cls_name, c_idx)
            if info:
                return info

    # 3. 回退全 DEX 嗅探 9.5.0+ 锚点
    for _, dex_bytes in dex_data_dict.items():
        if b"exp_recent_version_0_5" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, c_idx in p.find_classes_referencing_string_strictly(
            "exp_recent_version_0_5", exclude=()
        ):
            if "$" in cls_name:
                continue
            info = _inspect_group_abtest_class(p, cls_name, c_idx)
            if info:
                return info

    return None


def _locate_entry_controller(dex_data_dict):
    default_cls = "Lcom/tencent/relation/common/recent_situation/RecentSituationEntryController;"

    def _find_resume_method(parser, c_idx):
        fallback = None
        for m_name, proto_desc, is_virt, _, _ in parser.get_class_methods(c_idx):
            if is_virt and proto_desc == "(Z)V":
                sig = f"{m_name}{proto_desc}"
                if m_name == "onResume":
                    return sig
                if fallback is None:
                    fallback = sig
        return fallback

    def _inspect_ctrl(parser, cls_name, c_idx):
        b_info = parser.find_method_info_referencing_string(c_idx, "updateEntryControl from=")
        if not b_info or not b_info[1].endswith(")V"):
            return None
        b_name, b_proto, _, b_flags = b_info
        return cls_name, f"{b_name}{b_proto}", bool(b_flags & 0x8), _find_resume_method(parser, c_idx)

    for _, dex_bytes in dex_data_dict.items():
        if b"RecentSituationEntryController" in dex_bytes and b"updateEntryControl from=" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(default_cls)
            if c_idx != -1:
                res = _inspect_ctrl(p, default_cls, c_idx)
                if res:
                    return res

    for _, dex_bytes in dex_data_dict.items():
        if b"updateEntryControl from=" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            for cls_name, c_idx in p.find_classes_referencing_string_strictly(
                "updateEntryControl from=", exclude=()
            ):
                if "$" in cls_name:
                    continue
                res = _inspect_ctrl(p, cls_name, c_idx)
                if res:
                    return res

    return None, None, False, None


def _locate_has_shown_getter(dex_data_dict):
    default_cls = "Lcom/tencent/relation/common/utils/f;"

    for _, dex_bytes in dex_data_dict.items():
        if b"has_show_recent_situation" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(default_cls)
            if c_idx != -1:
                m_sig = p.find_method_referencing_string(
                    c_idx, "has_show_recent_situation", required_proto="()Z"
                )
                if m_sig:
                    return default_cls, m_sig.split("(")[0]

    for _, dex_bytes in dex_data_dict.items():
        if b"has_show_recent_situation" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            for cls_name, c_idx in p.find_classes_referencing_string_strictly(
                "has_show_recent_situation", exclude=()
            ):
                if "$" in cls_name:
                    continue
                m_sig = p.find_method_referencing_string(
                    c_idx, "has_show_recent_situation", required_proto="()Z"
                )
                if m_sig:
                    return cls_name, m_sig.split("(")[0]

    return None, None


def _extract_rsp_class(b_method, ctrl_cls):
    if not b_method or "(" not in b_method:
        return None
    proto = b_method[b_method.index("(") :]
    prefix = f"({ctrl_cls}"
    suffix = "Ljava/lang/String;)V"
    if proto.startswith(prefix) and proto.endswith(suffix):
        rsp_cls = proto[len(prefix) : -len(suffix)]
        if rsp_cls.startswith("L") and rsp_cls.endswith(";"):
            return rsp_cls
    return None


def build_recent_situation_rules(dex_data_dict):
    rules = []

    abtest_info = _locate_abtest_helper(dex_data_dict)
    ctrl_cls, b_method, b_is_static, resume_method = _locate_entry_controller(dex_data_dict)
    f_cls, f_m_name = _locate_has_shown_getter(dex_data_dict)

    if abtest_info:
        abtest_cls = abtest_info["cls"]
        if abtest_info["mode"] == "group":
            p_method = abtest_info["p_method"]
            group_cls = abtest_info["group_cls"]
            group_field = abtest_info["group_field"]
            # 统一接管分组收口方法 p()：开启时保留官方 Group.C，其余强制 Group.B；关闭时直通原生逻辑
            rules.append({
                "name": f"好友近况分组判定接管 ({abtest_cls}->{p_method.split('(')[0]})",
                "target_class": abtest_cls,
                "target_method": p_method,
                "type": "INSERT_BEFORE",
                "smali": f"""
    invoke-static {{}}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->isActive()Z
    move-result v0
    if-eqz v0, :cond_pass_rs_group
    sget-object v0, {abtest_cls}->{group_field}:{group_cls}
    if-eqz v0, :cond_force_rs_group_b
    invoke-virtual {{v0}}, {group_cls}->shouldShowEntry()Z
    move-result v1
    if-nez v1, :cond_ret_rs_group
    :cond_force_rs_group_b
    sget-object v0, {group_cls}->B:{group_cls}
    :cond_ret_rs_group
    return-object v0
    :cond_pass_rs_group
""",
            })
        else:
            t_method = abtest_info["t_method"]
            t_is_static = abtest_info["t_is_static"]
            p_method = abtest_info["p_method"]
            u_method = abtest_info["u_method"]

            # 1. 实验与联合配置总判定方法放行
            rules.append({
                "name": f"好友近况实验判定放行 ({abtest_cls}->{t_method.split('(')[0]})",
                "target_class": abtest_cls,
                "target_method": t_method,
                "type": "INSERT_BEFORE",
                "smali": """
    invoke-static {}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->isActive()Z
    move-result v0
    if-eqz v0, :cond_pass_rs_exp
    const/4 v0, 0x1
    return v0
    :cond_pass_rs_exp
""",
            })

            # 2. 异步配置回调捷径 (避免未命中原生 ABTest 时等待 QQMC 异步拉取)
            if p_method:
                rules.append({
                    "name": f"好友近况异步配置回调放行 ({abtest_cls}->{p_method.split('(')[0]})",
                    "target_class": abtest_cls,
                    "target_method": p_method,
                    "type": "INSERT_BEFORE",
                    "smali": """
    invoke-static {}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->isActive()Z
    move-result v0
    if-eqz v0, :cond_pass_rs_preload
    move-object/16 v2, p1
    sget-object v0, Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;
    const/4 v1, 0x0
    invoke-interface {v2, v0, v1}, Lkotlin/jvm/functions/Function2;->invoke(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
    return-void
    :cond_pass_rs_preload
""",
                })

            # 3. 对外实验命中状态读取 (支持开启放行 + 关闭后实时重算原生灰度状态)
            if u_method:
                expected_t_proto = f"({abtest_cls}ZZILjava/lang/Object;)Z"
                if t_is_static and t_method.endswith(expected_t_proto):
                    t_name = t_method.split("(")[0]
                    u_smali = f"""
    invoke-static {{}}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->resolveHitState()I
    move-result v0
    if-lez v0, :cond_check_reset_rs_u
    const/4 v0, 0x1
    return v0
    :cond_check_reset_rs_u
    if-gez v0, :cond_pass_rs_u
    const/4 v1, 0x0
    const/4 v2, 0x0
    const/4 v3, 0x0
    const/4 v4, 0x0
    move-object/16 v0, p0
    invoke-static {{v0, v1, v2, v3, v4}}, {abtest_cls}->{t_name}{expected_t_proto}
    move-result v0
    return v0
    :cond_pass_rs_u
"""
                else:
                    u_smali = """
    invoke-static {}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->isActive()Z
    move-result v0
    if-eqz v0, :cond_pass_rs_u
    const/4 v0, 0x1
    return v0
    :cond_pass_rs_u
"""
                rules.append({
                    "name": f"好友近况实验状态读取接管 ({abtest_cls}->{u_method.split('(')[0]})",
                    "target_class": abtest_cls,
                    "target_method": u_method,
                    "type": "INSERT_BEFORE",
                    "smali": u_smali,
                })

    if ctrl_cls and b_method:
        rsp_cls = _extract_rsp_class(b_method, ctrl_cls)

        # 4. 入口刷新前同步缓存最新回包与已生效开关状态
        if b_is_static and rsp_cls:
            rules.append({
                "name": f"好友近况入口状态同步 ({ctrl_cls}->{b_method.split('(')[0]})",
                "target_class": ctrl_cls,
                "target_method": b_method,
                "type": "INSERT_BEFORE",
                "smali": """
    invoke-static/range {p1 .. p2}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->onBeforeUpdateEntry(Ljava/lang/Object;Ljava/lang/Object;)V
""",
            })

        # 5. 解除联系人顶部入口「从未展示且暂无好友更新时隐藏」限制
        if f_cls and f_m_name:
            rules.append({
                "name": f"好友近况入口展示放行 ({ctrl_cls}->{b_method.split('(')[0]})",
                "target_class": ctrl_cls,
                "target_method": b_method,
                "type": "REGEX_REPLACE",
                "regex": (
                    r"invoke-virtual\s+\{([vp]\d+)\},\s*"
                    + re.escape(f_cls)
                    + r"->"
                    + re.escape(f_m_name)
                    + r"\(\)Z\s+move-result\s+([vp]\d+)"
                ),
                "smali": (
                    "    invoke-virtual {\\1}, " + f_cls + "->" + f_m_name + "()Z\n"
                    "    move-result \\2\n"
                    "    if-nez \\2, :cond_zzz_rs_shown\n"
                    "    invoke-static {}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->isActive()Z\n"
                    "    move-result \\2\n"
                    "    :cond_zzz_rs_shown"
                ),
            })

        # 6. 返回联系人 Tab 时检测开关切换，实现开启/关闭双端免重启即时生效
        if b_is_static and rsp_cls and resume_method and "(" in b_method:
            b_name = b_method.split("(")[0]
            b_proto = b_method[b_method.index("(") :]
            rules.append({
                "name": f"好友近况返回联系人页即时刷新 ({ctrl_cls}->{resume_method.split('(')[0]})",
                "target_class": ctrl_cls,
                "target_method": resume_method,
                "type": "INSERT_BEFORE",
                "smali": f"""
    invoke-static {{}}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->shouldRefreshOnResume()Z
    move-result v0
    if-eqz v0, :cond_pass_rs_resume
    move-object/16 v0, p0
    invoke-static {{}}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->getLastUnReadRsp()Ljava/lang/Object;
    move-result-object v1
    check-cast v1, {rsp_cls}
    const-string v2, "patchSync"
    invoke-static {{v0, v1, v2}}, {ctrl_cls}->{b_name}{b_proto}
    :cond_pass_rs_resume
""",
            })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_recent_situation_rules(dex_data_dict)