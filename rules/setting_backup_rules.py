# -*- coding: utf-8 -*-
"""Zzz 设置导入导出备份自描述规则插件"""

RULE_ID = "setting_backup"
RULE_NAME = "Zzz 设置备份"
RULE_DESC = "导入与导出 Zzz 设置备份，支持本地文件与系统文件管理器迁移"
RULE_ALIASES = ["setting_backup", "config_backup", "zzz_backup", "设置备份", "配置备份", "备份设置", "导入导出"]
RULE_ENABLED = True


def build_setting_backup_rules(dex_data_dict):
    # 纯 Java 层模块，通过 SettingMenuRegistry 与设置中心自动装配，无需 Smali 字节码插桩
    return []


def resolve_rules(dex_data_dict, meta=None):
    return build_setting_backup_rules(dex_data_dict)
