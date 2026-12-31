# -*- coding: utf-8 -*-
"""存储空间分析模块自描述规则 (纯 Java 只读分析，无 Smali 插桩)"""

RULE_ID = "storage_analyzer"
RULE_NAME = "存储空间分析"
RULE_DESC = "只读分析 QQ 目录占用、官方白名单与重复文件"
RULE_ALIASES = ["storage_analyzer", "storage", "storage_scan", "存储分析", "空间分析", "存储空间"]
RULE_ENABLED = True


def resolve_rules(dex_data_dict, meta=None):
    return []