# -*- coding: utf-8 -*-
"""开启联系人页隐藏功能「好友近况」动态规则插件"""

import re
from .parser import FastDexParser

RULE_ID = "recent_situation"
RULE_NAME = "开启好友近况"
RULE_DESC = "开启联系人页面顶部的隐藏功能「好友近况」入口"
RULE_ALIASES = ["recent_situation", "friend_updates", "好友近况", "近况", "好友动态"]
RULE_ENABLED = True


def _locate_abtest_helper(dex_data_dict):
    default_cls = "Lcom/tencent/relation/common/recent_situation/abtest/RecentSituationABTestHelper;"
    default_t = f"t({default_cls}ZZILjava/lang/Object;)Z"
    default_p = "p(Lkotlin/jvm/functions/Function2;)V"
    default_u = "u()Z"

    target_cls = None
    t_method = None
    p_method = None
    u_method = None

    def _inspect_class(parser, cls_name, c_idx):
        nonlocal target_cls, t_method, p_method, u_method
        tm = parser.find_method_referencing_string(c_idx, "isExperiment, isHitUnited=")
        if not tm or not tm.endswith(")Z"):
            return False

        target_cls = cls_name
        t_method = tm

        pm = parser.find_method_referencing_string(
            c_idx, "106425", required_proto="(Lkotlin/jvm/functions/Function2;)V"
        )
        if not pm:
            for m_name, proto_desc, _, _, access_flags in parser.get_class_methods(c_idx):
                if proto_desc == "(Lkotlin/jvm/functions/Function2;)V" and (access_flags & 0x8) == 0:
                    pm = f"{m_name}{proto_desc}"
                    break
        p_method = pm

        for m_name, proto_desc, is_virt, _, access_flags in parser.get_class_methods(c_idx):
            if is_virt and (access_flags & 0x9) == 0x1 and proto_desc == "()Z":
                u_method = f"{m_name}{proto_desc}"
                break
        return True

    for _, dex_bytes in dex_data_dict.items():
        if b"RecentSituationABTestHelper" in dex_bytes and b"isExperiment, isHitUnited=" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(default_cls)
            if c_idx != -1 and _inspect_class(p, default_cls, c_idx):
                break

    if not target_cls:
        for _, dex_bytes in dex_data_dict.items():
            if b"isExperiment, isHitUnited=" in dex_bytes:
                p = FastDexParser(dex_bytes)
                if not p.valid:
                    continue
                for cls_name, c_idx in p.find_classes_referencing_string_strictly(
                    "isExperiment, isHitUnited=", exclude=()
                ):
                    if "$" not in cls_name and _inspect_class(p, cls_name, c_idx):
                        break
            if target_cls:
                break

    return (
        target_cls or default_cls,
        t_method or default_t,
        p_method or default_p,
        u_method or default_u,
    )


def _locate_entry_controller(dex_data_dict):
    default_cls = "Lcom/tencent/relation/common/recent_situation/RecentSituationEntryController;"
    default_b = (
        f"b({default_cls}"
        "Lcom/tencent/relation/common/recent_situation/proto/InteractPB$GetUnReadRsp;"
        "Ljava/lang/String;)V"
    )
    default_resume = "onResume(Z)V"

    target_cls = None
    b_method = None
    resume_method = None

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

    for _, dex_bytes in dex_data_dict.items():
        if b"RecentSituationEntryController" in dex_bytes and b"updateEntryControl from=" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(default_cls)
            if c_idx != -1:
                bm = p.find_method_referencing_string(c_idx, "updateEntryControl from=")
                if bm and bm.endswith(")V"):
                    target_cls = default_cls
                    b_method = bm
                    resume_method = _find_resume_method(p, c_idx)
                    break

    if not target_cls:
        for _, dex_bytes in dex_data_dict.items():
            if b"updateEntryControl from=" in dex_bytes:
                p = FastDexParser(dex_bytes)
                if not p.valid:
                    continue
                for cls_name, c_idx in p.find_classes_referencing_string_strictly(
                    "updateEntryControl from=", exclude=()
                ):
                    if "$" not in cls_name:
                        bm = p.find_method_referencing_string(c_idx, "updateEntryControl from=")
                        if bm and bm.endswith(")V"):
                            target_cls = cls_name
                            b_method = bm
                            resume_method = _find_resume_method(p, c_idx)
                            break
            if target_cls:
                break

    return target_cls or default_cls, b_method or default_b, resume_method or default_resume


def _locate_has_shown_getter(dex_data_dict):
    default_cls = "Lcom/tencent/relation/common/utils/f;"
    default_method = "c"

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

    return default_cls, default_method


def _extract_rsp_class(b_method, ctrl_cls):
    if "(" not in b_method:
        return None
    proto = b_method[b_method.index("("):]
    prefix = f"({ctrl_cls}"
    suffix = "Ljava/lang/String;)V"
    if proto.startswith(prefix) and proto.endswith(suffix):
        rsp_cls = proto[len(prefix):-len(suffix)]
        if rsp_cls.startswith("L") and rsp_cls.endswith(";"):
            return rsp_cls
    return None


def build_recent_situation_rules(dex_data_dict):
    rules = []

    abtest_cls, t_method, p_method, u_method = _locate_abtest_helper(dex_data_dict)
    ctrl_cls, b_method, resume_method = _locate_entry_controller(dex_data_dict)
    f_cls, f_m_name = _locate_has_shown_getter(dex_data_dict)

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
"""
    })

    # 2. 异步配置回调捷径 (避免未命中原生 ABTest 时等待 QQMC 异步拉取)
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
"""
    })

    # 3. 对外实验命中状态读取 (支持开启放行 + 关闭后实时重算原生灰度状态)
    expected_t_proto = f"({abtest_cls}ZZILjava/lang/Object;)Z"
    if t_method.endswith(expected_t_proto):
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

    # 4. 入口刷新前同步缓存最新回包与已生效开关状态
    rules.append({
        "name": f"好友近况入口状态同步 ({ctrl_cls}->{b_method.split('(')[0]})",
        "target_class": ctrl_cls,
        "target_method": b_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    move-object/16 v1, p2
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/misc/RecentSituationModule;->onBeforeUpdateEntry(Ljava/lang/Object;Ljava/lang/Object;)V
"""
    })

    # 5. 解除联系人顶部入口「从未展示且暂无好友更新时隐藏」限制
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
    rsp_cls = _extract_rsp_class(b_method, ctrl_cls)
    if rsp_cls and "(" in b_method:
        b_name = b_method.split("(")[0]
        b_proto = b_method[b_method.index("("):]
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
"""
        })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_recent_situation_rules(dex_data_dict)