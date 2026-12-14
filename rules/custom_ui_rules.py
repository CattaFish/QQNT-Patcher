# -*- coding: utf-8 -*-
"""
自定义界面 (实验性) 动态规则插件
第一阶段：挂载 BaseLoginFragment 生命周期，统一接管账密登录与快捷重登页面
"""

from .parser import FastDexParser

RULE_ID = "custom_ui"
RULE_NAME = "自定义界面 (实验性)"
RULE_DESC = "实验性界面重构，支持自定义主题与登录页新样式"
RULE_ALIASES = ["custom_ui", "anime_ui", "login_ui", "自定义界面", "界面美化", "新界面", "登录美化"]
RULE_ENABLED = True

_BASE_LOGIN_CLS = "Lcom/tencent/mobileqq/login/fragment/BaseLoginFragment;"
_MODULE_CLS = "Lcom/tencent/qqnt/patch/modules/misc/CustomUiModule;"


def build_custom_ui_rules(dex_data_dict):
    rules = []

    target_cls = None
    has_on_view_created = False
    has_on_resume = False
    has_on_pause = False
    has_on_destroy = False
    has_on_post_theme = False

    # 1. 优先精确查找 BaseLoginFragment (规避 DEFAULT_EXCLUDE 过滤 /fragment/)
    for _, dex_bytes in dex_data_dict.items():
        if b"BaseLoginFragment" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue

        c_idx = p.find_class_index(_BASE_LOGIN_CLS)
        if c_idx == -1:
            for cls_name, idx in p.find_classes_referencing_string_strictly("BaseLoginFragment", exclude=()):
                if "$" not in cls_name and cls_name.endswith("/BaseLoginFragment;"):
                    c_idx = idx
                    target_cls = cls_name
                    break
        else:
            target_cls = _BASE_LOGIN_CLS

        if c_idx != -1:
            for m_name, proto_desc, _, code_off, _ in p.get_class_methods(c_idx):
                if code_off == 0:
                    continue
                sig = f"{m_name}{proto_desc}"
                if sig == "onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V":
                    has_on_view_created = True
                elif sig == "onResume()V":
                    has_on_resume = True
                elif sig == "onPause()V":
                    has_on_pause = True
                elif sig == "onDestroy()V":
                    has_on_destroy = True
                elif sig == "onPostThemeChanged()V":
                    has_on_post_theme = True
            break

    if not target_cls:
        target_cls = _BASE_LOGIN_CLS
        has_on_view_created = True
        has_on_resume = True
        has_on_pause = True
        has_on_destroy = True
        has_on_post_theme = True

    if has_on_view_created:
        rules.append({
            "name": f"自定义登录页挂载 ({target_cls}->onViewCreated)",
            "target_class": target_cls,
            "target_method": "onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V",
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentViewCreated(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if has_on_resume:
        rules.append({
            "name": f"自定义登录页热刷新 ({target_cls}->onResume)",
            "target_class": target_cls,
            "target_method": "onResume()V",
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentResume(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if has_on_pause:
        rules.append({
            "name": f"自定义登录页暂停 ({target_cls}->onPause)",
            "target_class": target_cls,
            "target_method": "onPause()V",
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentPause(Ljava/lang/Object;)V
""",
        })

    if has_on_destroy:
        rules.append({
            "name": f"自定义登录页销毁清理 ({target_cls}->onDestroy)",
            "target_class": target_cls,
            "target_method": "onDestroy()V",
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    if has_on_post_theme:
        rules.append({
            "name": f"自定义登录页主题联动 ({target_cls}->onPostThemeChanged)",
            "target_class": target_cls,
            "target_method": "onPostThemeChanged()V",
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentThemeChanged(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_custom_ui_rules(dex_data_dict)