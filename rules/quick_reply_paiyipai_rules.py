# -*- coding: utf-8 -*-
"""拍一拍灰字末尾追加快捷回拍按钮动态规则插件"""

import re
import struct
from .parser import FastDexParser

RULE_ID = "quick_reply_paiyipai"
RULE_NAME = "拍一拍快捷回拍"
RULE_DESC = "在对方拍我的灰字提示末尾追加“回拍ta”，点击直接无冷却回拍"
RULE_ALIASES = ["quick_reply_paiyipai", "quick_pai", "回拍", "快捷回拍", "回拍ta"]
RULE_ENABLED = True

_GRAY_TIPS_COMP_CLS = (
    "Lcom/tencent/mobileqq/aio/msglist/holder/component/graptips/common/CommonGrayTipsComponent;"
)
_GRAY_TIPS_ITEM_CLS = "Lcom/tencent/mobileqq/aio/msg/GrayTipsMsgItem;"
_PAIYIPAI_HANDLER_CLS = "Lcom/tencent/mobileqq/paiyipai/PaiYiPaiHandler;"

_MARKER_K1 = "[bind] paiyipai toUid "
_MARKER_P1 = "em_bas_small_gray_bar_exception_toast"
_MARKER_COOLDOWN = "pai_yi_pai_user_double_tap_timestamp_"

_K1_PROTO = "(ILcom/tencent/aio/data/msglist/a;Ljava/util/List;)V"
_P1_PROTO = "(Lcom/tencent/qqnt/aio/holder/IMsgItemMviUIState;)V"
_COOLDOWN_PROTO = "(Ljava/lang/String;)Z"

_SET_TEXT_REGEX = (
    r"invoke-virtual\s+\{([vp]\d+),\s*([vp]\d+),\s*([vp]\d+)\},\s*"
    r"Lcom/tencent/qqnt/aio/widget/AIOMsgTextView;->setText"
    r"\(Ljava/lang/CharSequence;Landroid/widget/TextView\$BufferType;\)V"
)
_SET_TEXT_SMALI = (
    r"""    invoke-static {\1, \2, \3}, """
    r"""Lcom/tencent/qqnt/patch/modules/chat/QuickReplyPaiYiPaiModule;->applyGrayTipText"""
    r"""(Landroid/widget/TextView;Ljava/lang/CharSequence;Landroid/widget/TextView$BufferType;)V"""
)
_CAPTURE_ITEM_SMALI = (
    r"""    invoke-static/range {\1 .. \1}, """
    r"""Lcom/tencent/qqnt/patch/modules/chat/QuickReplyPaiYiPaiModule;->captureGrayTipContent"""
    r"""(Ljava/lang/Object;)Landroid/text/SpannableStringBuilder;"""
)


def _dalvik_insn_units(data, pos, end):
    """返回 pos 处 Dalvik 指令占用的 16-bit code unit 数量；越界返回 0。"""
    if pos + 2 > end:
        return 0
    word = struct.unpack_from("<H", data, pos)[0]
    op = word & 0xFF
    if op == 0x00:
        hi = word >> 8
        if hi == 0x01:
            if pos + 4 > end:
                return 0
            size = struct.unpack_from("<H", data, pos + 2)[0]
            return size * 2 + 4
        if hi == 0x02:
            if pos + 4 > end:
                return 0
            size = struct.unpack_from("<H", data, pos + 2)[0]
            return size * 4 + 2
        if hi == 0x03:
            if pos + 8 > end:
                return 0
            elem_width = struct.unpack_from("<H", data, pos + 2)[0]
            size = struct.unpack_from("<I", data, pos + 4)[0]
            return (size * elem_width + 1) // 2 + 4
        return 1
    if op in (0x01, 0x04, 0x07, 0x12, 0x1D, 0x1E, 0x21, 0x27, 0x28, 0x73, 0x79, 0x7A):
        return 1
    if 0x0A <= op <= 0x11 or 0x3E <= op <= 0x43 or 0x7B <= op <= 0x8F or 0xB0 <= op <= 0xCF:
        return 1
    if 0xE3 <= op <= 0xF9:
        return 1
    if op in (0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1A, 0x1C, 0x1F, 0x20, 0x22, 0x23, 0x29):
        return 2
    if 0x2D <= op <= 0x3D or 0x44 <= op <= 0x6D or 0x90 <= op <= 0xAF or 0xD0 <= op <= 0xE2:
        return 2
    if op in (0xFE, 0xFF):
        return 2
    if op in (0x03, 0x06, 0x09, 0x14, 0x17, 0x1B, 0x24, 0x25, 0x26, 0x2A, 0x2B, 0x2C):
        return 3
    if 0x6E <= op <= 0x72 or 0x74 <= op <= 0x78 or op in (0xFC, 0xFD):
        return 3
    if op in (0xFA, 0xFB):
        return 4
    if op == 0x18:
        return 5
    return 1


def _resolve_method_ref(parser, method_idx):
    if method_idx < 0 or method_idx >= parser.method_ids_size:
        return None
    cls_idx, proto_idx, name_idx = struct.unpack_from(
        "<HHI", parser.data, parser.method_ids_off + method_idx * 8
    )
    return (
        parser.get_type_str(cls_idx),
        parser.get_string(name_idx),
        parser.get_proto_desc(proto_idx),
    )


def _sniff_k1_meta(parser, code_off):
    """
    从 CommonGrayTipsComponent.K1 字节码里动态提取：
    - fromUidMethod / toUidMethod (GrayTipsMsgItem->*()Ljava/lang/String;，前两次调用依次为 fromUid、toUid)
    - contentGetter (GrayTipsMsgItem->*()Landroid/text/SpannableStringBuilder;)
    """
    if code_off <= 0 or code_off + 16 > len(parser.data):
        return None, None, None

    insns_size = struct.unpack_from("<I", parser.data, code_off + 12)[0]
    pos = code_off + 16
    end = pos + insns_size * 2
    if end > len(parser.data):
        return None, None, None

    uid_getters = []
    content_getter = None

    while pos < end:
        units = _dalvik_insn_units(parser.data, pos, end)
        if units <= 0:
            break
        op = parser.data[pos]
        if op in (0x6E, 0x74) and pos + 4 <= end:
            method_idx = struct.unpack_from("<H", parser.data, pos + 2)[0]
            ref = _resolve_method_ref(parser, method_idx)
            if ref is not None:
                c_name, m_name, p_desc = ref
                if c_name == _GRAY_TIPS_ITEM_CLS:
                    if p_desc == "()Ljava/lang/String;":
                        uid_getters.append(m_name)
                    elif content_getter is None and p_desc == "()Landroid/text/SpannableStringBuilder;":
                        content_getter = m_name
        pos += units * 2

    from_m = uid_getters[0] if len(uid_getters) >= 2 else None
    to_m = uid_getters[1] if len(uid_getters) >= 2 else None
    return from_m, to_m, content_getter


def build_quick_reply_paiyipai_rules(dex_data_dict):
    rules = []

    comp_cls = _GRAY_TIPS_COMP_CLS
    k1_method = None
    p1_method = None
    from_uid_m = None
    to_uid_m = None
    content_getter_m = None

    handler_cls = _PAIYIPAI_HANDLER_CLS
    cooldown_method = None

    for _, dex_bytes in dex_data_dict.items():
        if not k1_method and b"[bind] paiyipai toUid " in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(comp_cls)
                if c_idx == -1:
                    candidates = p.find_classes_referencing_string_strictly(_MARKER_K1, exclude=())
                    if candidates:
                        comp_cls, c_idx = candidates[0]
                if c_idx != -1:
                    info = p.find_method_info_referencing_string(
                        c_idx, _MARKER_K1, required_proto=_K1_PROTO
                    )
                    if info:
                        m_name, proto_desc, code_off, _ = info
                        k1_method = f"{m_name}{proto_desc}"
                        from_uid_m, to_uid_m, content_getter_m = _sniff_k1_meta(p, code_off)

                    p1_hit = p.find_method_referencing_string(
                        c_idx, _MARKER_P1, required_proto=_P1_PROTO
                    )
                    if p1_hit:
                        p1_method = p1_hit

        if not cooldown_method and b"pai_yi_pai_user_double_tap_timestamp_" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(handler_cls)
                if c_idx != -1:
                    cd_hit = p.find_method_referencing_string(
                        c_idx, _MARKER_COOLDOWN, required_proto=_COOLDOWN_PROTO
                    )
                    if cd_hit:
                        cooldown_method = cd_hit

        if k1_method and p1_method and cooldown_method:
            break

    # 兜底签名（基于当前已验证版本）
    if not k1_method:
        k1_method = f"K1{_K1_PROTO}"
    if not p1_method:
        p1_method = f"P1{_P1_PROTO}"
    if not from_uid_m:
        from_uid_m = "L2"
    if not to_uid_m:
        to_uid_m = "M2"
    if not content_getter_m:
        content_getter_m = "N2"
    if not cooldown_method:
        cooldown_method = f"K2{_COOLDOWN_PROTO}"

    content_getter_regex = (
        rf"invoke-virtual(?:/range)?\s+\{{([vp]\d+)(?:\s+\.\.\s+[vp]\d+)?\}},\s*"
        rf"{re.escape(_GRAY_TIPS_ITEM_CLS)}->{re.escape(content_getter_m)}"
        rf"\(\)Landroid/text/SpannableStringBuilder;"
    )

    # 1. 在 K1 入口写入动态嗅探到的方法名元数据（幂等、零参数污染）
    rules.append({
        "name": f"注入灰条元数据 ({comp_cls}->{k1_method.split('(')[0]})",
        "target_class": comp_cls,
        "target_method": k1_method,
        "type": "INSERT_BEFORE",
        "smali": f"""
    const-string v0, "{from_uid_m}"
    const-string v1, "{to_uid_m}"
    const-string v2, "{content_getter_m}"
    invoke-static {{v0, v1, v2}}, Lcom/tencent/qqnt/patch/modules/chat/QuickReplyPaiYiPaiModule;->initHookMeta(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V
""",
    })

    # 2. 在 K1 / P1 取灰条文本时捕获当前 GrayTipsMsgItem（range 调用兼容任意寄存器编号）
    rules.append({
        "name": f"捕获灰条数据对象 ({comp_cls}->{k1_method.split('(')[0]})",
        "target_class": comp_cls,
        "target_method": k1_method,
        "type": "REGEX_REPLACE",
        "regex": content_getter_regex,
        "smali": _CAPTURE_ITEM_SMALI,
    })
    rules.append({
        "name": f"捕获刷新灰条数据对象 ({comp_cls}->{p1_method.split('(')[0]})",
        "target_class": comp_cls,
        "target_method": p1_method,
        "type": "REGEX_REPLACE",
        "regex": content_getter_regex,
        "smali": _CAPTURE_ITEM_SMALI,
    })

    # 3. 拦截 K1 / P1 的 AIOMsgTextView.setText（仅使用原指令的 3 个寄存器，避免 p0 >= 16）
    rules.append({
        "name": f"拍一拍灰字追加快捷回拍 ({comp_cls}->{k1_method.split('(')[0]})",
        "target_class": comp_cls,
        "target_method": k1_method,
        "type": "REGEX_REPLACE",
        "regex": _SET_TEXT_REGEX,
        "smali": _SET_TEXT_SMALI,
    })
    rules.append({
        "name": f"拍一拍灰字刷新保留快捷回拍 ({comp_cls}->{p1_method.split('(')[0]})",
        "target_class": comp_cls,
        "target_method": p1_method,
        "type": "REGEX_REPLACE",
        "regex": _SET_TEXT_REGEX,
        "smali": _SET_TEXT_SMALI,
    })

    # 4. 仅在快捷回拍调用栈期间跳过客户端 10s 冷却校验，不影响原生双击头像拍一拍
    rules.append({
        "name": f"快捷回拍跳过冷却 ({handler_cls}->{cooldown_method.split('(')[0]})",
        "target_class": handler_cls,
        "target_method": cooldown_method,
        "type": "INSERT_BEFORE",
        "smali": """
    invoke-static {}, Lcom/tencent/qqnt/patch/modules/chat/QuickReplyPaiYiPaiModule;->shouldBypassCooldown()Z
    move-result v0
    if-eqz v0, :cond_pass_quick_pai_cd
    const/4 v0, 0x1
    return v0
    :cond_pass_quick_pai_cd
""",
    })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_quick_reply_paiyipai_rules(dex_data_dict)