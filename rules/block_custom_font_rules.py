# -*- coding: utf-8 -*-
"""强制默认字体动态规则插件 (拦截他人个性化字体渲染与下载请求)"""

from .parser import FastDexParser

RULE_ID = "block_custom_font"
RULE_NAME = "强制默认字体"
RULE_DESC = "屏蔽聊天中他人的个性化字体并阻止下载，保留自己的字体"
RULE_ALIASES = ["block_custom_font", "default_font", "no_font", "默认字体", "屏蔽字体", "强制默认字体"]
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
    markers = ("fontEffectId", "openTextPreview error, activity is null or finishing")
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


def _locate_font_info_manager(dex_data_dict):
    default_cls = "Lcom/tencent/mobileqq/vas/font/manager/g;"
    default_method = "n(IIZLjava/lang/String;JZ)Lcom/etrump/mixlayout/l;"
    marker = "FontAnimDrawable.FontInfoManager"
    marker_bytes = marker.encode("utf-8")
    # 仅约束参数前缀和返回引用类型，不写死混淆返回类名 (如 Lcom/etrump/mixlayout/l;)
    proto_prefix = "(IIZLjava/lang/String;JZ)L"

    def _find_method_by_proto_prefix(parser, cls_idx):
        for m_name, proto_desc, _, _, access_flags in parser.get_class_methods(cls_idx):
            if (access_flags & 0x0008) == 0 and proto_desc.startswith(proto_prefix):
                return f"{m_name}{proto_desc}"
        return None

    # 1. 优先命中默认类
    for _, dex_bytes in dex_data_dict.items():
        if marker_bytes not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        c_idx = p.find_class_index(default_cls)
        if c_idx != -1:
            m = _find_method_by_proto_prefix(p, c_idx)
            if m:
                return default_cls, m

    # 2. 回退全 DEX 严格扫描 (特征字符串位于异步加载方法中，故按类+方法前缀定位)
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
            m = _find_method_by_proto_prefix(p, cls_idx)
            if m:
                return cls_name, m

    print(f" [WARN] [{RULE_ID}] FontInfoManager 动态定位失败，回退默认签名: {default_cls}->{default_method}")
    return default_cls, default_method


def build_block_custom_font_rules(dex_data_dict):
    rules = []

    # 防线一：VasAIODataProcessor 主处理链路
    # 入口通过 ThreadLocal(WeakReference) 记录 AIOMsgItem，再原地拦截 getFont()，
    # 不依赖 Lux3/a 指令结构，也不假设任何临时寄存器可覆盖
    ap_cls, ap_method = _locate_vas_aio_processor(dex_data_dict)
    rules.append({
        "name": f"AIO 字体上下文记录 ({ap_cls}->{ap_method.split('(')[0]})",
        "target_class": ap_cls,
        "target_method": ap_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->enterProcessMsg(Ljava/lang/Object;)V
""",
    })
    rules.append({
        "name": f"AIO 消息字体数据清洗与下载阻断 ({ap_cls}->{ap_method.split('(')[0]})",
        "target_class": ap_cls,
        "target_method": ap_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"invoke-virtual((?:/range)?)\s+\{([^}]+)\},\s*"
            r"Lcom/tencent/mobileqq/vas/api/IVasAioData\$VasAioPersonalData;->getFont\(\)"
            r"Lcom/tencent/qqnt/kernel/nativeinterface/VASMsgFont;\s+"
            r"move-result-object\s+([vp]\d+)"
        ),
        "smali": (
            r"    invoke-static\1 {\2}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->filterAndGetFont(Ljava/lang/Object;)Ljava/lang/Object;" + "\n"
            r"    move-result-object \3" + "\n"
            r"    check-cast \3, Lcom/tencent/qqnt/kernel/nativeinterface/VASMsgFont;"
        ),
    })

    # 防线二：TextPreviewApiImpl 大字预览入口
    # 入口记录 AIOMsgItem，拦截 Intent.putExtra 按 key 过滤 "fontId" / "fontEffectId"，
    # 不硬编码混淆类 com.tencent.qqnt.aio.utils.p->c，也不受 p3 >= 16 限制
    preview_cls, preview_method = _locate_text_preview_api(dex_data_dict)
    rules.append({
        "name": f"文本预览上下文记录 ({preview_cls}->{preview_method.split('(')[0]})",
        "target_class": preview_cls,
        "target_method": preview_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p3
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->enterTextPreview(Ljava/lang/Object;)V
""",
    })
    rules.append({
        "name": f"文本预览 fontId Extra 过滤 ({preview_cls}->{preview_method.split('(')[0]})",
        "target_class": preview_cls,
        "target_method": preview_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"invoke-virtual((?:/range)?)\s+\{([^}]+)\},\s*"
            r"Landroid/content/Intent;->putExtra\(Ljava/lang/String;Ljava/lang/String;\)"
            r"Landroid/content/Intent;"
        ),
        "smali": (
            r"    invoke-static\1 {\2}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->putPreviewStringExtra("
            r"Landroid/content/Intent;Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;"
        ),
    })
    rules.append({
        "name": f"文本预览 fontEffectId Extra 过滤 ({preview_cls}->{preview_method.split('(')[0]})",
        "target_class": preview_cls,
        "target_method": preview_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"invoke-virtual((?:/range)?)\s+\{([^}]+)\},\s*"
            r"Landroid/content/Intent;->putExtra\(Ljava/lang/String;I\)"
            r"Landroid/content/Intent;"
        ),
        "smali": (
            r"    invoke-static\1 {\2}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->putPreviewIntExtra("
            r"Landroid/content/Intent;Ljava/lang/String;I)Landroid/content/Intent;"
        ),
    })

    # 防线三：FontInfoManager 他人字体加载与下载兜底拦截
    fim_cls, fim_method = _locate_font_info_manager(dex_data_dict)
    rules.append({
        "name": f"FontInfoManager 他人字体加载与下载兜底拦截 ({fim_cls}->{fim_method.split('(')[0]})",
        "target_class": fim_cls,
        "target_method": fim_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p4
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockCustomFontModule;->shouldBlockFontForUin(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_block_font
    const/4 v0, 0x0
    return-object v0
    :cond_pass_block_font
""",
    })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_block_custom_font_rules(dex_data_dict)