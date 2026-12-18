# -*- coding: utf-8 -*-
"""
自定义界面 (实验性) 动态规则插件
统一接管登录主流程、手机号注册、本机一键注册、国家区号选择页、半屏帮助弹窗与无缝转场调度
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
_LOGIN_ACT_CLS = "Lcom/tencent/mobileqq/activity/LoginActivity;"
_QBASE_ACT_CLS = "Lcom/tencent/mobileqq/app/QBaseActivity;"
_COUNTRY_ACT_CLS = "Lcom/tencent/mobileqq/activity/phone/NewStyleCountryActivity;"
_COUNTRY_ADAPTER_PREFIX = "Lcom/tencent/mobileqq/activity/phone/NewStyleCountryActivity$"
_MODULE_CLS = "Lcom/tencent/qqnt/patch/modules/misc/CustomUiModule;"

_SIG_ON_VIEW_CREATED = "onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V"
_SIG_ON_CREATE_VIEW = "onCreateView(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Landroid/os/Bundle;)Landroid/view/View;"
_SIG_ON_CREATE_DIALOG = "onCreate(Landroid/os/Bundle;)V"
_SIG_ON_RESUME = "onResume()V"
_SIG_ON_PAUSE = "onPause()V"
_SIG_ON_DESTROY = "onDestroy()V"
_SIG_ON_POST_THEME = "onPostThemeChanged()V"

_SIG_LOGIN_ACT_BACK = "onBackEvent()Z"
_SIG_LOGIN_ACT_NEW_INTENT = "doOnNewIntent(Landroid/content/Intent;)V"

_SIG_START_ACT_1 = "startActivity(Landroid/content/Intent;)V"
_SIG_START_ACT_2 = "startActivity(Landroid/content/Intent;Landroid/os/Bundle;)V"
_SIG_FINISH = "finish()V"
_SIG_OPEN_ANIM = "activityOpenAnimation()V"
_SIG_CLOSE_ANIM = "activityCloseAnimation()V"

_SIG_COUNTRY_ON_CREATE = "doOnCreate(Landroid/os/Bundle;)Z"
_SIG_COUNTRY_GET_VIEW = "getView(ILandroid/view/View;Landroid/view/ViewGroup;)Landroid/view/View;"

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


def _find_country_adapter_class(parser):
    for cls_name, idx in parser.find_classes_referencing_string_strictly("NewStyleCountryActivity", exclude=()):
        if not cls_name.startswith(_COUNTRY_ADAPTER_PREFIX):
            continue
        sigs = _collect_methods(parser, idx)
        if _SIG_COUNTRY_GET_VIEW in sigs:
            return cls_name, sigs
    # 兜底按常见内部类名直查
    for suffix in ("a;", "b;", "c;"):
        cand = _COUNTRY_ADAPTER_PREFIX + suffix
        c_idx = parser.find_class_index(cand)
        if c_idx != -1:
            sigs = _collect_methods(parser, c_idx)
            if _SIG_COUNTRY_GET_VIEW in sigs:
                return cand, sigs
    return None, set()


def build_custom_ui_rules(dex_data_dict):
    base_cls = None
    base_sigs = set()
    reg_phone_sigs = set()
    gateway_reg_sigs = set()
    half_dialog_sigs = set()
    login_act_sigs = set()
    qbase_sigs = set()
    country_act_sigs = set()
    country_adapter_cls = None
    country_adapter_sigs = set()
    frag_mgr_cls = None
    frag_mgr_completed_sig = None
    frag_mgr_jump_sig = None

    found_base = False
    found_reg_phone = False
    found_gateway_reg = False
    found_half_dialog = False
    found_login_act = False
    found_qbase = False
    found_frag_mgr = False
    found_country_act = False
    found_country_adapter = False

    for _, dex_bytes in dex_data_dict.items():
        need_base = (not found_base) and (b"BaseLoginFragment" in dex_bytes)
        need_reg_phone = (not found_reg_phone) and (b"RegisterPhoneNumFragment" in dex_bytes)
        need_gateway_reg = (not found_gateway_reg) and (b"GatewayRegisterFragment" in dex_bytes)
        need_half_dialog = (not found_half_dialog) and (b"LoginHalfScreenDialog" in dex_bytes)
        need_login_act = (not found_login_act) and (b"LoginActivity" in dex_bytes)
        need_qbase = (not found_qbase) and (b"QBaseActivity" in dex_bytes)
        need_frag_mgr = (not found_frag_mgr) and (b"LoginFragmentManager" in dex_bytes)
        need_country = (not (found_country_act and found_country_adapter)) and (b"NewStyleCountryActivity" in dex_bytes)

        if not (need_base or need_reg_phone or need_gateway_reg or need_half_dialog
                or need_login_act or need_qbase or need_frag_mgr or need_country):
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

        if need_login_act:
            c_idx = p.find_class_index(_LOGIN_ACT_CLS)
            if c_idx != -1:
                login_act_sigs = _collect_methods(p, c_idx)
                found_login_act = True

        if need_qbase:
            c_idx = p.find_class_index(_QBASE_ACT_CLS)
            if c_idx != -1:
                qbase_sigs = _collect_methods(p, c_idx)
                found_qbase = True

        if need_country:
            if not found_country_act:
                c_idx = p.find_class_index(_COUNTRY_ACT_CLS)
                if c_idx != -1:
                    country_act_sigs = _collect_methods(p, c_idx)
                    found_country_act = True
            if not found_country_adapter:
                c_cls, c_sigs = _find_country_adapter_class(p)
                if c_cls:
                    country_adapter_cls = c_cls
                    country_adapter_sigs = c_sigs
                    found_country_adapter = True

        if need_frag_mgr:
            for cls_name, idx in p.find_classes_referencing_string_strictly("LoginFragmentManager", exclude=()):
                info = p.find_method_info_referencing_string(
                    idx,
                    "onLoginSuccessCompleted uin=",
                    required_proto="(Ljava/lang/String;Z)V",
                )
                if info:
                    frag_mgr_cls = cls_name
                    frag_mgr_completed_sig = f"{info[0]}{info[1]}"
                    jump_info = p.find_method_info_referencing_string(
                        idx,
                        "loginFragmentType",
                        required_proto="(Landroid/app/Activity;ILandroid/os/Bundle;Z)V",
                    )
                    if jump_info:
                        frag_mgr_jump_sig = f"{jump_info[0]}{jump_info[1]}"
                    found_frag_mgr = True
                    break

        if (found_base and found_reg_phone and found_gateway_reg and found_half_dialog
                and found_login_act and found_qbase and found_frag_mgr
                and found_country_act and found_country_adapter):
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

    # 4. LoginHalfScreenDialog (帮助/更多登录/切换账号弹窗)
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

    # 5. LoginActivity 原位返回栈拦截与外部新意图复位
    if _SIG_LOGIN_ACT_BACK in login_act_sigs:
        rules.append({
            "name": "登录主页面原位返回拦截 (LoginActivity->onBackEvent)",
            "target_class": _LOGIN_ACT_CLS,
            "target_method": _SIG_LOGIN_ACT_BACK,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginActivityBackPressed(Landroid/app/Activity;)Z
    move-result v0
    if-eqz v0, :cond_zzz_orig_back
    const/4 v0, 0x1
    return v0
    :cond_zzz_orig_back
""",
        })

    if _SIG_LOGIN_ACT_NEW_INTENT in login_act_sigs:
        rules.append({
            "name": "登录主页面新意图清理原位栈 (LoginActivity->doOnNewIntent)",
            "target_class": _LOGIN_ACT_CLS,
            "target_method": _SIG_LOGIN_ACT_NEW_INTENT,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginActivityNewIntent(Landroid/app/Activity;)V
""",
        })

    # 6. QBaseActivity 转场与原位退栈拦截 (使用动态 access$\d+ 匹配合成方法)
    if _SIG_START_ACT_1 in qbase_sigs:
        rules.append({
            "name": "登录/注册无动画跳转拦截 (QBaseActivity->startActivity)",
            "target_class": _QBASE_ACT_CLS,
            "target_method": _SIG_START_ACT_1,
            "type": "REGEX_REPLACE",
            "regex": r"(invoke-static \{p0, p1\}, Lcom/tencent/mobileqq/app/QBaseActivity;->access\$\d+\(Lcom/tencent/mobileqq/app/QBaseActivity;Landroid/content/Intent;\)V)",
            "smali": (
                f"invoke-static {{p0, p1}}, {_MODULE_CLS}->onBeforeStartActivity(Landroid/app/Activity;Landroid/content/Intent;)V\n\n"
                r"    \1"
                f"\n\n    invoke-static {{p0, p1}}, {_MODULE_CLS}->onAfterStartActivity(Landroid/app/Activity;Landroid/content/Intent;)V"
            ),
        })

    if _SIG_START_ACT_2 in qbase_sigs:
        rules.append({
            "name": "登录/注册无动画跳转拦截 Bundle 版 (QBaseActivity->startActivity)",
            "target_class": _QBASE_ACT_CLS,
            "target_method": _SIG_START_ACT_2,
            "type": "REGEX_REPLACE",
            "regex": r"(invoke-static \{p0, p1, p2\}, Lcom/tencent/mobileqq/app/QBaseActivity;->access\$\d+\(Lcom/tencent/mobileqq/app/QBaseActivity;Landroid/content/Intent;Landroid/os/Bundle;\)V)",
            "smali": (
                f"invoke-static {{p0, p1}}, {_MODULE_CLS}->onBeforeStartActivity(Landroid/app/Activity;Landroid/content/Intent;)V\n\n"
                r"    \1"
                f"\n\n    invoke-static {{p0, p1}}, {_MODULE_CLS}->onAfterStartActivity(Landroid/app/Activity;Landroid/content/Intent;)V"
            ),
        })

    if _SIG_FINISH in qbase_sigs:
        rules.append({
            "name": "登录/注册退栈拦截与动画判定 (QBaseActivity->finish)",
            "target_class": _QBASE_ACT_CLS,
            "target_method": _SIG_FINISH,
            "type": "REGEX_REPLACE",
            "regex": r"(invoke-super \{p0\}, Landroid/app/Activity;->finish\(\)V)",
            "smali": (
                f"invoke-static {{p0}}, {_MODULE_CLS}->onBeforeFinishActivity(Landroid/app/Activity;)Z\n\n"
                "    move-result v0\n\n"
                "    if-eqz v0, :cond_zzz_do_finish\n\n"
                "    return-void\n\n"
                "    :cond_zzz_do_finish\n"
                r"    \1"
            ),
        })

    if _SIG_OPEN_ANIM in qbase_sigs:
        rules.append({
            "name": "登录/注册入场消动画兜底 (QBaseActivity->activityOpenAnimation)",
            "target_class": _QBASE_ACT_CLS,
            "target_method": _SIG_OPEN_ANIM,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static {{p0}}, {_MODULE_CLS}->onActivityOpenAnimation(Landroid/app/Activity;)V\n"
                "    return-void"
            ),
        })

    if _SIG_CLOSE_ANIM in qbase_sigs:
        rules.append({
            "name": "登录/注册退场消动画 (QBaseActivity->activityCloseAnimation)",
            "target_class": _QBASE_ACT_CLS,
            "target_method": _SIG_CLOSE_ANIM,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static {{p0}}, {_MODULE_CLS}->onActivityCloseAnimation(Landroid/app/Activity;)V\n"
                "    return-void"
            ),
        })

    # 7. LoginFragmentManager 登录同窗原位替换 + 登录成功批量清栈护盾
    if frag_mgr_cls and frag_mgr_jump_sig:
        rules.append({
            "name": f"登录页同窗原位切换 ({frag_mgr_cls}->{frag_mgr_jump_sig})",
            "target_class": frag_mgr_cls,
            "target_method": frag_mgr_jump_sig,
            "type": "REGEX_REPLACE",
            "regex": r'(const-string/jumbo ([vp]\d+), "loginFragmentType"\s+invoke-virtual \{([vp]\d+), \2, ([vp]\d+)\}, Landroid/os/Bundle;->putInt\(Ljava/lang/String;I\)V)',
            "smali": (
                r"\1" "\n\n"
                f"    invoke-static {{p1, \\4, \\3, p4}}, {_MODULE_CLS}->tryHandleInPlaceLoginJump(Landroid/app/Activity;ILandroid/os/Bundle;Z)Z\n\n"
                r"    move-result \2" "\n\n"
                r"    if-eqz \2, :cond_zzz_in_place_fallback" "\n\n"
                "    return-void\n\n"
                "    :cond_zzz_in_place_fallback"
            ),
        })

    if frag_mgr_cls and frag_mgr_completed_sig:
        rules.append({
            "name": f"登录成功清栈护盾 ({frag_mgr_cls}->{frag_mgr_completed_sig})",
            "target_class": frag_mgr_cls,
            "target_method": frag_mgr_completed_sig,
            "type": "REGEX_REPLACE",
            "regex": r"(invoke-virtual \{([vp]\d+), ([vp]\d+)\}, L[^;]+;->[^\s(]+\(Z\)V\s+)(return-void(?=\s*(?:\.end\s+method|$)))",
            "smali": (
                f"invoke-static {{}}, {_MODULE_CLS}->onLoginStackClearBegin()V\n\n"
                r"    \1"
                f"invoke-static {{}}, {_MODULE_CLS}->onLoginStackClearEnd()V\n\n"
                r"    \4"
            ),
        })

    # 8. NewStyleCountryActivity 国家/区号选择页美化
    if _SIG_COUNTRY_ON_CREATE in country_act_sigs:
        rules.append({
            "name": f"自定义国家区号选择页挂载 ({_COUNTRY_ACT_CLS}->doOnCreate)",
            "target_class": _COUNTRY_ACT_CLS,
            "target_method": _SIG_COUNTRY_ON_CREATE,
            "type": "REGEX_REPLACE",
            "regex": r"(return [vp]\d+(?=\s*(?:\.end\s+method|$)))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onCountryActivityCreated(Landroid/app/Activity;)V\n"
                r"    \1"
            ),
        })

    if country_adapter_cls and _SIG_COUNTRY_GET_VIEW in country_adapter_sigs:
        rules.append({
            "name": f"自定义国家区号列表行重绘 ({country_adapter_cls}->getView)",
            "target_class": country_adapter_cls,
            "target_method": _SIG_COUNTRY_GET_VIEW,
            "type": "REGEX_REPLACE",
            "regex": r"(invoke-virtual/range \{([vp]\d+) \.\. ([vp]\d+)\}, Lcom/tencent/qqlive/module/videoreport/collect/EventCollector;->onListGetView\(ILandroid/view/View;Landroid/view/ViewGroup;J\)V\s+)(return-object ([vp]\d+)(?=\s*(?:\.end\s+method|$)))",
            "smali": (
                r"\1"
                f"invoke-static {{p0, p1, \\5}}, {_MODULE_CLS}->onCountryGetView(Ljava/lang/Object;ILandroid/view/View;)V\n    "
                r"\4"
            ),
        })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_custom_ui_rules(dex_data_dict)