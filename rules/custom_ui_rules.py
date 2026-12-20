# -*- coding: utf-8 -*-
"""
自定义界面 (实验性) 动态规则插件
统一接管登录主流程、导流欢迎页、注册全流程、短信验证页、上行短信页、国家区号选择页、半屏弹窗与无缝转场调度
"""

from .parser import FastDexParser

RULE_ID = "custom_ui"
RULE_NAME = "自定义界面 (实验性)"
RULE_DESC = "实验性界面重构，支持自定义主题与登录/注册页新样式"
RULE_ALIASES = ["custom_ui", "anime_ui", "login_ui", "自定义界面", "界面美化", "新界面", "登录美化"]
RULE_ENABLED = True

_BASE_LOGIN_CLS = "Lcom/tencent/mobileqq/login/fragment/BaseLoginFragment;"
_REG_BASE_CLS = "Lcom/tencent/mobileqq/fragment/RegisterNewBaseFragment;"
_REG_PHONE_CLS = "Lcom/tencent/mobileqq/register/fragment/RegisterPhoneNumFragment;"
_GATEWAY_REG_CLS = "Lcom/tencent/mobileqq/register/fragment/GatewayRegisterFragment;"
_REG_NICK_PWD_CLS = "Lcom/tencent/mobileqq/register/fragment/RegisterNickAndPwdFragment;"
_REG_FAILED_CLS = "Lcom/tencent/mobileqq/register/fragment/RegisterFailedFragment;"
_SMS_FIRST_CLS = "Lcom/tencent/mobileqq/loginregister/sms/fragment/SmsVerifyFirstPageFragment;"
_SMS_SECOND_CLS = "Lcom/tencent/mobileqq/loginregister/sms/fragment/SmsVerifySecondPageFragment;"
_REG_UP_SMS_ACT_CLS = "Lcom/tencent/mobileqq/activity/RegisterSendUpSms;"
_HALF_DIALOG_CLS = "Lcom/tencent/mobileqq/login/dialog/LoginHalfScreenDialog;"
_AVATAR_DIALOG_CLS = "Lcom/tencent/mobileqq/register/avatar/h;"
_LOGIN_ACT_CLS = "Lcom/tencent/mobileqq/activity/LoginActivity;"
_QBASE_ACT_CLS = "Lcom/tencent/mobileqq/app/QBaseActivity;"
_COUNTRY_ACT_CLS = "Lcom/tencent/mobileqq/activity/phone/NewStyleCountryActivity;"
_COUNTRY_ADAPTER_PREFIX = "Lcom/tencent/mobileqq/activity/phone/NewStyleCountryActivity$"
_MODULE_CLS = "Lcom/tencent/qqnt/patch/modules/misc/CustomUiModule;"

_SIG_ON_VIEW_CREATED = "onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V"
_SIG_ON_CREATE_VIEW = "onCreateView(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Landroid/os/Bundle;)Landroid/view/View;"
_SIG_ON_CREATE_DIALOG = "onCreate(Landroid/os/Bundle;)V"
_SIG_SHOW_DIALOG = "show()V"
_SIG_ON_RESUME = "onResume()V"
_SIG_ON_PAUSE = "onPause()V"
_SIG_ON_DESTROY = "onDestroy()V"
_SIG_ON_DESTROY_VIEW = "onDestroyView()V"
_SIG_ON_DETACH = "onDetach()V"
_SIG_ON_POST_THEME = "onPostThemeChanged()V"
_LOGIN_HELP_CLS = "Lcom/tencent/mobileqq/login/help/LoginHelpFragment;"

_SIG_LOGIN_ACT_BACK = "onBackEvent()Z"
_SIG_LOGIN_ACT_NEW_INTENT = "doOnNewIntent(Landroid/content/Intent;)V"

_SIG_START_ACT_1 = "startActivity(Landroid/content/Intent;)V"
_SIG_START_ACT_2 = "startActivity(Landroid/content/Intent;Landroid/os/Bundle;)V"
_SIG_FINISH = "finish()V"
_SIG_OPEN_ANIM = "activityOpenAnimation()V"
_SIG_CLOSE_ANIM = "activityCloseAnimation()V"

_SIG_COUNTRY_ON_CREATE = "doOnCreate(Landroid/os/Bundle;)Z"
_SIG_COUNTRY_GET_VIEW = "getView(ILandroid/view/View;Landroid/view/ViewGroup;)Landroid/view/View;"

_ACTION_SHEET_CLS = "Lcom/tencent/widget/ActionSheet;"
_SIG_ACTION_SHEET_PREPARE = "prepareContentViews()V"
_SIG_ACTION_SHEET_SHOW = "show(ZI)V"

_SIG_UPSMS_ATTACH = "R1(Landroid/view/View;)V"
_SIG_UPSMS_RESUME = "doOnResume()V"
_SELECT_ACC_DIALOG_CLS = "Lcom/tencent/mobileqq/widget/cu;"
_CUSTOM_DIALOG_CLS = "Lcom/tencent/mobileqq/utils/QQCustomDialog;"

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
    for suffix in ("a;", "b;", "c;"):
        cand = _COUNTRY_ADAPTER_PREFIX + suffix
        c_idx = parser.find_class_index(cand)
        if c_idx != -1:
            sigs = _collect_methods(parser, c_idx)
            if _SIG_COUNTRY_GET_VIEW in sigs:
                return cand, sigs
    return None, set()


def _find_avatar_dialog_class(parser):
    c_idx = p_idx = parser.find_class_index(_AVATAR_DIALOG_CLS)
    if p_idx != -1:
        sigs = _collect_methods(parser, p_idx)
        if _SIG_SHOW_DIALOG in sigs:
            return _AVATAR_DIALOG_CLS, sigs
    for cls_name, idx in parser.find_classes_referencing_string_strictly("RegisterAvatarSettingDialog", exclude=()):
        if "$" in cls_name:
            continue
        sigs = _collect_methods(parser, idx)
        if _SIG_SHOW_DIALOG in sigs:
            return cls_name, sigs
    return None, set()

def _find_select_account_dialog_class(parser):
    c_idx = parser.find_class_index(_SELECT_ACC_DIALOG_CLS)
    if c_idx != -1:
        sigs = _collect_methods(parser, c_idx)
        if (_SIG_ON_CREATE_DIALOG in sigs
                and parser.find_method_info_referencing_string(c_idx, "key_unbind_account_list")):
            return _SELECT_ACC_DIALOG_CLS, sigs
    for cls_name, idx in parser.find_classes_referencing_string_strictly("key_unbind_account_list", exclude=()):
        if "$" in cls_name or "/util/" in cls_name:
            continue
        sigs = _collect_methods(parser, idx)
        if _SIG_ON_CREATE_DIALOG in sigs:
            return cls_name, sigs
    return None, set()
    
def build_custom_ui_rules(dex_data_dict):
    base_cls = None
    base_sigs = set()
    reg_base_sigs = set()
    reg_phone_sigs = set()
    gateway_reg_sigs = set()
    reg_nick_pwd_sigs = set()
    reg_failed_sigs = set()
    sms_first_sigs = set()
    sms_second_sigs = set()
    up_sms_sigs = set()
    up_sms_attach_sig = None
    half_dialog_sigs = set()
    avatar_dialog_cls = None
    avatar_dialog_sigs = set()
    login_act_sigs = set()
    qbase_sigs = set()
    country_act_sigs = set()
    country_adapter_cls = None
    country_adapter_sigs = set()
    frag_mgr_cls = None
    frag_mgr_completed_sig = None
    frag_mgr_jump_sig = None
    select_acc_dlg_cls = None
    select_acc_dlg_sigs = set()
    custom_dlg_sigs = set()
    login_help_sigs = set()
    action_sheet_sigs = set()

    found_base = False
    found_reg_base = False
    found_reg_phone = False
    found_gateway_reg = False
    found_reg_nick_pwd = False
    found_reg_failed = False
    found_sms_first = False
    found_sms_second = False
    found_up_sms = False
    found_half_dialog = False
    found_avatar_dialog = False
    found_login_act = False
    found_qbase = False
    found_frag_mgr = False
    found_country_act = False
    found_country_adapter = False
    found_select_acc_dlg = False
    found_custom_dlg = False
    found_login_help = False
    found_action_sheet = False

    for _, dex_bytes in dex_data_dict.items():
        need_base = (not found_base) and (b"BaseLoginFragment" in dex_bytes)
        need_reg_base = (not found_reg_base) and (b"RegisterNewBaseFragment" in dex_bytes)
        need_reg_phone = (not found_reg_phone) and (b"RegisterPhoneNumFragment" in dex_bytes)
        need_gateway_reg = (not found_gateway_reg) and (b"GatewayRegisterFragment" in dex_bytes)
        need_reg_nick_pwd = (not found_reg_nick_pwd) and (b"RegisterNickAndPwdFragment" in dex_bytes)
        need_reg_failed = (not found_reg_failed) and (b"RegisterFailedFragment" in dex_bytes)
        need_sms_first = (not found_sms_first) and (b"SmsVerifyFirstPageFragment" in dex_bytes)
        need_sms_second = (not found_sms_second) and (b"SmsVerifySecondPageFragment" in dex_bytes)
        need_up_sms = (not found_up_sms) and (b"RegisterSendUpSms" in dex_bytes)
        need_half_dialog = (not found_half_dialog) and (b"LoginHalfScreenDialog" in dex_bytes)
        need_avatar_dialog = (not found_avatar_dialog) and (b"RegisterAvatarSettingDialog" in dex_bytes)
        need_login_act = (not found_login_act) and (b"LoginActivity" in dex_bytes)
        need_qbase = (not found_qbase) and (b"QBaseActivity" in dex_bytes)
        need_frag_mgr = (not found_frag_mgr) and (b"LoginFragmentManager" in dex_bytes)
        need_country = (not (found_country_act and found_country_adapter)) and (b"NewStyleCountryActivity" in dex_bytes)
        need_select_acc_dlg = (not found_select_acc_dlg) and (b"key_unbind_account_list" in dex_bytes)
        need_custom_dlg = (not found_custom_dlg) and (b"QQCustomDialog" in dex_bytes)
        need_login_help = (not found_login_help) and (b"LoginHelpFragment" in dex_bytes)
        need_action_sheet = (not found_action_sheet) and (b"ActionSheet" in dex_bytes)
        
        if not (need_base or need_reg_base or need_reg_phone or need_gateway_reg
                or need_reg_nick_pwd or need_reg_failed or need_sms_first or need_sms_second
                or need_up_sms or need_half_dialog or need_avatar_dialog or need_login_act
                or need_qbase or need_frag_mgr or need_country or need_select_acc_dlg or need_custom_dlg or need_login_help or need_action_sheet):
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

        if need_reg_base:
            c_idx = p.find_class_index(_REG_BASE_CLS)
            if c_idx != -1:
                reg_base_sigs = _collect_methods(p, c_idx)
                found_reg_base = True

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

        if need_reg_nick_pwd:
            c_idx = p.find_class_index(_REG_NICK_PWD_CLS)
            if c_idx != -1:
                reg_nick_pwd_sigs = _collect_methods(p, c_idx)
                found_reg_nick_pwd = True

        if need_reg_failed:
            c_idx = p.find_class_index(_REG_FAILED_CLS)
            if c_idx != -1:
                reg_failed_sigs = _collect_methods(p, c_idx)
                found_reg_failed = True

        if need_sms_first:
            c_idx = p.find_class_index(_SMS_FIRST_CLS)
            if c_idx != -1:
                sms_first_sigs = _collect_methods(p, c_idx)
                found_sms_first = True

        if need_sms_second:
            c_idx = p.find_class_index(_SMS_SECOND_CLS)
            if c_idx != -1:
                sms_second_sigs = _collect_methods(p, c_idx)
                found_sms_second = True

        if need_up_sms:
            c_idx = p.find_class_index(_REG_UP_SMS_ACT_CLS)
            if c_idx != -1:
                up_sms_sigs = _collect_methods(p, c_idx)
                attach_info = p.find_method_info_referencing_string(
                    c_idx,
                    "pg_bas_send_message_verify",
                    required_proto="(Landroid/view/View;)V",
                )
                if attach_info:
                    up_sms_attach_sig = f"{attach_info[0]}{attach_info[1]}"
                elif _SIG_UPSMS_ATTACH in up_sms_sigs:
                    up_sms_attach_sig = _SIG_UPSMS_ATTACH
                found_up_sms = True

        if need_half_dialog:
            c_idx = p.find_class_index(_HALF_DIALOG_CLS)
            if c_idx != -1:
                half_dialog_sigs = _collect_methods(p, c_idx)
                found_half_dialog = True

        if need_avatar_dialog:
            a_cls, a_sigs = _find_avatar_dialog_class(p)
            if a_cls:
                avatar_dialog_cls = a_cls
                avatar_dialog_sigs = a_sigs
                found_avatar_dialog = True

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
                    
        if need_select_acc_dlg:
            s_cls, s_sigs = _find_select_account_dialog_class(p)
            if s_cls:
                select_acc_dlg_cls = s_cls
                select_acc_dlg_sigs = s_sigs
                found_select_acc_dlg = True

        if need_custom_dlg:
            c_idx = p.find_class_index(_CUSTOM_DIALOG_CLS)
            if c_idx != -1:
                custom_dlg_sigs = _collect_methods(p, c_idx)
                found_custom_dlg = True
                
        if need_login_help:
            c_idx = p.find_class_index(_LOGIN_HELP_CLS)
            if c_idx != -1:
                login_help_sigs = _collect_methods(p, c_idx)
                found_login_help = True
              
        if need_action_sheet:
           c_idx = p.find_class_index(_ACTION_SHEET_CLS)
           if c_idx != -1:
               action_sheet_sigs = _collect_methods(p, c_idx)
               found_action_sheet = True

        if (found_base and found_reg_base and found_reg_phone and found_gateway_reg
                and found_reg_nick_pwd and found_reg_failed and found_sms_first
                and found_sms_second and found_up_sms and found_half_dialog
                and found_avatar_dialog and found_login_act and found_qbase
                and found_frag_mgr and found_country_act and found_country_adapter
                and found_select_acc_dlg and found_custom_dlg and found_login_help and found_action_sheet):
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

    # 1. BaseLoginFragment (导流欢迎 / 账密 / 手机号 / 一键登录 / 快捷重登)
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

    # 1.5 RegisterNewBaseFragment 公共视图销毁兜底
    if _SIG_ON_DESTROY_VIEW in reg_base_sigs:
        rules.append({
            "name": f"自定义注册基类视图销毁 ({_REG_BASE_CLS}->onDestroyView)",
            "target_class": _REG_BASE_CLS,
            "target_method": _SIG_ON_DESTROY_VIEW,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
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

    # 3.1 RegisterNickAndPwdFragment (注册设置头像、昵称与密码页)
    if _SIG_ON_CREATE_VIEW in reg_nick_pwd_sigs:
        rules.append({
            "name": f"自定义注册头像昵称密码页挂载 ({_REG_NICK_PWD_CLS}->onCreateView)",
            "target_class": _REG_NICK_PWD_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    if _SIG_ON_RESUME in reg_nick_pwd_sigs:
        rules.append({
            "name": f"自定义注册头像昵称密码页恢复 ({_REG_NICK_PWD_CLS}->onResume)",
            "target_class": _REG_NICK_PWD_CLS,
            "target_method": _SIG_ON_RESUME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentResume(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if _SIG_ON_PAUSE in reg_nick_pwd_sigs:
        rules.append({
            "name": f"自定义注册头像昵称密码页暂停 ({_REG_NICK_PWD_CLS}->onPause)",
            "target_class": _REG_NICK_PWD_CLS,
            "target_method": _SIG_ON_PAUSE,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentPause(Ljava/lang/Object;)V
""",
        })

    if _SIG_ON_DESTROY in reg_nick_pwd_sigs:
        rules.append({
            "name": f"自定义注册头像昵称密码页销毁 ({_REG_NICK_PWD_CLS}->onDestroy)",
            "target_class": _REG_NICK_PWD_CLS,
            "target_method": _SIG_ON_DESTROY,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    # 3.2 RegisterFailedFragment (注册失败页)
    if _SIG_ON_CREATE_VIEW in reg_failed_sigs:
        rules.append({
            "name": f"自定义注册失败页挂载 ({_REG_FAILED_CLS}->onCreateView)",
            "target_class": _REG_FAILED_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    # 3.3 SmsVerifyFirstPageFragment (短信验证确认页)
    if _SIG_ON_CREATE_VIEW in sms_first_sigs:
        rules.append({
            "name": f"自定义短信确认页挂载 ({_SMS_FIRST_CLS}->onCreateView)",
            "target_class": _SMS_FIRST_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    if _SIG_ON_DETACH in sms_first_sigs:
        rules.append({
            "name": f"自定义短信确认页卸载 ({_SMS_FIRST_CLS}->onDetach)",
            "target_class": _SMS_FIRST_CLS,
            "target_method": _SIG_ON_DETACH,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    # 3.4 SmsVerifySecondPageFragment (短信验证码输入页)
    if _SIG_ON_CREATE_VIEW in sms_second_sigs:
        rules.append({
            "name": f"自定义短信验证码输入页挂载 ({_SMS_SECOND_CLS}->onCreateView)",
            "target_class": _SMS_SECOND_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    if _SIG_ON_RESUME in sms_second_sigs:
        rules.append({
            "name": f"自定义短信验证码输入页恢复 ({_SMS_SECOND_CLS}->onResume)",
            "target_class": _SMS_SECOND_CLS,
            "target_method": _SIG_ON_RESUME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentResume(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if _SIG_ON_DESTROY in sms_second_sigs:
        rules.append({
            "name": f"自定义短信验证码输入页销毁 ({_SMS_SECOND_CLS}->onDestroy)",
            "target_class": _SMS_SECOND_CLS,
            "target_method": _SIG_ON_DESTROY,
            "type": "INSERT_BEFORE",
            "smali": f"""
    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentDestroy(Ljava/lang/Object;)V
""",
        })

    if _SIG_ON_POST_THEME in sms_second_sigs:
        rules.append({
            "name": f"自定义短信验证码输入页主题联动 ({_SMS_SECOND_CLS}->onPostThemeChanged)",
            "target_class": _SMS_SECOND_CLS,
            "target_method": _SIG_ON_POST_THEME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentThemeChanged(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    # 3.5 RegisterSendUpSms (上行短信发送页 Activity)
    if up_sms_attach_sig:
        rules.append({
            "name": f"自定义上行短信发送页挂载 ({_REG_UP_SMS_ACT_CLS}->{up_sms_attach_sig})",
            "target_class": _REG_UP_SMS_ACT_CLS,
            "target_method": up_sms_attach_sig,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onRegisterSendUpSmsCreated(Landroid/app/Activity;)V\n"
                "    return-void"
            ),
        })

    if _SIG_UPSMS_RESUME in up_sms_sigs:
        rules.append({
            "name": f"自定义上行短信发送页热刷新 ({_REG_UP_SMS_ACT_CLS}->doOnResume)",
            "target_class": _REG_UP_SMS_ACT_CLS,
            "target_method": _SIG_UPSMS_RESUME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onRegisterSendUpSmsCreated(Landroid/app/Activity;)V\n"
                "    return-void"
            ),
        })
        
    # 3.6 LoginHelpFragment (账号问题帮助页，仅 9.3.85+ 存在)
    if _SIG_ON_CREATE_VIEW in login_help_sigs:
        rules.append({
            "name": f"自定义账号问题帮助页挂载 ({_LOGIN_HELP_CLS}->onCreateView)",
            "target_class": _LOGIN_HELP_CLS,
            "target_method": _SIG_ON_CREATE_VIEW,
            "type": "REGEX_REPLACE",
            "regex": _CREATE_VIEW_REGEX,
            "smali": _CREATE_VIEW_SMALI,
        })

    if _SIG_ON_RESUME in login_help_sigs:
        rules.append({
            "name": f"自定义账号问题帮助页恢复 ({_LOGIN_HELP_CLS}->onResume)",
            "target_class": _LOGIN_HELP_CLS,
            "target_method": _SIG_ON_RESUME,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onLoginFragmentResume(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    if _SIG_ON_DESTROY_VIEW in login_help_sigs:
        rules.append({
            "name": f"自定义账号问题帮助页销毁 ({_LOGIN_HELP_CLS}->onDestroyView)",
            "target_class": _LOGIN_HELP_CLS,
            "target_method": _SIG_ON_DESTROY_VIEW,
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

    # 4.1 RegisterAvatarSettingDialog (注册头像选择半屏弹窗)
    if avatar_dialog_cls and _SIG_SHOW_DIALOG in avatar_dialog_sigs:
        rules.append({
            "name": f"自定义注册头像选择弹窗 ({avatar_dialog_cls}->show)",
            "target_class": avatar_dialog_cls,
            "target_method": _SIG_SHOW_DIALOG,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onRegisterAvatarDialogShown(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })
        
        # 4.2 多账号选择半屏弹窗 (widget/cu)
    if select_acc_dlg_cls and _SIG_ON_CREATE_DIALOG in select_acc_dlg_sigs:
        rules.append({
            "name": f"自定义多账号选择弹窗 ({select_acc_dlg_cls}->onCreate)",
            "target_class": select_acc_dlg_cls,
            "target_method": _SIG_ON_CREATE_DIALOG,
            "type": "REGEX_REPLACE",
            "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
            "smali": (
                f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onSelectAccountDialogCreated(Ljava/lang/Object;)V\n"
                "    return-void"
            ),
        })

    # 4.3 全局标准确认/列表弹窗 (QQCustomDialog)
    if _SIG_SHOW_DIALOG in custom_dlg_sigs:
        rules.append({
            "name": f"自定义全局确认弹窗 ({_CUSTOM_DIALOG_CLS}->show)",
            "target_class": _CUSTOM_DIALOG_CLS,
            "target_method": _SIG_SHOW_DIALOG,
            "type": "REGEX_REPLACE",
            "regex": r"(invoke-super \{p0\}, L[^;]+;->show\(\)V)",
            "smali": (
                f"invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onCustomDialogShown(Ljava/lang/Object;)V\n\n"
                r"    \1"
            ),
        })
        
    # 4.4 全局 ActionSheet (含注册头像相册/拍照弹窗)
    if _SIG_ACTION_SHEET_PREPARE in action_sheet_sigs:
         rules.append({
             "name": f"自定义 ActionSheet 内容构建 ({_ACTION_SHEET_CLS}->prepareContentViews)",
             "target_class": _ACTION_SHEET_CLS,
             "target_method": _SIG_ACTION_SHEET_PREPARE,
             "type": "REGEX_REPLACE",
             "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
             "smali": (
                 f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onActionSheetPrepared(Ljava/lang/Object;)V\n"
                 "    return-void"
             ),
         })

    if _SIG_ACTION_SHEET_SHOW in action_sheet_sigs:
         rules.append({
             "name": f"自定义 ActionSheet 显示同步 ({_ACTION_SHEET_CLS}->show)",
             "target_class": _ACTION_SHEET_CLS,
             "target_method": _SIG_ACTION_SHEET_SHOW,
             "type": "REGEX_REPLACE",
             "regex": r"return-void(?=\s*(?:\.end\s+method|$))",
             "smali": (
                 f"    invoke-static/range {{p0 .. p0}}, {_MODULE_CLS}->onActionSheetPrepared(Ljava/lang/Object;)V\n"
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