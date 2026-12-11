# -*- coding: utf-8 -*-
"""
动态页直达 QQ 空间动态规则插件
采用六层协同注入架构：
1. 总开关放行：在 QZoneApiProxyImpl->needShowQzoneFrame 入口放行，兼容普通模式与平板/强制平板模式
2. 业务开关放行：动态定位底栏 QZONE/LEBA 切换判定方法，在开启本模块时解除平板分栏模式拦截
3. 锁定纯净空间流：阻止 QzoneFrame 在普通模式下切入带超级 QQ 秀与动态横栏的 ZPlan 分支，始终加载纯净 FeedX 内嵌页
4. 底栏红点净化：动态定位红点聚合逻辑，避免普通模式下游戏中心/小游戏等天书红点污染底部“动态”Tab
5. 设置入口重定向：拦截旧版“样式选择”弹窗入口，路由至真正的 QQ 空间设置页
6. 热切换支撑：捕获主界面 FrameFragment 弱引用与底栏实际挂载态，支持在 Zzz 设置中免重启即时生效
"""

from .parser import FastDexParser

RULE_ID = "direct_qzone"
RULE_NAME = "动态页直达空间"
RULE_DESC = "点击底部动态直接显示 QQ 空间，跳过动态二级页"
RULE_ALIASES = [
    "direct_qzone",
    "qzone_tab",
    "leba_qzone",
    "直达空间",
    "动态直达空间",
    "空间直达",
    "动态页直达空间",
]
RULE_ENABLED = True


def _dex_desc_to_java_name(dex_desc: str) -> str:
    if dex_desc.startswith("L") and dex_desc.endswith(";"):
        return dex_desc[1:-1].replace("/", ".")
    return dex_desc.replace("/", ".")


def build_direct_qzone_rules(dex_data_dict):
    rules = []

    qzone_proxy_cls = "Lcom/tencent/qzonehub/api/impl/QZoneApiProxyImpl;"
    need_show_method = None

    tab_switch_marker = "FrameControllerInjectImpl.isNeedShowQzoneFrame"
    tab_switch_cls = None
    tab_switch_method = None

    qzone_frame_cls = "Lcom/tencent/mobileqq/activity/leba/QzoneFrame;"
    concise_method = None
    new_frame_method = None
    has_concise_field = True

    red_dot_marker = "isOnlyShowQzone isShowOldQZoneFrame"
    red_dot_cls = None
    red_dot_method = None

    style_api_cls = "Lcom/tencent/mobileqq/leba/impl/LebaUIStyleSettingApiImpl;"
    set_ff_method = None
    set_need_show_method = None
    open_style_method = None

    qzone_setting_marker = "QzoneSettingMainPage"
    qzone_setting_cls = None
    qzone_setting_method = None

    for _, dex_bytes in dex_data_dict.items():
        # 1. 嗅探 QZoneApiProxyImpl->needShowQzoneFrame
        if not need_show_method and b"QZoneApiProxyImpl" in dex_bytes and b"needShowQzoneFrame" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(qzone_proxy_cls)
                if c_idx != -1:
                    for m_name, proto_desc, _, _, _ in p.get_class_methods(c_idx):
                        if m_name == "needShowQzoneFrame" and proto_desc == "(Landroid/content/Context;Lmqq/app/AppRuntime;)Z":
                            need_show_method = f"{m_name}{proto_desc}"
                            break

        # 2. 动态嗅探 QZONE/LEBA 底栏业务开关判定方法 (不硬编码混淆类名 r 与方法名 r)
        if not tab_switch_cls and tab_switch_marker.encode("utf-8") in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                candidates = p.find_classes_referencing_string_strictly(tab_switch_marker)
                for cls_name, cls_idx in candidates:
                    if "$" in cls_name:
                        continue
                    info = p.find_method_info_referencing_string(cls_idx, tab_switch_marker)
                    if info:
                        m_name, proto_desc, _, _ = info
                        if proto_desc.endswith(")V"):
                            tab_switch_cls = cls_name
                            tab_switch_method = f"{m_name}{proto_desc}"
                            break

        # 3. 嗅探 QzoneFrame->isNewQConciseFragment 与 isNewQZoneFrame
        if (not concise_method or not new_frame_method) and b"com/tencent/mobileqq/activity/leba/QzoneFrame" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(qzone_frame_cls)
                if c_idx != -1:
                    has_concise_field = p.find_string_id("mIsNewConciseQzoneFrame") != -1
                    for m_name, proto_desc, _, _, _ in p.get_class_methods(c_idx):
                        if m_name == "isNewQConciseFragment" and proto_desc == "()Z":
                            concise_method = f"{m_name}{proto_desc}"
                        elif m_name == "isNewQZoneFrame" and proto_desc == "(Lmqq/app/AppRuntime;)Z":
                            new_frame_method = f"{m_name}{proto_desc}"
                    if not concise_method:
                        concise_method = p.find_method_referencing_string(
                            c_idx,
                            "exp_shouq_dongtai_jianjie_B",
                            required_proto="()Z",
                            skip_static=True,
                        )
                    if not new_frame_method:
                        new_frame_method = p.find_method_referencing_string(
                            c_idx,
                            "exp_shouq_dongtai_jianjie_B",
                            required_proto="(Lmqq/app/AppRuntime;)Z",
                        )

        # 4. 动态嗅探底栏红点聚合方法 (不硬编码混淆类名 f 与方法名 a)
        if not red_dot_cls and red_dot_marker.encode("utf-8") in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                candidates = p.find_classes_referencing_string_strictly(red_dot_marker)
                for cls_name, cls_idx in candidates:
                    if "$" in cls_name:
                        continue
                    info = p.find_method_info_referencing_string(cls_idx, red_dot_marker)
                    if info:
                        m_name, proto_desc, _, _ = info
                        if proto_desc.endswith("RedTypeInfo;"):
                            red_dot_cls = cls_name
                            red_dot_method = f"{m_name}{proto_desc}"
                            break

        # 5. 嗅探 LebaUIStyleSettingApiImpl 相关方法
        if (not set_ff_method or not set_need_show_method or not open_style_method) and b"LebaUIStyleSettingApiImpl" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(style_api_cls)
                if c_idx != -1:
                    for m_name, proto_desc, _, _, _ in p.get_class_methods(c_idx):
                        if m_name == "setFrameFragment" and proto_desc == "(Lcom/tencent/mobileqq/app/FrameFragment;)V":
                            set_ff_method = f"{m_name}{proto_desc}"
                        elif m_name == "setNeedShowQZoneFrame" and proto_desc == "(Z)V":
                            set_need_show_method = f"{m_name}{proto_desc}"
                        elif m_name == "openStyleSetting" and proto_desc == "(Lcom/tencent/mobileqq/app/QBaseActivity;)V":
                            open_style_method = f"{m_name}{proto_desc}"

        # 6. 动态嗅探 QQ 空间设置路由类与方法 (不硬编码混淆类名 a 与方法名 s)
        if not qzone_setting_cls and qzone_setting_marker.encode("utf-8") in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                candidates = p.find_classes_referencing_string_strictly(qzone_setting_marker)
                for cls_name, cls_idx in candidates:
                    if "$" in cls_name:
                        continue
                    info = p.find_method_info_referencing_string(
                        cls_idx,
                        qzone_setting_marker,
                        required_proto="(Landroid/content/Context;J)V",
                        skip_static=True,
                    )
                    if info:
                        m_name, _, _, _ = info
                        qzone_setting_cls = cls_name
                        qzone_setting_method = m_name
                        break

        if (
            need_show_method
            and tab_switch_cls
            and concise_method
            and new_frame_method
            and red_dot_cls
            and set_ff_method
            and set_need_show_method
            and open_style_method
            and qzone_setting_cls
        ):
            break

    # 兜底签名
    if not need_show_method:
        need_show_method = "needShowQzoneFrame(Landroid/content/Context;Lmqq/app/AppRuntime;)Z"
    if not tab_switch_cls:
        tab_switch_cls = "Lcom/tencent/mobileqq/activity/framebusiness/r;"
    if not tab_switch_method:
        tab_switch_method = "r(Lcom/tencent/mobileqq/activity/home/impl/d;)V"
    if not concise_method:
        concise_method = "isNewQConciseFragment()Z"
    if not new_frame_method:
        new_frame_method = "isNewQZoneFrame(Lmqq/app/AppRuntime;)Z"
    if not red_dot_cls:
        red_dot_cls = "Lcom/tencent/mobileqq/activity/main/f;"
    if not red_dot_method:
        red_dot_method = "a(Lcom/tencent/mobileqq/activity/main/f;I)Lcom/tencent/mobileqq/tianshu/pb/BusinessInfoCheckUpdate$RedTypeInfo;"
    if not set_ff_method:
        set_ff_method = "setFrameFragment(Lcom/tencent/mobileqq/app/FrameFragment;)V"
    if not set_need_show_method:
        set_need_show_method = "setNeedShowQZoneFrame(Z)V"
    if not open_style_method:
        open_style_method = "openStyleSetting(Lcom/tencent/mobileqq/app/QBaseActivity;)V"
    if not qzone_setting_cls:
        qzone_setting_cls = "Lcom/qzone/reborn/route/a;"
    if not qzone_setting_method:
        qzone_setting_method = "s"

    qzone_setting_java_cls = _dex_desc_to_java_name(qzone_setting_cls)

    # 规则 1：放行 QZoneApiProxyImpl->needShowQzoneFrame（兼容普通模式与平板/强制平板模式）
    rules.append({
        "name": f"动态页直达空间总开关放行 ({qzone_proxy_cls}->{need_show_method.split('(')[0]})",
        "target_class": qzone_proxy_cls,
        "target_method": need_show_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    move-object/16 v1, p2
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->shouldForceShowQzoneFrame(Ljava/lang/Object;Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_proxy
    const/4 v0, 0x1
    return v0
    :cond_pass_direct_qzone_proxy
""",
    })

    # 规则 2：放行底栏业务切换中的平板分栏拦截（兼容平板与强制平板模式）
    rules.append({
        "name": f"放行底栏空间开关平板拦截 ({tab_switch_cls}->{tab_switch_method.split('(')[0]})",
        "target_class": tab_switch_cls,
        "target_method": tab_switch_method,
        "type": "REGEX_REPLACE",
        "regex": r"(invoke-static\s+\{[vp]\d+\},\s*Lcom/tencent/common/config/AppSetting;->[a-zA-Z0-9_$]+\(Landroid/content/Context;\)Z\s+(?:\.line\s+\d+\s+)?move-result\s+([vp]\d+))",
        "smali": r"""\1
    invoke-static {\2}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->filterSplitViewBlock(Z)Z
    move-result \2""",
    })

    # 规则 3：锁定 QzoneFrame 走纯净 QZoneFeedXOldFrameFragment 分支，规避超级 QQ 秀与动态插件横栏
    sput_concise_line = (
        "    sput-boolean v0, Lcom/tencent/mobileqq/activity/leba/QzoneFrame;->mIsNewConciseQzoneFrame:Z\n"
        if has_concise_field
        else ""
    )
    rules.append({
        "name": f"锁定纯净空间内嵌页 ({qzone_frame_cls}->{concise_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": concise_method,
        "type": "INSERT_BEFORE",
        "smali": f"""
    const-string v0, "direct_qzone"
    invoke-static {{v0}}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_concise
    const/4 v0, 0x0
{sput_concise_line}    return v0
    :cond_pass_direct_qzone_concise
""",
    })

    # 规则 4：同步静态判定 QzoneFrame->isNewQZoneFrame
    rules.append({
        "name": f"同步纯净空间模式判定 ({qzone_frame_cls}->{new_frame_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": new_frame_method,
        "type": "INSERT_BEFORE",
        "smali": """
    const-string v0, "direct_qzone"
    invoke-static {v0}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_new_frame
    const/4 v0, 0x0
    return v0
    :cond_pass_direct_qzone_new_frame
""",
    })

    # 规则 5：底栏红点纯净过滤（仅显示 QQ 空间未读红点/数字，忽略游戏/小游戏等天书红点）
    rules.append({
        "name": f"过滤普通模式动态天书红点 ({red_dot_cls}->{red_dot_method.split('(')[0]})",
        "target_class": red_dot_cls,
        "target_method": red_dot_method,
        "type": "REGEX_REPLACE",
        "regex": r"invoke-interface\s+\{([vp]\d+),\s*([vp]\d+)\},\s*Lcom/tencent/mobileqq/leba/ILebaPlugin;->setIsOnlyShowQZone\(Z\)V",
        "smali": r"""    invoke-static {\2}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->overrideOnlyShowQzoneRedDot(Z)Z
    move-result \2
    invoke-interface {\1, \2}, Lcom/tencent/mobileqq/leba/ILebaPlugin;->setIsOnlyShowQZone(Z)V""",
    })

    # 规则 6：捕获主界面 FrameFragment 弱引用用于免重启热刷新
    rules.append({
        "name": f"捕获主界面 FrameFragment ({style_api_cls}->{set_ff_method.split('(')[0]})",
        "target_class": style_api_cls,
        "target_method": set_ff_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->onFrameFragmentAttached(Ljava/lang/Object;)V
""",
    })

    # 规则 7：同步底栏空间 Frame 实际挂载状态
    rules.append({
        "name": f"同步空间底栏挂载状态 ({style_api_cls}->{set_need_show_method.split('(')[0]})",
        "target_class": style_api_cls,
        "target_method": set_need_show_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->onQzoneFrameStateChanged(Z)V
""",
    })

    # 规则 8：将右上角废弃“样式选择”入口路由至真正的 QQ 空间设置页
    rules.append({
        "name": f"重定向空间设置入口 ({style_api_cls}->{open_style_method.split('(')[0]} -> {qzone_setting_cls}->{qzone_setting_method})",
        "target_class": style_api_cls,
        "target_method": open_style_method,
        "type": "INSERT_BEFORE",
        "smali": f"""
    move-object/16 v0, p1
    const-string v1, "{qzone_setting_java_cls}"
    const-string v2, "{qzone_setting_method}"
    invoke-static {{v0, v1, v2}}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->handleOpenStyleSetting(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_setting
    return-void
    :cond_pass_direct_qzone_setting
""",
    })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_direct_qzone_rules(dex_data_dict)