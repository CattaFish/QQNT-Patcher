# -*- coding: utf-8 -*-
"""拍一拍无冷却动态规则插件"""

from .parser import FastDexParser

RULE_ID = "paiyipai_no_cooldown"
RULE_NAME = "拍一拍无冷却"
RULE_DESC = "移除拍一拍客户端 10 秒冷却限制，并防止连拍后误打开资料页"
RULE_ALIASES = ["paiyipai_no_cooldown", "pai_no_cooldown", "no_pai_cooldown", "拍一拍无冷却", "无冷却拍一拍", "去拍一拍冷却"]
RULE_ENABLED = True

_HANDLER_CLASS = "Lcom/tencent/mobileqq/paiyipai/PaiYiPaiHandler;"
_COOLDOWN_MARKER = "pai_yi_pai_user_double_tap_timestamp_"
_COOLDOWN_PROTO = "(Ljava/lang/String;)Z"

_GESTURE_CLASS = "Lcom/tencent/qqnt/aio/paiyipai/b;"
_GESTURE_MARKER = "AvatarOnGestureListener"
_ON_DOUBLE_TAP_METHOD = "onDoubleTap(Landroid/view/MotionEvent;)Z"
_ON_SINGLE_TAP_METHOD = "onSingleTapConfirmed(Landroid/view/MotionEvent;)Z"


def _has_method(parser, class_idx, method_sig):
    target_name, target_proto = method_sig.split("(", 1)
    target_proto = "(" + target_proto
    for m_name, proto_desc, _, _, _ in parser.get_class_methods(class_idx):
        if m_name == target_name and proto_desc == target_proto:
            return True
    return False


def build_paiyipai_no_cooldown_rules(dex_data_dict):
    rules = []

    target_class = _HANDLER_CLASS
    target_method = None

    gesture_class = None
    has_gesture_pair = False

    for _, dex_bytes in dex_data_dict.items():
        if not target_method and b"pai_yi_pai_user_double_tap_timestamp_" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                c_idx = p.find_class_index(target_class)
                if c_idx == -1:
                    candidates = p.find_classes_referencing_string_strictly(_COOLDOWN_MARKER, exclude=())
                    if candidates:
                        target_class, c_idx = candidates[0]
                if c_idx != -1:
                    hit = p.find_method_referencing_string(
                        c_idx, _COOLDOWN_MARKER, required_proto=_COOLDOWN_PROTO
                    )
                    if hit:
                        target_method = hit

        if not has_gesture_pair and b"AvatarOnGestureListener" in dex_bytes:
            p = FastDexParser(dex_bytes)
            if p.valid:
                g_cls = _GESTURE_CLASS
                g_idx = p.find_class_index(g_cls)
                if g_idx == -1:
                    candidates = p.find_classes_referencing_string_strictly(_GESTURE_MARKER, exclude=())
                    if candidates:
                        g_cls, g_idx = candidates[0]
                if g_idx != -1 and _has_method(p, g_idx, _ON_DOUBLE_TAP_METHOD) and _has_method(p, g_idx, _ON_SINGLE_TAP_METHOD):
                    gesture_class = g_cls
                    has_gesture_pair = True

        if target_method and has_gesture_pair:
            break

    if not target_method:
        target_method = f"K2{_COOLDOWN_PROTO}"

    # 1. 移除 PaiYiPaiHandler 客户端 10 秒冷却
    rules.append({
        "name": f"移除拍一拍冷却限制 ({target_class}->{target_method.split('(')[0]})",
        "target_class": target_class,
        "target_method": target_method,
        "type": "INSERT_BEFORE",
        "smali": """
    const-string v0, "paiyipai_no_cooldown"
    invoke-static {v0}, Lcom/tencent/qqnt/patch/PatchBridge;->isEnabled(Ljava/lang/String;)Z
    move-result v0
    if-eqz v0, :cond_pass_pai_no_cooldown
    const/4 v0, 0x1
    return v0
    :cond_pass_pai_no_cooldown
""",
    })

    # 2. 仅在嗅探到标准双击/单击确认方法对时挂载连拍防误触
    if gesture_class and has_gesture_pair:
        rules.append({
            "name": f"记录头像双击时间戳 ({gesture_class}->onDoubleTap)",
            "target_class": gesture_class,
            "target_method": _ON_DOUBLE_TAP_METHOD,
            "type": "INSERT_BEFORE",
            "smali": """
    move-object/16 v0, p0
    move-object/16 v1, p1
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/chat/PaiYiPaiNoCooldownModule;->onAvatarDoubleTap(Ljava/lang/Object;Landroid/view/MotionEvent;)V
""",
        })
        rules.append({
            "name": f"连拍后吞掉落单单击防误开资料页 ({gesture_class}->onSingleTapConfirmed)",
            "target_class": gesture_class,
            "target_method": _ON_SINGLE_TAP_METHOD,
            "type": "INSERT_BEFORE",
            "smali": """
    move-object/16 v0, p0
    move-object/16 v1, p1
    invoke-static {v0, v1}, Lcom/tencent/qqnt/patch/modules/chat/PaiYiPaiNoCooldownModule;->shouldSuppressSingleTap(Ljava/lang/Object;Landroid/view/MotionEvent;)Z
    move-result v0
    if-eqz v0, :cond_pass_pai_single_tap
    const/4 v0, 0x1
    return v0
    :cond_pass_pai_single_tap
""",
        })

    return rules


def resolve_rules(dex_data_dict, meta=None):
    return build_paiyipai_no_cooldown_rules(dex_data_dict)