# -*- coding: utf-8 -*-
"""
自定义界面 (实验性) 动态规则插件
统一接管登录主流程、手机号注册、本机一键注册及半屏帮助弹窗
"""

from .parser import FastDexParser

RULE_ID = "custom_ui"
RULE_NAME = "自定义界面 (实验性)"
RULE_DESC = "实验性界面重构，支持自定义主题与登录/注册页新样式"
RULE_ALIASES = ["custom_ui", "anime_ui", "login_ui", "自定义界面", "界面美化", "新界面", "登录美化"]
RULE_ENABLED = True

_BASE_LOGIN_CLS = "Lcom/tencent/mobileqq/login/fragment/BaseLoginFragment;"
_REG_PHONE_CLS = "Lcom/tencent/mobileqq/register/fragment/RegisterPhoneNumFragment;"
_GATEWAY_REG_CLS = "Lcom/tencent/mobileqq/register/fragment/GatewayRegisterFragment;"
_HALF_DIALOG_CLS = "Lcom/tencent/mobileqq/login/dialog/LoginHalfScreenDialog;"
_MODULE_CLS = "Lcom/tencent/qqnt/patch/modules/misc/CustomUiModule;"

_SIG_ON_VIEW_CREATED = "onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V"
_SIG_ON_CREATE_VIEW = "onCreateView(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Landroid/os/Bundle;)Landroid/view/View;"
_SIG_ON_CREATE_DIALOG = "onCreate(Landroid/os/Bundle;)V"
_SIG_ON_RESUME = "onResume()V"
_SIG_ON_PAUSE = "onPause()V"
_SIG_ON_DESTROY = "onDestroy()V"
_SIG_ON_POST_THEME = "onPostThemeChanged()V"

_CREATE_VIEW_REGEX = (
    r"(invoke-static \{([vp]\d+), ([vp]\d+)\}, "
    r"Lcom/tencent/qqlive/module/videoreport/inject/fragment/AndroidXFragmentCollector;"
    r"->onAndroidXFragmentViewCreated\(Landroidx/fragment/app/Fragment;Landroid/view/View;\)V\s+)"
    r"(return-object [vp]\d+(?=\s*(?:\.end\s+method|$)))"
)
_CREATE_VIEW_SMALI = (
    r"\1"
    f"invoke-static {{\\2, \\3}}, {_MODULE_CLS}->onFragmentCreateView(Ljava/lang/Object;Landroid/view/View;)V\n    "
    r"\4"
)


def _collect_methods(parser, cls_idx):
    sigs = set()
    for m_name, proto_desc, _, code_off, _ in parser.get_class_methods(cls_idx):
        if code_off != 0:
            sigs.add(f"{m_name}{proto_desc}")
    return sigs


def build_custom_ui_rules(dex_data_dict):
    base_cls = None
    base_sigs = set()
    reg_phone_sigs = set()
    gateway_reg_sigs = set()
    half_dialog_sigs = set()

    found_base = False
    found_reg_phone = False
    found_gateway_reg = False
    found_half_dialog = False

    for _, dex_bytes in dex_data_dict.items():
        need_base = (not found_base) and (b"BaseLoginFragment" in dex_bytes)
        need_reg_phone = (not found_reg_phone) and (b"RegisterPhoneNumFragment" in dex_bytes)
        need_gateway_reg = (not found_gateway_reg) and (b"GatewayRegisterFragment" in dex_bytes)
        need_half_dialog = (not found_half_dialog) and (b"LoginHalfScreenDialog" in dex_bytes)

        if not (need_base or need_reg_phone or need_gateway_reg or need_half_dialog):
            continue

        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue

        if need_base:
            c_idx = p.find_class_index(_BASE_LOGIN_CLS)
            if c_idx == -1:
                for cls_name, idx in p.find_classes_referencing_string_strictly("BaseLoginFragment", exclude=()):
                    if "$" not in cls_name and cls_name.endswith("/BaseLoginFragment;"):
                        c_idx = idx
                        base_cls = cls_name
                        break
            else:
                base_cls = _BASE_LOGIN_CLS

            if c_idx != -1:
                base_sigs = _collect_methods(p, c_idx)
                found_base = True

        if need_reg_phone:
            c_idx = p.find_class_index(_REG_PHONE_CLS)
            if c_idx != -1:
                reg_phone_sigs = _collect_methods(p, c_idx)
                found_reg_phone = True

        if need_gateway_reg:
            c_idx = p.find_class_index(_GATEWAY_REG_CLS)
            if c_idx != -1:
                gateway_reg_sigs = _collect_methods(p, c_idx)
                found_gateway_reg = True

        if need_half_dialog:
            c_idx = p.find_class_index(_HALF_DIALOG_CLS)
            if c_idx != -1:
                half_dialog_sigs = _collect_methods(p, c_idx)
                found_half_dialog = True

        if found_base and found_reg_phone and found_gateway_reg and found_half_dialog:
            break

    if not base_cls:
        base_cls = _BASE_LOGIN_CLS
        base_sigs = {
            _SIG_ON_VIEW_CREATED,
            _SIG_ON_RESUME,
            _SIG_ON_PAUSE,
            _SIG_ON_DESTROY,
            _SIG_ON_POST_THEME,
        }

    rules = []

    # 1. BaseLoginFragment (账密 / 手机号 / 快捷重登)
    if _SIG_ON_VIEW_CREATED in base_sigs:
        rules.append({
            "name": f"自定义登录页挂载 ({base_cls}->onViewCreated)",
            "target_class": base_cls,
            "target_method": _SIG_ON_VIEW_CREATED,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentViewCreated(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if _SIG_ON_RESUME in base_sigs:
        rules.append({
            "name": f"自定义登录页热刷新 ({base_cls}->onResume)",
            "target_class": base_cls,
            "target_method": _SIG_ON_RESUME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentResume(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if _SIG_ON_PAUSE in base_sigs:
        rules.append({
            "name": f"自定义登录页暂停 ({base_cls}->onPause)",
            "target_class": base_cls,
            "target_method": _SIG_ON_PAUSE,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentPause(Ljava/lang/Object;)V
""",
        })

    if _SIG_ON_DESTROY in base_sigs:
        rules.append({
            "name": f"自定义登录页销毁清理 ({base_cls}->onDestroy)",
            "target_class": base_cls,
            "target_method": _SIG_ON_DESTROY,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    if _SIG_ON_POST_THEME in base_sigs:
        rules.append({
            "name": f"自定义登录页主题联动 ({base_cls}->onPostThemeChanged)",
            "target_class": base_cls,
            "target_method": _SIG_ON_POST_THEME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentThemeChanged(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    # 2. RegisterPhoneNumFragment (手机号注册页)
    if _SIG_ON_CREATE_VIEW in reg_phone_sigs:
        rules.append({
            "name": f"自定义手机号注册页挂载 ({_REG_PHONE_CLS}->onCreateView)",
            "target_class": _REG_PHONE_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    if _SIG_ON_RESUME in reg_phone_sigs:
        rules.append({
            "name": f"自定义手机号注册页恢复 ({_REG_PHONE_CLS}->onResume)",
            "target_class": _REG_PHONE_CLS,
            "target_method": _SIG_ON_RESUME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentResume(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if _SIG_ON_DESTROY in reg_phone_sigs:
        rules.append({
            "name": f"自定义手机号注册页销毁清理 ({_REG_PHONE_CLS}->onDestroy)",
            "target_class": _REG_PHONE_CLS,
            "target_method": _SIG_ON_DESTROY,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    # 3. GatewayRegisterFragment (本机号一键注册页)
    if _SIG_ON_CREATE_VIEW in gateway_reg_sigs:
        rules.append({
            "name": f"自定义一键注册页挂载 ({_GATEWAY_REG_CLS}->onCreateView)",
            "target_class": _GATEWAY_REG_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    if _SIG_ON_DESTROY in gateway_reg_sigs:
        rules.append({
            "name": f"自定义一键注册页销毁清理 ({_GATEWAY_REG_CLS}->onDestroy)",
            "target_class": _GATEWAY_REG_CLS,
            "target_method": _SIG_ON_DESTROY,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    # 4. LoginHalfScreenDialog (帮助弹窗)
    if _SIG_ON_CREATE_DIALOG in half_dialog_sigs:
        rules.append({
            "name": f"自定义登录半屏弹窗 ({_HALF_DIALOG_CLS}->onCreate)",
            "target_class": _HALF_DIALOG_CLS,
            "target_method": _SIG_ON_CREATE_DIALOG,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onDialogCreated(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_custom_ui_rules(dex_data_dict)