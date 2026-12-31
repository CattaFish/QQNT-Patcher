# -*- coding: utf-8 -*-
"""Telegram 外部贴纸包静态插桩规则"""

RULE_ID = "tg_stickers"
RULE_NAME = "Telegram 表情包集"
RULE_DESC = "Telegram 外部表情包"
RULE_ALIASES = ["sticker", "stickers", "表情包", "tg表情"]
RULE_ENABLED = True


def _find_es_aio_switch_method(dex_data_dict):
    """
    定位 AIO 入口处的新版 ES 表情面板分流判定方法 (AIOEmoPanelApiImpl->shouldUseEsAioPanel)。
    只定向拦截主聊天面板提供器选择，不改动全局 ESEmoticonPanelSwitch，避免影响回应栏、空间、频道等场景。
    老版本 QQ 不存在该类时返回 None，自动跳过新规则。
    """
    if not dex_data_dict:
        return None
    from rules.parser import FastDexParser

    aio_emo_api_cls = "Lcom/tencent/qqnt/aio/adapter/api/impl/AIOEmoPanelApiImpl;"
    for dex_bytes in dex_data_dict.values():
        parser = FastDexParser(dex_bytes)
        if not parser.valid:
            continue
        cls_idx = parser.find_class_index(aio_emo_api_cls)
        if cls_idx < 0:
            continue
        # 通过固定日志字符串与签名定位实例判定方法，防后续小版本 R8 改名
        target = parser.find_method_referencing_string(
            cls_idx,
            "[getPanelProvider] topic group sceneId=",
            required_proto="(Landroid/content/Context;)Z",
            skip_static=True,
        )
        if target:
            return (aio_emo_api_cls, target)
        break
    return None


def build_tg_sticker_rules(dex_data_dict):
    rules = []
    controller_cls = "Lcom/tencent/mobileqq/emoticonview/EmoticonPanelController;"
    adapter_cls = "Lcom/tencent/mobileqq/emoticonview/EmotionPanelViewPagerAdapter;"
    tab_adapter_cls = "Lcom/tencent/mobileqq/emoticonview/EmoticonTabAdapter;"
    fav_info_cls = "Lcom/tencent/mobileqq/emoticonview/FavoriteEmoticonInfo;"
    vas_dl_cls = "Lcom/tencent/mobileqq/transfile/VasExtensionDownloader;"
    job_queue_cls = "Lcom/tencent/image/JobQueue;"

    # 9.5.0+ 云控开启 ES 新面板 (ESNTEmoticonPanelProvider) 时会绕开 EmoticonMainPanel，
    # 开启 TG 表情集时定向回退旧版 NTEmoticonPanelProvider；关闭时走原生逻辑。
    es_switch = _find_es_aio_switch_method(dex_data_dict)
    if es_switch:
        es_cls, es_method = es_switch
        es_method_name = es_method.split("(", 1)[0]
        rules.append({
            "name": f"TG 表情集启用时禁用新版 ES 面板以回退旧版 (AIOEmoPanelApiImpl->{es_method_name})",
            "target_class": es_cls,
            "target_method": es_method,
            "type": "INSERT_BEFORE",
            "smali": """
    const-string/jumbo v0, "tg_stickers"
    invoke-static {v0}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_tg_es_aio_pass
    const/4 v0, 0x0
    return v0
    :cond_tg_es_aio_pass
"""
        })

    rules.append({
        "name": "挂载 TG 贴纸 Tab (EmoticonPanelController->getPanelDataList)",
        "target_class": controller_cls,
        "target_method": "getPanelDataList()Ljava/util/List;",
        "type": "REGEX_REPLACE",
        "regex": r"return-object\s+([vp]\d+)(?=\s*(?:\.end\s+method|$))",
        "smali": r"""
    move-object/16 v0, \1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->modifyPanelDataList(Ljava/util/List;)Ljava/util/List;
    move-result-object v0
    return-object v0"""
    })

    rules.append({
        "name": "提供 TG 贴纸网格数据 (EmotionPanelViewPagerAdapter->getEmotionPanelData)",
        "target_class": adapter_cls,
        "target_method": "getEmotionPanelData(ILcom/tencent/mobileqq/emoticonview/BaseEmotionAdapter;Lcom/tencent/mobileqq/emoticonview/EmotionPanelInfo;)Ljava/util/List;",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p3
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->getEmoticonData(Ljava/lang/Object;)Ljava/util/List;
    move-result-object v0
    if-eqz v0, :cond_tg_panel_data_pass
    return-object v0
    :cond_tg_panel_data_pass
"""
    })

    rules.append({
        "name": "跟踪当前选中 TG 贴纸包优先调度 (EmotionPanelViewPagerAdapter->onPageSelected)",
        "target_class": adapter_cls,
        "target_method": "onPageSelected(Lcom/tencent/mobileqq/emoticonview/EmotionPanelInfo;)V",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->onPanelPageSelected(Ljava/lang/Object;)V
"""
    })

    rules.append({
        "name": "防 handleIPSite 数字转换崩溃 (EmotionPanelViewPagerAdapter->handleIPSite)",
        "target_class": adapter_cls,
        "target_method": "handleIPSite(Lcom/tencent/mobileqq/data/EmoticonPackage;Lcom/tencent/mobileqq/emoticonview/BaseEmotionAdapter;Ljava/util/List;)V",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->isTgEmoticonPackage(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_tg_ipsite_pass
    return-void
    :cond_tg_ipsite_pass
"""
    })

    rules.append({
        "name": "Tab 栏显示本地封面 (EmoticonTabAdapter->generateTabUrl)",
        "target_class": tab_adapter_cls,
        "target_method": "generateTabUrl(Ljava/lang/String;Z)Ljava/net/URL;",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->getTabUrl(Ljava/lang/String;)Ljava/net/URL;
    move-result-object v0
    if-eqz v0, :cond_tg_tab_url_pass
    return-object v0
    :cond_tg_tab_url_pass
"""
    })

    rules.append({
        "name": "贴纸缩略图加载与切页防暂停丢帧 (FavoriteEmoticonInfo->getDrawable)",
        "target_class": fav_info_cls,
        "target_method": "getDrawable(Landroid/content/Context;F)Landroid/graphics/drawable/Drawable;",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->isTgFavoriteEmoticon(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_tg_fav_drawable_pass
    const/16 v0, 0x12c
    const/16 v1, 0x12c
    invoke-virtual {p0, p1, p2, v0, v1}, Lcom/tencent/mobileqq/emoticonview/FavoriteEmoticonInfo;->getZoomDrawable(Landroid/content/Context;FII)Landroid/graphics/drawable/Drawable;
    move-result-object v0
    move-object/16 v1, p0
    invoke-static {v1, v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->onStickerDrawableCreated(Ljava/lang/Object;Landroid/graphics/drawable/Drawable;)Landroid/graphics/drawable/Drawable;
    move-result-object v0
    return-object v0
    :cond_tg_fav_drawable_pass
"""
    })

    rules.append({
        "name": "TG WebM 独立队列隔离 (VasExtensionDownloader->getQueue)",
        "target_class": vas_dl_cls,
        "target_method": "getQueue(Ljava/net/URL;)Lcom/tencent/image/JobQueue;",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->getStickerJobQueue(Ljava/net/URL;)Ljava/lang/Object;
    move-result-object v0
    if-eqz v0, :cond_tg_get_queue_pass
    check-cast v0, Lcom/tencent/image/JobQueue;
    return-object v0
    :cond_tg_get_queue_pass
"""
    })

    rules.append({
        "name": "TG 独立队列当前 Tab 优先插队 (JobQueue->excuteOnNetThread)",
        "target_class": job_queue_cls,
        "target_method": "excuteOnNetThread(Ljava/lang/Runnable;Z)V",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    move-object/16 v1, p1
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->handleJobQueueEnqueue(Ljava/lang/Object;Ljava/lang/Runnable;)Z
    move-result v0
    if-eqz v0, :cond_tg_jq_pass
    return-void
    :cond_tg_jq_pass
"""
    })

    rules.append({
        "name": "按需转码本地 WebM 贴纸为动图 GIF (VasExtensionDownloader->downloadImage)",
        "target_class": vas_dl_cls,
        "target_method": "downloadImage(Ljava/io/OutputStream;Lcom/tencent/image/DownloadParams;Lcom/tencent/image/URLDrawableHandler;)Ljava/io/File;",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p2
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->resolveStickerFile(Ljava/lang/Object;)Ljava/io/File;
    move-result-object v0
    if-eqz v0, :cond_tg_vas_dl_pass
    return-object v0
    :cond_tg_vas_dl_pass
"""
    })

    rules.append({
        "name": "未完成转码的 WebM 跳过 Libra 本地直读防长按裂图 (FavoriteEmoticonInfo->getOption)",
        "target_class": fav_info_cls,
        "target_method": "getOption()Lcom/tencent/libra/request/Option;",
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/chat/TgStickerModule;->shouldSkipLibraOption(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_tg_fav_option_pass
    const/4 v0, 0x0
    return-object v0
    :cond_tg_fav_option_pass
"""
    })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_tg_sticker_rules(dex_data_dict)