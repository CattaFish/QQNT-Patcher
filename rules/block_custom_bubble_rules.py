# -*- coding: utf-8 -*-
"""强制默认气泡动态规则插件 (拦截他人个性化气泡渲染与下载请求)"""

from .parser import FastDexParser

RULE_ID = "block_custom_bubble"
RULE_NAME = "强制默认气泡"
RULE_DESC = "屏蔽聊天中他人的个性化气泡并阻止下载，保留自己的气泡"
RULE_ALIASES = ["block_custom_bubble", "default_bubble", "no_bubble", "默认气泡", "屏蔽气泡", "强制默认气泡"]
RULE_ENABLED = True


def _locate_vas_aio_processor(dex_data_dict):
    default_cls = "Lcom/tencent/mobileqq/vas/ap;"
    default_method = "a(Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"
    markers = ("setup-data withMsgData: ", "VasAIODataProcessor")
    expected_proto = "(Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"

    for marker in markers:
        marker_bytes = marker.encode("utf-8")

        # 1. 优先命中默认类
        for _, dex_bytes in dex_data_dict.items():
            if marker_bytes not in dex_bytes:
                continue
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(default_cls)
            if c_idx != -1:
                m = p.find_method_referencing_string(
                    c_idx, marker, required_proto=expected_proto, skip_static=True
                )
                if m:
                    return default_cls, m

        # 2. 回退全 DEX 严格扫描 (排除内部类)
        for _, dex_bytes in dex_data_dict.items():
            if marker_bytes not in dex_bytes:
                continue
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            candidates = p.find_classes_referencing_string_strictly(marker)
            for cls_name, cls_idx in candidates:
                if "$" in cls_name:
                    continue
                m = p.find_method_referencing_string(
                    cls_idx, marker, required_proto=expected_proto, skip_static=True
                )
                if m:
                    return cls_name, m

    print(f" [WARN] [{RULE_ID}] VasAIODataProcessor 动态定位失败，回退默认签名: {default_cls}->{default_method}")
    return default_cls, default_method


def _locate_text_preview_api(dex_data_dict):
    default_cls = "Lcom/tencent/qqnt/aio/adapter/api/impl/TextPreviewApiImpl;"
    default_method = (
        "openTextPreview(Lcom/tencent/aio/api/runtime/a;Ljava/lang/String;"
        "Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;J)V"
    )
    markers = ("bubbleDiyId", "openTextPreview error, activity is null or finishing")
    proto_suffix = ";Ljava/lang/String;Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;J)V"

    def _find_preview_method(parser, cls_idx):
        fallback = None
        for m_name, proto_desc, _, _, access_flags in parser.get_class_methods(cls_idx):
            if (access_flags & 0x0008) != 0:
                continue
            if proto_desc.startswith("(L") and proto_desc.endswith(proto_suffix):
                sig = f"{m_name}{proto_desc}"
                if m_name == "openTextPreview":
                    return sig
                if fallback is None:
                    fallback = sig
        return fallback

    for marker in markers:
        marker_bytes = marker.encode("utf-8")

        # 1. 优先命中默认类
        for _, dex_bytes in dex_data_dict.items():
            if marker_bytes not in dex_bytes:
                continue
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            c_idx = p.find_class_index(default_cls)
            if c_idx != -1:
                m = _find_preview_method(p, c_idx)
                if m:
                    return default_cls, m

        # 2. 回退全 DEX 扫描：目标类路径含 /adapter/，必须传入 exclude=() 避开 DEFAULT_EXCLUDE
        for _, dex_bytes in dex_data_dict.items():
            if marker_bytes not in dex_bytes:
                continue
            p = FastDexParser(dex_bytes)
            if not p.valid:
                continue
            candidates = p.find_classes_referencing_string_strictly(marker, exclude=())
            for cls_name, cls_idx in candidates:
                if "$" in cls_name:
                    continue
                m = _find_preview_method(p, cls_idx)
                if m:
                    return cls_name, m

    print(f" [WARN] [{RULE_ID}] TextPreviewApiImpl 动态定位失败，回退默认签名: {default_cls}->{default_method}")
    return default_cls, default_method


def _locate_bubble_manager_impl(dex_data_dict):
    default_cls = "Lcom/tencent/mobileqq/vas/bubble/impl/BubbleManagerImpl;"
    default_method = "startDownload(ILcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"
    marker = "气泡文件不存在,绘制失败。id:{id}"
    marker_bytes = marker.encode("utf-8")
    expected_proto = "(ILcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"

    def _find_start_download(parser, cls_idx):
        fallback = None
        for m_name, proto_desc, _, _, access_flags in parser.get_class_methods(cls_idx):
            if (access_flags & 0x0008) != 0:
                continue
            if proto_desc == expected_proto:
                sig = f"{m_name}{proto_desc}"
                if m_name == "startDownload":
                    return sig
                if fallback is None:
                    fallback = sig
        return fallback

    # 1. 优先命中默认类
    for _, dex_bytes in dex_data_dict.items():
        if marker_bytes not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        c_idx = p.find_class_index(default_cls)
        if c_idx != -1:
            m = _find_start_download(p, c_idx)
            if m:
                return default_cls, m

    # 2. 回退全 DEX 严格扫描
    for _, dex_bytes in dex_data_dict.items():
        if marker_bytes not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        candidates = p.find_classes_referencing_string_strictly(marker)
        for cls_name, cls_idx in candidates:
            if "$" in cls_name:
                continue
            m = _find_start_download(p, cls_idx)
            if m:
                return cls_name, m

    print(f" [WARN] [{RULE_ID}] BubbleManagerImpl 动态定位失败，回退默认签名: {default_cls}->{default_method}")
    return default_cls, default_method


def build_block_custom_bubble_rules(dex_data_dict):
    rules = []

    # 防线一：VasAIODataProcessor 主处理链路
    # 入口通过 ThreadLocal(WeakReference) 记录 AIOMsgItem，再原地拦截 getBubble()，
    # 阻止 BubbleBusiness.isFileExists 与 i$h.f(msgItem) 下载，同时保留 msgAttrs[0] 原值与 canConvertToText
    ap_cls, ap_method = _locate_vas_aio_processor(dex_data_dict)
    rules.append({
        "name": f"AIO 气泡上下文记录 ({ap_cls}->{ap_method.split('(')[0]})",
        "target_class": ap_cls,
        "target_method": ap_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomBubbleModule;->enterProcessMsg(Ljava/lang/Object;)V
""",
    })
    rules.append({
        "name": f"AIO 消息气泡数据清洗与下载阻断 ({ap_cls}->{ap_method.split('(')[0]})",
        "target_class": ap_cls,
        "target_method": ap_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"invoke-virtual((?:/range)?)\s+\{([^}]+)\},\s*"
            r"Lcom/tencent/mobileqq/vas/api/IVasAioData\$VasAioPersonalData;->getBubble\(\)"
            r"Lcom/tencent/qqnt/kernel/nativeinterface/VASMsgBubble;\s+"
            r"move-result-object\s+([vp]\d+)"
        ),
        "smali": (
            r"    invoke-static\1 {\2}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomBubbleModule;->filterAndGetBubble(Ljava/lang/Object;)Ljava/lang/Object;" + "\n"
            r"    move-result-object \3" + "\n"
            r"    check-cast \3, Lcom/tencent/qqnt/kernel/nativeinterface/VASMsgBubble;"
        ),
    })

    # 防线二：TextPreviewApiImpl 大字预览入口
    # bubbleId 为 long (putExtra(String, J))，直接替换；
    # bubbleDiyId 为 int，紧贴 "bubbleDiyId" 在调用前过滤，避免与字体模块抢占 putExtra(String, I)
    preview_cls, preview_method = _locate_text_preview_api(dex_data_dict)
    rules.append({
        "name": f"文本预览气泡上下文记录 ({preview_cls}->{preview_method.split('(')[0]})",
        "target_class": preview_cls,
        "target_method": preview_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p3
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomBubbleModule;->enterTextPreview(Ljava/lang/Object;)V
""",
    })
    rules.append({
        "name": f"文本预览 bubbleId Extra 过滤 ({preview_cls}->{preview_method.split('(')[0]})",
        "target_class": preview_cls,
        "target_method": preview_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"invoke-virtual((?:/range)?)\s+\{([^}]+)\},\s*"
            r"Landroid/content/Intent;->putExtra\(Ljava/lang/String;J\)"
            r"Landroid/content/Intent;"
        ),
        "smali": (
            r"    invoke-static\1 {\2}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomBubbleModule;->putPreviewLongExtra("
            r"Landroid/content/Intent;Ljava/lang/String;J)Landroid/content/Intent;"
        ),
    })
    rules.append({
        "name": f"文本预览 bubbleDiyId 过滤 ({preview_cls}->{preview_method.split('(')[0]})",
        "target_class": preview_cls,
        "target_method": preview_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r'(const-string(?:/jumbo)?\s+[vp]\d+,\s*"bubbleDiyId"\s+)'
            r"(invoke-(?:virtual|static)\s+\{[vp]\d+,\s*[vp]\d+,\s*([vp]\d+)\},\s*"
            r"(?:Landroid/content/Intent;->putExtra\(Ljava/lang/String;I\)"
            r"|Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->putPreviewIntExtra\(Landroid/content/Intent;Ljava/lang/String;I\))"
            r"Landroid/content/Intent;)"
        ),
        "smali": (
            r"\1"
            r"    invoke-static/range {\3 .. \3}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomBubbleModule;->filterPreviewBubbleDiyId(I)I" + "\n"
            r"    move-result \3" + "\n"
            r"    \2"
        ),
    })

    # 防线三：BubbleManagerImpl.startDownload 兜底拦截，防止其他旁路按他人消息触发气泡下载
    bm_cls, bm_method = _locate_bubble_manager_impl(dex_data_dict)
    rules.append({
        "name": f"BubbleManagerImpl 他人气泡下载兜底拦截 ({bm_cls}->{bm_method.split('(')[0]})",
        "target_class": bm_cls,
        "target_method": bm_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p2
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomBubbleModule;->shouldBlockMsgItem(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_block_bubble
    return-void
    :cond_pass_block_bubble
""",
    })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_block_custom_bubble_rules(dex_data_dict)