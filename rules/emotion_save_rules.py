# -*- coding: utf-8 -*-
"""
表情允许保存到手机动态规则插件
覆盖：
1. 新版分享面板：向表情场景 SharePanelSceneData 注入 save_to_phone 并在 show() 前放行可见性
2. 旧版分享面板：补充 0x27 (保存到手机) 菜单项，覆盖普通表情与商城大表情
3. 按钮显示与原生预览分流：聊天/频道单张表情预览走 QQ 原生保存逻辑；仅接管旧版收藏预览 (FavEmoticonPreviewData) 与新版收藏独立预览页 (ESFavoriteManagePreviewPart)
4. 隐藏下载开关：放行 EmotionSwitchHelper、收藏表情管理页批量下载与权限检查、聊天记录表情多选下载
5. 收藏表情批量保存接管：同时覆盖旧版 (emosm/z) 与新版 Kotlin 管理页 (esemoticonservice/manage) 的批量写盘与权限校验
6. 聊天记录表情多选下载接管：接管 ChatHistoryStickerAdapter 多选下载
"""

from .parser import FastDexParser
import re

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
    pkg_bytes = pkg_filter.encode("utf-8") if pkg_filter else None
    for _, dex_bytes in dex_data_dict.items():
        if marker_bytes not in dex_bytes:
            continue
        if pkg_bytes and pkg_bytes not in dex_bytes:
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
    # 4. 收藏表情单图预览接管 (仅接管 FavEmoticonPreviewData；聊天/频道普通预览走 QQ 原生逻辑)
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
            "name": f"接管收藏预览页保存到手机点击 ({cls_name}->{m_sig.split('(')[0]})",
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

    # 4a. 恢复新 Part 架构 (bg) 收藏单图预览右上角菜单按钮：直接插桩 ka()Z，避免跨行正则受 .line 干扰
    part_more_cls = None
    part_more_method = None
    for _, dex_bytes in dex_data_dict.items():
        if b"moreIcon" not in dex_bytes or b"com/tencent/mobileqq/emotionintegrate/aioemotionpart/" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_string_strictly("moreIcon", exclude=()):
            if "com/tencent/mobileqq/emotionintegrate/aioemotionpart/" not in cls_name or "$" in cls_name:
                continue
            if not p.find_method_referencing_string(cls_idx, "moreIcon", required_proto="(Landroid/view/View;)V"):
                continue
            bool_methods = [
                f"{m_name}{proto_desc}"
                for m_name, proto_desc, _, _, access_flags in p.get_class_methods(cls_idx)
                if proto_desc == "()Z" and (access_flags & 0x8) == 0
            ]
            if len(bool_methods) == 1:
                part_more_cls = cls_name
                part_more_method = bool_methods[0]
                break
        if part_more_cls:
            break

    if part_more_cls and part_more_method:
        rules.append({
            "name": f"恢复收藏单图预览右上角菜单按钮 ({part_more_cls}->{part_more_method.split('(')[0]})",
            "target_class": part_more_cls,
            "target_method": part_more_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p0
    const/4 v1, 0x0
    invoke-static {{v0, v1}}, {_MODULE_CLASS}->shouldShowPreviewMoreBtn(Ljava/lang/Object;Z)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_part_more
    const/4 v0, 0x1
    return v0
    :cond_pass_orig_part_more
"""
        })

    # 4b. 恢复老 Fragment 架构 (AIOEmotionFragment) 收藏单图预览右上角菜单按钮 (Zc()Z)
    #     必须限定类名以 /AIOEmotionFragment; 结尾，防止误命中 aioemotionpart/g->D9()Z (反向语义)
    frag_more_cls, frag_more_method = _find_first_method_by_str(
        dex_data_dict,
        "key_source",
        pkg_filter="com/tencent/mobileqq/emotionintegrate/",
        required_proto="()Z",
        use_exclude=False,
        cls_filter=lambda c: c.endswith("/AIOEmotionFragment;"),
    )
    if frag_more_cls and frag_more_method:
        rules.append({
            "name": f"恢复老版收藏单图预览右上角菜单按钮 ({frag_more_cls}->{frag_more_method.split('(')[0]})",
            "target_class": frag_more_cls,
            "target_method": frag_more_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p0
    const/4 v1, 0x0
    invoke-static {{v0, v1}}, {_MODULE_CLASS}->shouldShowPreviewMoreBtn(Ljava/lang/Object;Z)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_frag_more
    const/4 v0, 0x1
    return v0
    :cond_pass_orig_frag_more
"""
        })

    # 4c. 放行收藏数据源 (FavEmotionDataSource / ai->b()Z)，支持收藏预览页长按弹出菜单
    fav_ds_cls = None
    fav_ds_method = None
    fav_db_iface = "Lcom/tencent/mobileqq/emosm/api/IFavroamingDBManagerService;"
    for _, dex_bytes in dex_data_dict.items():
        if b"IFavroamingDBManagerService" not in dex_bytes or b"com/tencent/mobileqq/emotionintegrate/" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_type_strictly(fav_db_iface):
            if "com/tencent/mobileqq/emotionintegrate/" not in cls_name or "$" in cls_name:
                continue
            methods = p.get_class_methods(cls_idx)
            has_load_list = any(proto_desc == "(Z)Ljava/util/List;" for _, proto_desc, _, _, _ in methods)
            bool_methods = [
                f"{m_name}{proto_desc}"
                for m_name, proto_desc, _, _, access_flags in methods
                if proto_desc == "()Z" and (access_flags & 0x8) == 0
            ]
            if has_load_list and len(bool_methods) == 1:
                fav_ds_cls = cls_name
                fav_ds_method = bool_methods[0]
                break
        if fav_ds_cls:
            break

    if fav_ds_cls and fav_ds_method:
        rules.append({
            "name": f"放行收藏表情预览长按菜单 ({fav_ds_cls}->{fav_ds_method.split('(')[0]})",
            "target_class": fav_ds_cls,
            "target_method": fav_ds_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    const-string v0, "{RULE_ID}"
    invoke-static {{v0}}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_fav_ds_more
    const/4 v0, 0x1
    return v0
    :cond_pass_orig_fav_ds_more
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
    # 6b. 新版收藏表情管理与独立预览页 (9.3.95+ com/tencent/mobileqq/esemoticonservice/manage/)
    # =========================================================================
    es_perm_cls, es_perm_method = _find_first_method_by_str(
        dex_data_dict,
        "android.permission.WRITE_EXTERNAL_STORAGE",
        pkg_filter="com/tencent/mobileqq/esemoticonservice/manage/",
        required_proto="(Lkotlin/jvm/functions/Function0;)V",
    )
    if es_perm_cls and es_perm_method:
        rules.append({
            "name": f"放行新版收藏管理页存储权限检查 ({es_perm_cls}->{es_perm_method.split('(')[0]})",
            "target_class": es_perm_cls,
            "target_method": es_perm_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p1
    invoke-static {{v0}}, {_MODULE_CLASS}->tryBypassEsFavWritePermission(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_es_fav_perm
    return-void
    :cond_pass_orig_es_fav_perm
"""
        })

    es_save_cls = None
    es_save_method = None
    es_save_proto = "(Ljava/util/List;Lkotlin/jvm/functions/Function0;)V"
    for _, dex_bytes in dex_data_dict.items():
        if b"ESFavoriteManageSaveHelper" not in dex_bytes or b"esemoticonservice/manage/" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        for cls_name, cls_idx in p.find_classes_referencing_string_strictly("ESFavoriteManageSaveHelper"):
            if "com/tencent/mobileqq/esemoticonservice/manage/" not in cls_name or "$" in cls_name:
                continue
            for m_name, proto_desc, _, _, _ in p.get_class_methods(cls_idx):
                if proto_desc == es_save_proto:
                    es_save_cls = cls_name
                    es_save_method = f"{m_name}{proto_desc}"
                    break
            if es_save_cls:
                break
        if es_save_cls:
            break

    if es_save_cls and es_save_method:
        rules.append({
            "name": f"接管新版收藏管理页批量保存到相册 ({es_save_cls}->{es_save_method.split('(')[0]})",
            "target_class": es_save_cls,
            "target_method": es_save_method,
            "type": "INSERT_BEFORE",
            "smali": f"""
    move-object/16 v0, p1
    move-object/16 v1, p2
    invoke-static {{v0, v1}}, {_MODULE_CLASS}->handleEsFavBatchSave(Ljava/util/List;Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_orig_es_fav_save
    return-void
    :cond_pass_orig_es_fav_save
"""
        })

    es_prev_cls, es_prev_method = _find_first_method_by_str(
        dex_data_dict,
        "emote_detail_market_face",
        pkg_filter="com/tencent/mobileqq/esemoticonservice/manage/",
    )
    if es_prev_cls and es_prev_method:
        rules.append({
            "name": f"接管新版收藏独立预览页保存按钮 ({es_prev_cls}->{es_prev_method.split('(')[0]})",
            "target_class": es_prev_cls,
            "target_method": es_prev_method,
            "type": "REGEX_REPLACE",
            "regex": r"invoke-interface\s+\{([vp]\d+)\},\s*(Lcom/tencent/mobileqq/sharepanel/[a-zA-Z0-9_$]+;)->show\(\)V",
            "smali": (
                f"    invoke-static {{\\1}}, {_MODULE_CLASS}->prepareEsFavPreviewSharePanel(Ljava/lang/Object;)V\n"
                r"    invoke-interface {\1}, \2->show()V"
            )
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