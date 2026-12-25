# -*- coding: utf-8 -*-
"""拍一拍无冷却动态规则插件"""

from .parser import FastDexParser

RULE_ID = "paiyipai_no_cooldown"
RULE_NAME = "拍一拍无冷却"
RULE_DESC = "移除拍一拍客户端 10 秒冷却限制"
RULE_ALIASES = ["paiyipai_no_cooldown", "pai_no_cooldown", "no_pai_cooldown", "拍一拍无冷却", "无冷却拍一拍", "去拍一拍冷却"]
RULE_ENABLED = True

_HANDLER_CLASS = "Lcom/tencent/mobileqq/paiyipai/PaiYiPaiHandler;"
_COOLDOWN_MARKER = "pai_yi_pai_user_double_tap_timestamp_"
_COOLDOWN_PROTO = "(Ljava/lang/String;)Z"


def build_paiyipai_no_cooldown_rules(dex_data_dict):
    target_class = _HANDLER_CLASS
    target_method = None

    for _, dex_bytes in dex_data_dict.items():
        if b"pai_yi_pai_user_double_tap_timestamp_" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue

        c_idx = p.find_class_index(target_class)
        if c_idx == -1:
            candidates = p.find_classes_referencing_string_strictly(_COOLDOWN_MARKER, exclude=())
            if candidates:
                target_class, c_idx = candidates[0]

        if c_idx != -1:
            hit = p.find_method_referencing_string(
                c_idx, _COOLDOWN_MARKER, required_proto=_COOLDOWN_PROTO
            )
            if hit:
                target_method = hit
                break

    if not target_method:
        target_method = f"K2{_COOLDOWN_PROTO}"

    return [{
        "name": f"移除拍一拍冷却限制 ({target_class}->{target_method.split('(')[0]})",
        "target_class": target_class,
        "target_method": target_method,
        "type": "INSERT_BEFORE",
        "smali": """
    const-string v0, "paiyipai_no_cooldown"
    invoke-static {v0}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_pai_no_cooldown
    const/4 v0, 0x1
    return v0
    :cond_pass_pai_no_cooldown
""",
    }]


def resolve_rules(dex_data_dict, meta=None):
    return build_paiyipai_no_cooldown_rules(dex_data_dict)