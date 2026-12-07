# -*- coding: utf-8 -*-
"""
表情允许保存到手机动态规则插件
覆盖：
1. 新版分享面板：向表情场景 SharePanelSceneData 注入 save_to_phone 并在 show() 前放行可见性
2. 旧版分享面板：补充 0x27 (保存到手机) 菜单项，覆盖普通表情与商城大表情
3. 保存执行层：拦截 AIOEmotionFMMoreActionPart / AIOEmotionFragment 点击菜单(0x27)与 0X8009983 保存入口，统一接管普通消息表情、收藏预览表情与商城大表情保存到相册
4. 隐藏下载开关：放行 EmotionSwitchHelper、收藏表情管理页批量下载与权限检查、聊天记录表情多选下载
5. 收藏表情批量保存接管：替换已失效的 MultiEmotionSaveManager 写盘逻辑，支持漫游收藏与商城表情保存至相册
"""

from .parser import FastDexParser

RULE_ID = "emotion_save"
RULE_NAME = "表情允许保存到手机"
RULE_DESC = "为聊天、频道、收藏及聊天记录中的各类表情显示保存到手机选项，支持商城大表情保存"
RULE_ALIASES = ["emotion_save", "save_emotion", "表情保存", "保存表情", "表情下载"]
RULE_ENABLED = True

_DISABLE_SWITCH_KEY = "emotion_download_disable_8980_887036489"
_MODULE_CLASS = "Lcom/tencent/qqnt/patch/modules/chat/EmotionSaveModule;"


def _find_first_method_by_str(
    dex_data_dict,
    marker_str,
    pkg_filter=None,
    required_proto=None,
    exclude_inner=True,
    use_exclude=True,
    cls_filter=None,
):
    """按特征字符串动态定位 (cls_name, method_sig)"""
    marker_bytes = marker_str.encode("utf-8")
    for _, dex_bytes in dex_data_dict.items():
        if marker_bytes not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        candidates = (
            p.find_classes_referencing_string_strictly(marker_str)
            if use_exclude
            else p.find_classes_referencing_string_strictly(marker_str, exclude=())
        )
        for cls_name, cls_idx in candidates:
            if pkg_filter and pkg_filter not in cls_name:
                continue
            if cls_filter and not cls_filter(cls_name):
                continue
            if exclude_inner and "$" in cls_name:
                continue
            m_sig = p.find_method_referencing_string(
                cls_idx, marker_str, required_proto=required_proto
            )
            if m_sig:
                return cls_name, m_sig
    return None, None


def build_emotion_save_rules(dex_data_dict):
    rules = []

    # =========================================================================
    # 1. 新版分享面板场景配置 (SharePanelSceneData.<init>)：注入 save_to_phone 按钮
    # =========================================================================
    scene_cls = None
    scene_ctor = None
    scene_proto = "(Ljava/lang/String;Lcom/tencent/mobileqq/sharepanel/ShareAtomType;Ljava/util/List;Ljava/util/List;)V"
    for _, dex_bytes in dex_data_dict.items():
        if b"SharePanelSceneData(sceneId=" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_string_strictly("SharePanelSceneData(sceneId="):
            if "sharepanel/config/" not in cls_name:
                continue
            for m_name, proto_desc, is_virt, code_off, access_flags in p.get_class_methods(cls_idx):
                if m_name == "<init>" and proto_desc == scene_proto:
                    scene_cls = cls_name
                    scene_ctor = f"{m_name}{proto_desc}"
                    break
            if scene_cls:
                break
        if scene_cls:
            break

    if scene_cls and scene_ctor:
        rules.append({
            "name": f"新版分享面板表情场景注入保存按钮 ({scene_cls}-><init>)",
            "target_class": scene_cls,
            "target_method": scene_ctor,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p1
    move-object/16 v1, p4
    invoke-static {{v0, v1}}, {_MODULE_CLASS}->injectSaveActionToScene(Ljava/lang/String;Ljava/util/List;)Ljava/util/List;
    move-result-object p4
"""
        })

    # =========================================================================
    # 2. 新版分享面板展示前放行 save_to_phone 可见性 (解除 panel.a0(false) 屏蔽)
    #    同时覆盖 AIOEmotionFMMoreActionPart (bg) 与 AIOEmotionFragment
    # =========================================================================
    panel_show_targets = [
        ("AIOEmotionFMMoreActionPart", "readShowNewSharePanel, sceneId: "),
        ("AIOEmotionFragment", "realShowNewSharePanel, sceneId: "),
    ]
    for label, marker in panel_show_targets:
        cls_name, m_sig = _find_first_method_by_str(
            dex_data_dict, marker, pkg_filter="com/tencent/mobileqq/emotionintegrate/"
        )
        if cls_name and m_sig:
            rules.append({
                "name": f"新版分享面板放行保存按钮可见性 ({label}->{m_sig.split('(')[0]})",
                "target_class": cls_name,
                "target_method": m_sig,
                "type": "REGEX_REPLACE",
                "regex": r"invoke-interface\s+\{([vp]\d+)\},\s*(Lcom/tencent/mobileqq/sharepanel/[a-zA-Z0-9_$]+;)->show\(\)V",
                "smali": (
                    f"    invoke-static {{\\1}}, {_MODULE_CLASS}->onBeforeShowNewSharePanel(Ljava/lang/Object;)V\n"
                    r"    invoke-interface {\1}, \2->show()V"
                )
            })

    # =========================================================================
    # 3. 旧版分享面板 (ShareActionSheet)：覆盖普通表情与商城大表情补齐 0x27 保存项
    # =========================================================================
    legacy_sheet_targets = set()
    for _, dex_bytes in dex_data_dict.items():
        if b"emote_detail_market_face" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_string_strictly("emote_detail_market_face"):
            if "com/tencent/mobileqq/emotionintegrate/" not in cls_name or "$" in cls_name:
                continue
            m_sig = p.find_method_referencing_string(cls_idx, "emote_detail_market_face", required_proto="()V")
            if m_sig:
                legacy_sheet_targets.add((cls_name, m_sig))

    for cls_name, m_sig in sorted(legacy_sheet_targets):
        rules.append({
            "name": f"旧版分享面板补齐保存菜单项 ({cls_name}->{m_sig.split('(')[0]})",
            "target_class": cls_name,
            "target_method": m_sig,
            "type": "REGEX_REPLACE",
            "regex": r"invoke-interface\s+\{([vp]\d+),\s*([vp]\d+),\s*([vp]\d+)\},\s*Lcom/tencent/mobileqq/widget/share/ShareActionSheet;->setActionSheetItems\(Ljava/util/List;Ljava/util/List;\)V",
            "smali": (
                f"    invoke-static {{\\3}}, {_MODULE_CLASS}->ensureLegacySaveAction(Ljava/util/List;)V\n"
                r"    invoke-interface {\1, \2, \3}, Lcom/tencent/mobileqq/widget/share/ShareActionSheet;->setActionSheetItems(Ljava/util/List;Ljava/util/List;)V"
            )
        })

    # =========================================================================
    # 4. 保存动作执行层：
    #    4a. 拦截预览菜单点击 0x27 (handleClickMenuItem)：接管收藏表情预览 (FavEmoticonPreviewData)
    #        及聊天消息表情 (MessageForPic / MessageForMarketFace)，绕过 instanceof 与 WRITE_EXTERNAL_STORAGE 拦截
    #    4b. 兜底拦截 0X8009983 保存方法，杜绝回落 QQ 原生 AIOGalleryUtils 导致提示保存失败
    # =========================================================================
    menu_click_targets = set()
    menu_click_proto = "(ILcom/tencent/mobileqq/utils/ShareActionSheetBuilder$ActionSheetItem;)V"
    for _, dex_bytes in dex_data_dict.items():
        if b"handleClickMenuItem, action:" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_string_strictly(
            "handleClickMenuItem, action:", exclude=()
        ):
            if "com/tencent/mobileqq/emotionintegrate/" not in cls_name or "$" in cls_name:
                continue
            m_sig = p.find_method_referencing_string(
                cls_idx, "handleClickMenuItem, action:", required_proto=menu_click_proto
            )
            if m_sig:
                menu_click_targets.add((cls_name, m_sig))

    for cls_name, m_sig in sorted(menu_click_targets):
        rules.append({
            "name": f"接管预览页保存到手机点击 ({cls_name}->{m_sig.split('(')[0]})",
            "target_class": cls_name,
            "target_method": m_sig,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p0
    move/16 v1, p1
    move-object/16 v2, p2
    invoke-static {{v0, v1, v2}}, {_MODULE_CLASS}->handlePreviewMenuSave(Ljava/lang/Object;ILjava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_menu_save
    return-void
    :cond_pass_orig_menu_save
"""
        })

    save_exec_targets = set()
    save_proto = "(Lcom/tencent/mobileqq/data/MessageRecord;)V"
    for _, dex_bytes in dex_data_dict.items():
        if b"0X8009983" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_string_strictly("0X8009983"):
            if "com/tencent/mobileqq/emotionintegrate/" not in cls_name or "$" in cls_name:
                continue
            m_sig = p.find_method_referencing_string(cls_idx, "0X8009983", required_proto=save_proto)
            if m_sig:
                save_exec_targets.add((cls_name, m_sig))

    for cls_name, m_sig in sorted(save_exec_targets):
        rules.append({
            "name": f"接管表情保存执行入口 ({cls_name}->{m_sig.split('(')[0]})",
            "target_class": cls_name,
            "target_method": m_sig,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p0
    move-object/16 v1, p1
    invoke-static {{v0, v1}}, {_MODULE_CLASS}->handleSpecialEmotionSave(Ljava/lang/Object;Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_emotion_save
    return-void
    :cond_pass_orig_emotion_save
"""
        })

    # =========================================================================
    # 5. 解锁隐藏下载开关 (emotion_download_disable_8980_887036489)
    #    采用单行原位指令替换，避免受 .line / .local 调试信息干扰
    # =========================================================================
    sw_cls, sw_method = _find_first_method_by_str(
        dex_data_dict,
        _DISABLE_SWITCH_KEY,
        pkg_filter="com/tencent/mobileqq/emotionintegrate/",
        required_proto="()Z",
    )
    if sw_cls and sw_method:
        rules.append({
            "name": f"解除表情下载禁用开关 ({sw_cls}->{sw_method.split('(')[0]})",
            "target_class": sw_cls,
            "target_method": sw_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    const-string v0, "{RULE_ID}"
    invoke-static {{v0}}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_emo_disable_sw
    const/4 v0, 0x0
    return v0
    :cond_pass_emo_disable_sw
"""
        })

    fav_cls, fav_method = _find_first_method_by_str(
        dex_data_dict,
        _DISABLE_SWITCH_KEY,
        pkg_filter="com/tencent/mobileqq/emosm/",
    )
    if fav_cls and fav_method:
        rules.append({
            "name": f"解锁收藏表情管理页下载按钮 ({fav_cls}->{fav_method.split('(')[0]})",
            "target_class": fav_cls,
            "target_method": fav_method,
            "type": "REGEX_REPLACE",
            "regex": (
                r"invoke-interface\s+\{([vp]\d+),\s*([vp]\d+),\s*([vp]\d+)\},\s*"
                r"Lcom/tencent/mobileqq/activity/api/IUnitedConfig;->isSwitchOn\(Ljava/lang/String;Ljava/lang/Boolean;\)Ljava/lang/Boolean;"
            ),
            "smali": (
                r"    invoke-static {\1, \2, \3}, "
                f"{_MODULE_CLASS}->filterUnitedConfigSwitch(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Boolean;)Ljava/lang/Boolean;"
            )
        })

    hist_cls, hist_method = _find_first_method_by_str(
        dex_data_dict,
        _DISABLE_SWITCH_KEY,
        pkg_filter="com/tencent/qqnt/chathistory/",
        use_exclude=False,
    )
    if hist_cls and hist_method:
        rules.append({
            "name": f"解锁聊天记录表情底栏下载按钮 ({hist_cls}->{hist_method.split('(')[0]})",
            "target_class": hist_cls,
            "target_method": hist_method,
            "type": "REGEX_REPLACE",
            "regex": (
                r"invoke-virtual\s+\{([vp]\d+),\s*([vp]\d+),\s*([vp]\d+)\},\s*"
                r"Lcom/tencent/qqnt/freesia_wrapper/FreesiaWrapperImpl;->isSwitchOn\(Ljava/lang/String;Z\)Z"
            ),
            "smali": (
                r"    invoke-static {\1, \2, \3}, "
                f"{_MODULE_CLASS}->filterFreesiaSwitch(Ljava/lang/Object;Ljava/lang/String;Z)Z"
            )
        })
        if "(Landroid/content/Context;Landroid/view/ViewGroup;ILjava/lang/String;Lcom/tencent/qqnt/chathistory/ui/widget/bottomBar/BottomBarType;" in hist_method:
            rules.append({
                "name": f"解锁聊天记录频道表情底栏下载按钮 ({hist_cls}->{hist_method.split('(')[0]})",
                "target_class": hist_cls,
                "target_method": hist_method,
                "type": "INSERT_BEFORE",
                "smali": f"""
    move-object/16 v0, p2
    move/16 v1, p3
    move-object/16 v2, p5
    invoke-static {{v0, v1, v2}}, {_MODULE_CLASS}->onHistoryBottomBarInit(Landroid/view/ViewGroup;ILjava/lang/Object;)V
"""
            })

    # =========================================================================
    # 6. 接管收藏表情管理页下载权限与批量保存 (MultiEmotionSaveManager)，适配分区存储与商城/漫游收藏
    # =========================================================================
    fav_perm_cls, fav_perm_method = _find_first_method_by_str(
        dex_data_dict,
        "FavEmosmViewPage",
        pkg_filter="com/tencent/mobileqq/emosm/",
        required_proto="()Z",
        exclude_inner=False,
        use_exclude=False,
        cls_filter=lambda c: "$" in c,
    )
    if fav_perm_cls and fav_perm_method:
        rules.append({
            "name": f"放行收藏表情管理页分区存储写入检查 ({fav_perm_cls}->{fav_perm_method.split('(')[0]})",
            "target_class": fav_perm_cls,
            "target_method": fav_perm_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p0
    invoke-static {{v0}}, {_MODULE_CLASS}->shouldBypassFavWritePermission(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_fav_perm
    const/4 v0, 0x1
    return v0
    :cond_pass_orig_fav_perm
"""
        })

    fav_mgr_cls, fav_mgr_method = _find_first_method_by_str(
        dex_data_dict,
        "saveMultiRichMedialFile emoSaveReqList count is :",
        pkg_filter="com/tencent/mobileqq/emosm/",
        required_proto="(Ljava/util/List;)V",
    )
    if fav_mgr_cls and fav_mgr_method:
        rules.append({
            "name": f"接管收藏表情管理页批量保存到相册 ({fav_mgr_cls}->{fav_mgr_method.split('(')[0]})",
            "target_class": fav_mgr_cls,
            "target_method": fav_mgr_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p0
    move-object/16 v1, p1
    invoke-static {{v0, v1}}, {_MODULE_CLASS}->handleFavBatchSave(Ljava/lang/Object;Ljava/util/List;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_fav_batch_save
    return-void
    :cond_pass_orig_fav_batch_save
"""
        })

    # =========================================================================
    # 7. 接管聊天记录表情多选批量保存 (ChatHistoryStickerAdapter)，适配商城大表情/频道/单帧静态GIF转PNG
    # =========================================================================
    hist_sticker_cls, hist_sticker_method = _find_first_method_by_str(
        dex_data_dict,
        "itemModelList",
        pkg_filter="com/tencent/qqnt/chathistory/",
        required_proto="(Landroid/app/Activity;Landroid/content/Context;Ljava/util/List;)V",
        use_exclude=False,
        cls_filter=lambda c: "sticker" in c.lower(),
    )
    if hist_sticker_cls and hist_sticker_method:
        rules.append({
            "name": f"接管聊天记录表情多选批量保存到相册 ({hist_sticker_cls}->{hist_sticker_method.split('(')[0]})",
            "target_class": hist_sticker_cls,
            "target_method": hist_sticker_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p1
    move-object/16 v1, p2
    move-object/16 v2, p3
    invoke-static {{v0, v1, v2}}, {_MODULE_CLASS}->handleHistoryStickerBatchSave(Landroid/app/Activity;Landroid/content/Context;Ljava/util/List;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_hist_sticker_save
    return-void
    :cond_pass_orig_hist_sticker_save
"""
        })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_emotion_save_rules(dex_data_dict)