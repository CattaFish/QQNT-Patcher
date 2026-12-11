# -*- coding: utf-8 -*-
"""
动态页直达 QQ 空间动态规则插件 (FeedPro 内嵌版)
核心架构：
1. 底栏入口与平板兼容：放行 QZoneApiProxyImpl->needShowQzoneFrame 与底栏业务开关中的平板分栏拦截
2. 启用新版 FeedPro：放行 QzoneFeedProABManager，避免在 Tab 模式/平板模式下回退到旧版 FeedX，完整支持“空友爱看”等新卡片
3. 内嵌 FeedPro 挂载与生命周期适配：在 QzoneFrame 中挂载 QzoneFriendFeedProFragment，补齐移除清理、点底栏回顶刷新、返回键分发与切出防强转
4. 内嵌 UI 适配：仅对内嵌实例隐藏左上角返回键、增加底栏 53dp 避让边距、屏蔽换肤自动退出宿主 Activity
5. 红点净化与热切换：过滤普通模式动态天书红点，并支持在 Zzz 设置中免重启即时生效
"""

from .parser import FastDexParser

RULE_ID = "direct_qzone"
RULE_NAME = "动态页直达空间"
RULE_DESC = "点击底部动态直接显示新版 QQ 空间，跳过动态二级页"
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

    feedpro_ab_marker = "isFeedPro isFriendFeedTabMode"
    feedpro_ab_cls = None
    feedpro_ab_method = None

    qzone_frame_cls = "Lcom/tencent/mobileqq/activity/leba/QzoneFrame;"
    concise_method = None
    new_frame_method = None
    init_frag_method = None
    ensure_removed_method = None
    tab_click_method = None
    back_pressed_method = None
    switch_out_method = None
    bridge_frag_method = None
    has_concise_field = True

    feedpro_title_part_cls = "Lcom/qzone/reborn/feedpro/part/QzoneFriendFeedProTitlePart;"
    title_init_method = None

    feedpro_base_frag_cls = "Lcom/qzone/reborn/feedpro/fragment/QzoneBaseFeedProFragment;"
    after_part_init_method = None

    feedpro_friend_frag_cls = "Lcom/qzone/reborn/feedpro/fragment/QzoneFriendFeedProFragment;"
    post_theme_method = None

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

        # 2. 动态嗅探底栏业务开关判定方法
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

        # 3. 动态嗅探 QzoneFeedProABManager (不硬编码混淆类名 g 与方法名 b)
        if not feedpro_ab_cls and feedpro_ab_marker.encode("utf-8") in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                candidates = p.find_classes_referencing_string_strictly(feedpro_ab_marker)
                for cls_name, cls_idx in candidates:
                    if "$" in cls_name:
                        continue
                    info = p.find_method_info_referencing_string(
                        cls_idx,
                        feedpro_ab_marker,
                        required_proto="()Z",
                        skip_static=True,
                    )
                    if info:
                        m_name, proto_desc, _, _ = info
                        feedpro_ab_cls = cls_name
                        feedpro_ab_method = f"{m_name}{proto_desc}"
                        break

        # 4. 嗅探 QzoneFrame 相关方法
        if (
            not concise_method
            or not new_frame_method
            or not init_frag_method
            or not ensure_removed_method
            or not tab_click_method
            or not back_pressed_method
            or not switch_out_method
        ) and b"com/tencent/mobileqq/activity/leba/QzoneFrame" in dex_bytes:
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
                        elif m_name == "initQzoneFrameFragment" and proto_desc == "()V":
                            init_frag_method = f"{m_name}{proto_desc}"
                        elif m_name == "ensureFragmentRemoved" and proto_desc == "()V":
                            ensure_removed_method = f"{m_name}{proto_desc}"
                        elif m_name == "onFrameTabClick" and proto_desc == "()V":
                            tab_click_method = f"{m_name}{proto_desc}"
                        elif m_name == "notifyBackPressed" and proto_desc == "()Z":
                            back_pressed_method = f"{m_name}{proto_desc}"
                        elif m_name == "onSwitchOutofQzone" and proto_desc == "()V":
                            switch_out_method = f"{m_name}{proto_desc}"
                        elif proto_desc == "(Lcom/tencent/mobileqq/activity/leba/QzoneFrame;)Landroidx/fragment/app/Fragment;":
                            bridge_frag_method = f"{m_name}{proto_desc}"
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

        # 5. 嗅探 FeedPro 标题栏与 Fragment 生命周期方法
        if not title_init_method and b"QzoneFriendFeedProTitlePart" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(feedpro_title_part_cls)
                if c_idx != -1:
                    for m_name, proto_desc, _, _, _ in p.get_class_methods(c_idx):
                        if m_name == "onInitView" and proto_desc == "(Landroid/view/View;)V":
                            title_init_method = f"{m_name}{proto_desc}"
                            break

        if not after_part_init_method and b"QzoneBaseFeedProFragment" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(feedpro_base_frag_cls)
                if c_idx != -1:
                    for m_name, proto_desc, _, _, _ in p.get_class_methods(c_idx):
                        if m_name == "onViewCreatedAfterPartInit" and proto_desc == "(Landroid/view/View;Landroid/os/Bundle;)V":
                            after_part_init_method = f"{m_name}{proto_desc}"
                            break

        if not post_theme_method and b"QzoneFriendFeedProFragment" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(feedpro_friend_frag_cls)
                if c_idx != -1:
                    for m_name, proto_desc, _, _, _ in p.get_class_methods(c_idx):
                        if m_name == "onPostThemeChanged" and proto_desc == "()V":
                            post_theme_method = f"{m_name}{proto_desc}"
                            break

        # 6. 动态嗅探底栏红点聚合方法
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

        # 7. 嗅探 LebaUIStyleSettingApiImpl 相关方法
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

        # 8. 动态嗅探 QQ 空间设置路由类与方法（兼容兜底）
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
            and feedpro_ab_cls
            and concise_method
            and new_frame_method
            and init_frag_method
            and ensure_removed_method
            and tab_click_method
            and back_pressed_method
            and switch_out_method
            and title_init_method
            and after_part_init_method
            and post_theme_method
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
    if not feedpro_ab_cls:
        feedpro_ab_cls = "Lcom/qzone/reborn/feedpro/utils/g;"
    if not feedpro_ab_method:
        feedpro_ab_method = "b()Z"
    if not concise_method:
        concise_method = "isNewQConciseFragment()Z"
    if not new_frame_method:
        new_frame_method = "isNewQZoneFrame(Lmqq/app/AppRuntime;)Z"
    if not init_frag_method:
        init_frag_method = "initQzoneFrameFragment()V"
    if not ensure_removed_method:
        ensure_removed_method = "ensureFragmentRemoved()V"
    if not tab_click_method:
        tab_click_method = "onFrameTabClick()V"
    if not back_pressed_method:
        back_pressed_method = "notifyBackPressed()Z"
    if not switch_out_method:
        switch_out_method = "onSwitchOutofQzone()V"
    if not title_init_method:
        title_init_method = "onInitView(Landroid/view/View;)V"
    if not after_part_init_method:
        after_part_init_method = "onViewCreatedAfterPartInit(Landroid/view/View;Landroid/os/Bundle;)V"
    if not post_theme_method:
        post_theme_method = "onPostThemeChanged()V"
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
    if not bridge_frag_method:
        bridge_frag_method = "d(Lcom/tencent/mobileqq/activity/leba/QzoneFrame;)Landroidx/fragment/app/Fragment;"
    if not qzone_setting_cls:
        qzone_setting_cls = "Lcom/qzone/reborn/route/a;"
    if not qzone_setting_method:
        qzone_setting_method = "s"

    qzone_setting_java_cls = _dex_desc_to_java_name(qzone_setting_cls)

    # 规则 1：放行 QZoneApiProxyImpl->needShowQzoneFrame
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

    # 规则 2：放行底栏业务切换中的平板分栏拦截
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

    # 规则 3：启用新版 FeedPro 引擎（修复“空友爱看”内测提示与旧版 FeedX 卡片不兼容）
    rules.append({
        "name": f"启用新版空间 FeedPro 引擎 ({feedpro_ab_cls}->{feedpro_ab_method.split('(')[0]})",
        "target_class": feedpro_ab_cls,
        "target_method": feedpro_ab_method,
        "type": "INSERT_BEFORE",
        "smali": """
    const-string v0, "direct_qzone"
    invoke-static {v0}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_feedpro
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->markFeedProEnabled(Ljava/lang/Object;)V
    const/4 v0, 0x1
    return v0
    :cond_pass_direct_qzone_feedpro
""",
    })

    # 规则 4：规避 QzoneFrame 超级 QQ 秀分支
    sput_concise_line = (
        "    sput-boolean v0, Lcom/tencent/mobileqq/activity/leba/QzoneFrame;->mIsNewConciseQzoneFrame:Z\n"
        if has_concise_field
        else ""
    )
    rules.append({
        "name": f"关闭旧版 ZPlan 空间分支 ({qzone_frame_cls}->{concise_method.split('(')[0]})",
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

    # 规则 5：同步静态判定 QzoneFrame->isNewQZoneFrame
    rules.append({
        "name": f"同步空间分支静态判定 ({qzone_frame_cls}->{new_frame_method.split('(')[0]})",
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

    # 规则 6：在 QzoneFrame 中挂载新版 QzoneFriendFeedProFragment
    rules.append({
        "name": f"QzoneFrame 内嵌新版 FeedPro ({qzone_frame_cls}->{init_frag_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": init_frag_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->tryInitFeedProInQzoneFrame(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_init_pro
    return-void
    :cond_pass_direct_qzone_init_pro
""",
    })

    # 规则 7：销毁/重建 QzoneFrame 时同步清理内嵌 FeedPro Fragment
    rules.append({
        "name": f"清理内嵌 FeedPro Fragment ({qzone_frame_cls}->{ensure_removed_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": ensure_removed_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->cleanupEmbeddedFeedProFragment(Ljava/lang/Object;)V
""",
    })

    # 规则 8：再次点击底部“动态”Tab 时触发 FeedPro 回顶刷新
    rules.append({
        "name": f"支持点击底栏刷新 FeedPro ({qzone_frame_cls}->{tab_click_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": tab_click_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->onQzoneFrameTabClick(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_tab_click
    return-void
    :cond_pass_direct_qzone_tab_click
""",
    })

    # 规则 9：将返回键事件安全转发给内嵌 FeedPro（如关闭评论/分享浮层）
    rules.append({
        "name": f"转发返回键事件给内嵌 FeedPro ({qzone_frame_cls}->{back_pressed_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": back_pressed_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->handleQzoneFrameBackPressed(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_back
    const/4 v0, 0x1
    return v0
    :cond_pass_direct_qzone_back
""",
    })

    # 规则 10：防护 QzoneFrame->onSwitchOutofQzone 对 QzoneFragmentImpl 的无检查强转
    rules.append({
        "name": f"防护切出空间强转异常 ({qzone_frame_cls}->{switch_out_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": switch_out_method,
        "type": "REGEX_REPLACE",
        "regex": r"check-cast\s+([vp]\d+),\s*Lcooperation/qzone/api/QzoneFragmentImpl;\s+(?:\.line\s+\d+\s+)?invoke-interface\s+\{\1\},\s*Lcooperation/qzone/api/QzoneFragmentImpl;->onSwitchOutofQzone\(\)V",
        "smali": r"    invoke-static {\1}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->safeSwitchOutofQzone(Ljava/lang/Object;)V",
    })
    
    # 规则 10b：防护 QzoneFrame$a 等内部类通过桥接方法读取 mFragment 后强转 QzoneFragmentImpl
    rules.append({
        "name": f"防护内部广播接收器强转异常 ({qzone_frame_cls}->{bridge_frag_method.split('(')[0]})",
        "target_class": qzone_frame_cls,
        "target_method": bridge_frag_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->isQzoneFrameHostingFeedPro(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_bridge_frag
    const/4 v0, 0x0
    return-object v0
    :cond_pass_direct_qzone_bridge_frag
""",
    })
    
    # 规则 11：仅对内嵌 FeedPro 实例隐藏左上角返回按钮
    rules.append({
        "name": f"隐藏内嵌 FeedPro 左上角返回键 ({feedpro_title_part_cls}->{title_init_method.split('(')[0]})",
        "target_class": feedpro_title_part_cls,
        "target_method": title_init_method,
        "type": "REGEX_REPLACE",
        "regex": r"(invoke-virtual\s+\{([vp]\d+)\},\s*Lcom/qzone/reborn/feedpro/widget/QzoneFriendFeedProTitle;->[a-zA-Z0-9_$]+\(\)Lcom/qzone/reborn/feedpro/widget/title/QzoneFeedProTitleBtnV2;)",
        "smali": r"""\1
    invoke-static {p0, \2}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->onFeedProTitleInitialized(Ljava/lang/Object;Ljava/lang/Object;)V""",
    })

    # 规则 12：仅对内嵌 FeedPro 实例增加底部 53dp 边距避让导航栏
    rules.append({
        "name": f"内嵌 FeedPro 底部导航栏避让 ({feedpro_base_frag_cls}->{after_part_init_method.split('(')[0]})",
        "target_class": feedpro_base_frag_cls,
        "target_method": after_part_init_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    move-object/16 v1, p1
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->onFeedProViewCreated(Ljava/lang/Object;Landroid/view/View;)V
""",
    })

    # 规则 13：拦截内嵌 FeedPro 换肤时调用 Activity.onBackPressed 退出主界面
    rules.append({
        "name": f"防护内嵌 FeedPro 换肤误退主界面 ({feedpro_friend_frag_cls}->{post_theme_method.split('(')[0]})",
        "target_class": feedpro_friend_frag_cls,
        "target_method": post_theme_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/DirectQzoneModule;->isEmbeddedFeedProFragment(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_direct_qzone_pro_theme
    return-void
    :cond_pass_direct_qzone_pro_theme
""",
    })

    # 规则 14：底栏红点纯净过滤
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

    # 规则 15：捕获主界面 FrameFragment 弱引用用于免重启热刷新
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

    # 规则 16：同步底栏空间 Frame 实际挂载状态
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

    # 规则 17：兜底重定向旧版样式设置入口至 QQ 空间设置页
    rules.append({
        "name": f"兜底重定向空间设置入口 ({style_api_cls}->{open_style_method.split('(')[0]} -> {qzone_setting_cls}->{qzone_setting_method})",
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