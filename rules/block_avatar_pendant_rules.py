# -*- coding: utf-8 -*-
"""屏蔽头像挂件动态规则插件 (覆盖聊天、消息列表与资料卡等界面，保留自己与 avatarId)"""

from .parser import FastDexParser

RULE_ID = "block_avatar_pendant"
RULE_NAME = "屏蔽头像挂件"
RULE_DESC = "隐藏他人的头像挂件并阻止下载，保留自己的挂件"
RULE_ALIASES = ["block_avatar_pendant", "no_pendant", "pendant", "屏蔽挂件", "头像挂件", "屏蔽头像挂件", "隐藏挂件"]
RULE_ENABLED = True


def _locate_vas_aio_processor(dex_data_dict):
    default_cls = "Lcom/tencent/mobileqq/vas/ap;"
    default_method = "a(Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"
    markers = ("setup-data withMsgData: ", "VasAIODataProcessor")
    expected_proto = "(Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"

    for marker in markers:
        marker_bytes = marker.encode("utf-8")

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


def _locate_pendant_cache(dex_data_dict):
    default_cls = "Lcom/tencent/mobileqq/o;"
    default_m = "m(JJLjava/lang/String;)V"
    default_n = "n(JLcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"
    marker = "dispatch pendant Frequency uin:"
    marker_bytes = marker.encode("utf-8")
    proto_m = "(JJLjava/lang/String;)V"
    proto_n = "(JLcom/tencent/mobileqq/aio/msg/AIOMsgItem;)V"

    def _find_methods(parser, cls_idx):
        found_m = None
        found_n = None
        for m_name, proto_desc, _, _, access_flags in parser.get_class_methods(cls_idx):
            if (access_flags & 0x0008) != 0:
                continue
            if proto_desc == proto_m and found_m is None:
                found_m = f"{m_name}{proto_desc}"
            elif proto_desc == proto_n and found_n is None:
                found_n = f"{m_name}{proto_desc}"
        return found_m, found_n

    # 1. 优先命中默认类
    for _, dex_bytes in dex_data_dict.items():
        if marker_bytes not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        c_idx = p.find_class_index(default_cls)
        if c_idx != -1:
            fm, fn = _find_methods(p, c_idx)
            if fm and fn:
                return default_cls, fm, fn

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
            fm, fn = _find_methods(p, cls_idx)
            if fm and fn:
                return cls_name, fm, fn

    print(f" [WARN] [{RULE_ID}] FrequencyAvatarPendantCache 动态定位失败，回退默认签名: {default_cls}")
    return default_cls, default_m, default_n


def _locate_pendant_drawable_methods(dex_data_dict):
    cls_name = "Lcom/tencent/mobileqq/vas/pendant/drawable/PendantDrawable;"
    ctor_sig = "<init>(JLjava/lang/String;IJI)V"
    found_ctor = None
    found_p = None
    found_statics = []
    static_proto = f"({cls_name})V"

    for _, dex_bytes in dex_data_dict.items():
        if b"PendantDrawable" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        c_idx = p.find_class_index(cls_name)
        if c_idx == -1:
            continue

        for m_name, proto_desc, _, code_off, access_flags in p.get_class_methods(c_idx):
            if code_off == 0 or (access_flags & 0x0500) != 0:
                continue
            sig = f"{m_name}{proto_desc}"
            is_static = (access_flags & 0x0008) != 0
            is_public = (access_flags & 0x0001) != 0
            if sig == ctor_sig and not is_static:
                found_ctor = sig
            elif is_public and not is_static and proto_desc == "()V" and m_name != "recycle":
                found_p = sig
            elif is_static and proto_desc == static_proto:
                found_statics.append(sig)
        break

    if not found_ctor:
        print(f" [WARN] [{RULE_ID}] PendantDrawable.<init> 未嗅探到，回退默认签名")
        found_ctor = ctor_sig
    if not found_p:
        print(f" [WARN] [{RULE_ID}] PendantDrawable.P() 未嗅探到，回退默认签名")
        found_p = "P()V"
    if not found_statics:
        print(f" [WARN] [{RULE_ID}] PendantDrawable 静态加载方法未嗅探到，回退默认签名")
        found_statics = [f"K({cls_name})V", f"z({cls_name})V"]

    return cls_name, found_ctor, found_p, found_statics


def _locate_recent_info_process(dex_data_dict):
    cls_name = "Lcom/tencent/mobileqq/vas/process/VasRecentInfoProcess;"
    default_method = (
        "update(Lcom/tencent/qqnt/chats/core/adapter/itemdata/f;"
        "Lcom/tencent/qqnt/chats/data/converter/c;)V"
    )

    for _, dex_bytes in dex_data_dict.items():
        if b"VasRecentInfoProcess" not in dex_bytes:
            continue
        p = FastDexParser(dex_bytes)
        if not p.valid:
            continue
        c_idx = p.find_class_index(cls_name)
        if c_idx == -1:
            continue
        for m_name, proto_desc, _, code_off, access_flags in p.get_class_methods(c_idx):
            if code_off == 0 or (access_flags & 0x0008) != 0:
                continue
            if (
                m_name == "update"
                and proto_desc.startswith("(Lcom/tencent/qqnt/chats/core/adapter/itemdata/")
                and proto_desc.endswith(")V")
            ):
                return cls_name, f"{m_name}{proto_desc}"

    print(f" [WARN] [{RULE_ID}] VasRecentInfoProcess.update 动态定位失败，回退默认签名")
    return cls_name, default_method


def build_block_avatar_pendant_rules(dex_data_dict):
    rules = []

    # 防线一：VasAIODataProcessor 主方法
    # 仅在 VASMsgAvatarPendant 构造后将 pendantId/pendantDiyInfoId 归零，
    # 不改写 0x816 比较逻辑（避免误触发 ao 与清空 avatarId），也不改写 msgAttrs[0]
    ap_cls, ap_method = _locate_vas_aio_processor(dex_data_dict)
    rules.append({
        "name": f"AIO 挂件上下文记录 ({ap_cls}->{ap_method.split('(')[0]})",
        "target_class": ap_cls,
        "target_method": ap_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->enterProcessMsg(Ljava/lang/Object;)V
""",
    })
    rules.append({
        "name": f"AIO 消息挂件字段清洗 ({ap_cls}->{ap_method.split('(')[0]})",
        "target_class": ap_cls,
        "target_method": ap_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"(invoke-direct(?:/range)?\s+\{([vp]\d+)(?:[,\s]+[^}]+)?\},\s*"
            r"Lcom/tencent/qqnt/kernel/nativeinterface/VASMsgAvatarPendant;-><init>"
            r"\(Ljava/lang/Integer;Ljava/lang/Long;Ljava/lang/Integer;\)V)"
        ),
        "smali": (
            r"\1" + "\n"
            r"    invoke-static/range {\2 .. \2}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->sanitizePendant(Ljava/lang/Object;)V"
        ),
    })

    # 防线二：FrequencyAvatarPendantCache (o.m / o.n)，从源头阻断 i$d 挂件频控/下载请求
    cache_cls, cache_m, cache_n = _locate_pendant_cache(dex_data_dict)
    rules.append({
        "name": f"挂件频控下载阻断 o.m ({cache_cls}->{cache_m.split('(')[0]})",
        "target_class": cache_cls,
        "target_method": cache_m,
        "type": "INSERT_BEFORE",
        "smali": """
    move-wide/16 v0, p3
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->shouldBlockUin(J)Z
    move-result v0
    if-eqz v0, :cond_pass_pendant_m
    return-void
    :cond_pass_pendant_m
""",
    })
    rules.append({
        "name": f"挂件 AIO 下载阻断 o.n ({cache_cls}->{cache_n.split('(')[0]})",
        "target_class": cache_cls,
        "target_method": cache_n,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p3
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->shouldBlockMsgItem(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_pendant_n
    return-void
    :cond_pass_pendant_n
""",
    })

    # 防线三：VasRecentInfoProcess 消息列表挂件拦截（防止创建 RecentPendantDrawable 触发下载）
    recent_cls, recent_method = _locate_recent_info_process(dex_data_dict)
    rules.append({
        "name": f"消息列表挂件上下文记录 ({recent_cls}->{recent_method.split('(')[0]})",
        "target_class": recent_cls,
        "target_method": recent_method,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p1
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->enterRecentItem(Ljava/lang/Object;)V
""",
    })
    rules.append({
        "name": f"消息列表他人挂件 ID 归零 ({recent_cls}->{recent_method.split('(')[0]})",
        "target_class": recent_cls,
        "target_method": recent_method,
        "type": "REGEX_REPLACE",
        "regex": (
            r"invoke-virtual((?:/range)?)\s+\{([^}]+)\},\s*"
            r"Lcom/tencent/mobileqq/vas/api/IVasRecentData\$FriendsVipData;->getPendantItemId\(\)I\s+"
            r"move-result\s+([vp]\d+)"
        ),
        "smali": (
            r"    invoke-static\1 {\2}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->filterRecentPendantItemId(Ljava/lang/Object;)I" + "\n"
            r"    move-result \3"
        ),
    })

    # 防线四：PendantDrawable 全界面渲染与下载拦截（保留自己与挂件商城预览）
    pd_cls, pd_ctor, pd_p, pd_statics = _locate_pendant_drawable_methods(dex_data_dict)
    rules.append({
        "name": f"PendantDrawable 归属记录 ({pd_cls}-><init>)",
        "target_class": pd_cls,
        "target_method": pd_ctor,
        "type": "REGEX_REPLACE",
        "regex": r"return-void",
        "smali": (
            "    move-wide/16 v0, p5\n"
            "    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->stashTargetId(J)V\n"
            "    move-object/16 v0, p0\n"
            "    move-object/16 v1, p3\n"
            "    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->registerPendantDrawable(Ljava/lang/Object;Ljava/lang/String;)V\n"
            "    return-void"
        ),
    })
    rules.append({
        "name": f"PendantDrawable 加载总闸 ({pd_cls}->{pd_p.split('(')[0]})",
        "target_class": pd_cls,
        "target_method": pd_p,
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->shouldBlockPendantDrawable(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_pd_p
    return-void
    :cond_pass_pd_p
""",
    })
    for st_sig in pd_statics:
        rules.append({
            "name": f"PendantDrawable 静态加载/下载拦截 ({pd_cls}->{st_sig.split('(')[0]})",
            "target_class": pd_cls,
            "target_method": st_sig,
            "type": "INSERT_BEFORE",
            "smali": """
    move-object/16 v0, p0
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->shouldBlockPendantDrawable(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :cond_pass_pd_static
    return-void
    :cond_pass_pd_static
""",
        })

    # 防线五：VasDiyPendantFetcher DIY 挂件信息请求兜底拦截
    rules.append({
        "name": "VasDiyPendantFetcher 他人 DIY 挂件拦截",
        "target_class": "Lcom/tencent/mobileqq/vas/pendant/drawable/VasDiyPendantFetcher;",
        "target_method": (
            "fetchDiyPendant(Lcom/tencent/common/app/AppInterface;Ljava/lang/String;"
            "Lcom/tencent/mobileqq/app/BusinessObserver;)"
            "Lcom/tencent/mobileqq/vas/pendant/drawable/bean/DiyPendantEntity;"
        ),
        "type": "INSERT_BEFORE",
        "smali": """
    move-object/16 v0, p2
    invoke-static {v0}, Lcom/tencent/qqnt/patch/modules/purify/BlockAvatarPendantModule;->shouldBlockUinAndDiyId(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_diy_pendant
    const/4 v0, 0x0
    return-object v0
    :cond_pass_diy_pendant
""",
    })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_block_avatar_pendant_rules(dex_data_dict)