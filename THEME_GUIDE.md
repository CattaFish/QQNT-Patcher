# QQNT-Patcher 主题制作指南

主人好喵！欢迎来到主题教程喵~猫猫教主人知识啦喵！

---

## 最快上手

先在 QQ 里打开 `Zzz 设置 -> 杂项`，把 **自定义界面 (实验性)** 打开，点进 **界面与主题配置**，里面有三个很省事的按钮：

- **生成示例主题**：直接帮你建好 `zzz/themes/示例主题/` 文件夹、一份完整的 `theme.json` 和空的 `icons/` 目录，照着改就行。
- **自定义主题目录（点击复制）**：一键复制主题根目录路径，省得自己翻手机存储。
- **页面预览**：不用退出账号，也不用真的走注册流程，能直接点开导流页、登录页、注册页、短信页和各种弹窗看效果。

主题文件夹统一放在这里：

```text
/sdcard/Android/media/com.tencent.mobileqq/zzz/themes/
└── 你的主题名/
    ├── theme.json                 # 配色与玻璃参数（可选）
    ├── bg_login_portrait.webp     # 竖屏背景图（可选）
    ├── bg_login_landscape.webp    # 横屏背景图（可选）
    └── icons/                     # 自定义小图标（可选）
        ├── ic_logo.png
        ├── ic_login_go.png
        └── ...
```

一个小细节：**`theme.json`、背景图、图标其实都不是强制的**。只要子文件夹里满足以下任意一条，设置列表就能认出来：

1. 有 `theme.json`
2. 有一张 `bg_` 开头的图片
3. `icons/` 目录里有图片

比如你只想换张登录壁纸，建个文件夹、丢一张 `bg_login_portrait.jpg` 进去就完事了，配色会自动用默认的冰川蓝。另外文件夹名字别用 `.` 开头，隐藏目录会被跳过。

> **注意**：自定义主题和内置主题的资源是完全分开的。你的主题里如果没放背景图，就会显示 `theme.json` 里的纯渐变底色，不会自动借用默认主题的图；某个图标没放，也会直接画成纯矢量图标（`ic_logo` 会回退成 QQ 企鹅图标）。

---

## 背景图怎么命名

图片格式支持 `.webp`、`.png`、`.jpg`、`.jpeg`，如果同名的有好几种格式，会按这个顺序优先读取：

```text
.webp > .png > .jpg > .jpeg
```

### 目前能用的场景名

- **`login`**：登录页、导流页、注册页、短信验证页、上行短信页，以及这些页面里弹出来的半屏弹窗和确认弹窗。
- **`country`**：国家/区号选择页。只有你的主题里单独放了 `bg_country` 或 `bg_country_*` 时才会生效，不放就自动复用 `login` 的图。
- **`global`**：通用兜底图。找不到对应场景图时就会拿 `bg_global*` 顶上。

### 日夜和横竖屏的查找顺序

按**浅色模式**加载时，会从上到下找第一张存在的图：

1. `bg_<场景>_<方向>`（比如 `bg_login_portrait`）
2. `bg_<场景>`
3. `bg_global_<方向>`
4. `bg_global`
5. 另一张方向的 `bg_<场景>_<另一方向>` / `bg_global_<另一方向>`
6. 带 `_night` 的夜版图（实在没有才会借过来）

按**深色模式**加载时，会先找带 `_night` 的：

1. `bg_<场景>_<方向>_night`
2. `bg_<场景>_<方向>`
3. `bg_<场景>_night`
4. `bg_<场景>`
5. `bg_global_<方向>_night`
6. `bg_global_<方向>`
7. `bg_global_night`
8. `bg_global`
9. 另一方向的 `_night` / 普通图

`<方向>` 写 `portrait`（竖屏）或 `landscape`（横屏）。懒得做两套的话，只放一张 `bg_login.webp` 或 `bg_global.webp` 也能全场景、横竖屏、日夜通吃。

尺寸方面不需要塞太夸张的原图（太大会被安全限制缩下来，也拖慢首帧），一般用 `1080p ~ 2K` 的 `.webp` 或 `.jpg` 清晰度和加载速度最舒服。绘制时会按居中裁剪铺满全屏（`CENTER_CROP`），重要主体尽量放在画面中间偏上，避开卡片遮挡；横屏时卡片会靠左放，人物或主体偏右会更好看。

---

## 自定义图标怎么放

把图标放在 `<你的主题>/icons/` 下，格式同样支持 `.webp > .png > .jpg > .jpeg`。

需要区分日夜模式的话，加个 `_night` 后缀就行：深色下会先找 `图标名_night`，浅色下会先找 `图标名`，找不到就用另一张顶上。

### 支持的图标文件名

| 文件名（不含扩展名） | 用在哪 |
| --- | --- |
| `ic_logo` | 登录页 / 导流页顶部的圆形头像（没输有效 QQ 号时显示，会自动裁成圆） |
| `ic_login_go` | 中间那个液态玻璃大圆主按钮（登录 / 下一步箭头） |
| `ic_back` | 左上角的返回按钮 |
| `ic_phone` | 底部栏的「手机 / 短信」按钮 |
| `ic_register` | 底部栏的「注册 / 添加」按钮 |
| `ic_account` | 底部栏的「QQ / 账号 / 账密 / 密码 / 切换」按钮 |
| `ic_qr` | 底部栏的「扫码 / 二维码」按钮 |
| `ic_other_login` | 底部栏的「其他 / 更多」按钮（优先读这个） |
| `ic_more` | 底部栏「其他 / 更多」及没匹配上的按钮兜底 |
| `ic_zzz` | 底部栏的「Zzz」设置入口按钮 |

### 几个画图标的小提醒

- 建议用正方形透明底的 PNG 或 WebP，边长 `128px ~ 256px` 就够清楚了，加载时会做超采样抗锯齿。
- 底部栏圆形按钮会把图标按 **74%** 的同心内圆裁切，中间大圆主按钮是 **76%**，四周留一点透明边距出来更好看，不容易切到边。
- `tint_custom_icons` 默认是 `false`，会保留你图片原来的颜色，适合放彩色插画图标；如果你做的是纯黑白线条图标，想让它自动跟着主题文字/图标色变，就把它改成 `true`。

---

## `theme.json` 怎么写

文件必须小于 `512KB`，用 UTF-8 编码。必须是**标准 JSON**——不能写 `//` 注释，也不能在最后一项多加逗号。

所有字段都是可选的，不写就用默认的冰川蓝数值；要是某个色值不小心写错了，也不会崩溃，保存应用时会弹个警告提示是哪个字段有问题，并回退到默认颜色。

### 完整示例

可以直接复制这份（和设置里「生成示例主题」生成的一模一样）：

```json
{
  "version": 1,
  "name": "示例液态玻璃主题",
  "description": "自定义液态玻璃主题示例",
  "glass_blur_radius": 5,
  "glass_saturation": 1.6,
  "card_radius_dp": 22,
  "input_radius_dp": 16,
  "action_btn_size_dp": 64,
  "tint_custom_icons": false,
  "day": {
    "bg_top": "#CFE4FF",
    "bg_mid": "#EAF2FF",
    "bg_bottom": "#F8FBFF",
    "scrim_top": "#08FFFFFF",
    "scrim_bottom": "#52EDF4FF",
    "glass_tint": "#48FFFFFF",
    "sheet_tint": "#48FFFFFF",
    "glass_edge": "#78FFFFFF",
    "glass_specular": "#9CFFFFFF",
    "input_bg": "#6EEFF6FF",
    "input_stroke": "#78FFFFFF",
    "divider_color": "#2A182234",
    "danger_color": "#FFFF453A",
    "primary_start": "#6652A4FF",
    "primary_end": "#667E8EFF",
    "primary_stroke": "#CCFFFFFF",
    "primary_icon": "#FFFFFFFF",
    "text_primary": "#FF182438",
    "text_secondary": "#FF2B3E59",
    "text_hint": "#FF5C7294",
    "accent_text": "#FF408CFF",
    "link_text": "#FF408CFF",
    "bottom_icon": "#FF1E304A",
    "bottom_label": "#FF182942",
    "text_shadow": "#B8FFFFFF"
  },
  "night": {
    "bg_top": "#18233A",
    "bg_mid": "#1E2C47",
    "bg_bottom": "#121A2C",
    "scrim_top": "#0D0D172B",
    "scrim_bottom": "#6E0F182B",
    "glass_tint": "#52141418",
    "sheet_tint": "#52141418",
    "glass_edge": "#2EFFFFFF",
    "glass_specular": "#4DFFFFFF",
    "input_bg": "#47131D30",
    "input_stroke": "#38FFFFFF",
    "divider_color": "#44FFFFFF",
    "danger_color": "#FFFF453A",
    "primary_start": "#5858B2FF",
    "primary_end": "#588C82FF",
    "primary_stroke": "#88FFFFFF",
    "primary_icon": "#FFFFFFFF",
    "text_primary": "#FFF6FAFF",
    "text_secondary": "#FFE2ECFA",
    "text_hint": "#FFC2D1E8",
    "accent_text": "#FFA6D8FF",
    "link_text": "#FFA6D8FF",
    "bottom_icon": "#F5FFFFFF",
    "bottom_label": "#F5FFFFFF",
    "text_shadow": "#B0000000"
  }
}
```

### 顶层参数

| 字段 | 范围 / 可选值 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `version` | 数字 | `1` | 主题格式版本，填 `1` 就行 |
| `name` | 字符串 | 文件夹名 | 在主题选择列表里显示的名字 |
| `description` | 字符串 | 自动生成 | 列表里的副标题，不填会自动显示“自定义背景图 / 自定义图标”之类 |
| `force_mode` | `"light"`/`"day"` 或 `"dark"`/`"night"` | 不填 | 强制锁定浅色或深色（不填的话按用户在设置里选的外观模式走） |
| `glass_blur_radius` | `0 ~ 14` | `5` | 玻璃背后的壁纸模糊半径，`0` 就是不模糊 |
| `glass_saturation` | `0.5 ~ 2.5` | `1.6` | 模糊背景的色彩饱和度，调高一点更有“果冻玻璃”感 |
| `card_radius_dp` | `8 ~ 36` | `22` | 登录卡片圆角 |
| `input_radius_dp` | `6 ~ 28` | `16` | 输入框和部分内层容器圆角 |
| `action_btn_size_dp` | `52 ~ 78` | `64` | 中间大圆主按钮直径 |
| `tint_custom_icons` | `true` / `false` | `false` | 是否把自定义图标统一染成主题色 |

补充两个小用法：

- 如果你只写了 `night` 没写 `day`，主题会自动按深色处理；反过来只写 `day` 就会自动按浅色处理。不过登录页以外的全局确认弹窗（`QQCustomDialog`）和 `ActionSheet` 是跟着 QQ 自己的日夜模式走的，所以两套都配好体验最好。
- `glass_blur_radius` 和 `glass_saturation` 也可以单独放进 `day` 或 `night` 里，覆盖顶层的值。

### 颜色字段（`day` / `night` 里通用）

写颜色的时候一定要注意：**Android 里的 8 位色值是 `#AARRGGBB`，透明度 `AA` 在最前面！** 跟网页 CSS 的 `#RRGGBBAA` 是反着的，这个最容易写反。

比如：`#48FFFFFF` 是约 28% 不透明度的纯白，`#FFFFFFFF` 是完全不透明纯白。不带透明度的 6 位写法 `#RRGGBB` 也可以。

| 字段 | 说明 |
| --- | --- |
| `bg_top` / `bg_mid` / `bg_bottom` | 没放背景图时显示的竖向渐变背景色（上 / 中 / 下） |
| `scrim_top` / `scrim_bottom` | 盖在背景图上方的柔和渐变遮罩，图太花或太亮/太暗时调这个很管用 |
| `glass_tint` | 卡片、圆形按钮的玻璃底色（主要靠这里的透明度控制通透度） |
| `sheet_tint` | 半屏弹窗的玻璃底色，不填默认跟 `glass_tint` 一样 |
| `glass_edge` | 玻璃边缘那一圈细描边 |
| `glass_specular` | 玻璃顶部/受力侧的反光高光 |
| `input_bg` / `input_stroke` | 输入框、列表卡片底色和边框 |
| `divider_color` | 渐隐发丝分割线的中间色 |
| `danger_color` | 危险操作 / 错误态颜色（如删除按钮、验证码填错边框） |
| `primary_start` / `primary_end` | 大圆主按钮的渐变起止色 |
| `primary_stroke` | 大圆主按钮（以及头像外环）的描边色 |
| `primary_icon` | 大圆主按钮里的箭头颜色（或开启染色后的图标色） |
| `text_primary` / `text_secondary` / `text_hint` | 主文字 / 次要文字 / 提示占位文字 |
| `accent_text` | 强调色（忘记密码、切换模式、选中区号等） |
| `link_text` | 协议链接色，不填默认跟 `accent_text` 一样 |
| `bottom_icon` / `bottom_label` | 底部操作栏图标颜色（矢量/染色时生效）和文字颜色 |
| `text_shadow` | 落在背景图上的文字阴影（浅色主题通常配半透白，深色主题配半透黑） |

---

## 常见问题排查

- **在设置列表里看不到我的主题**
  检查一下是不是直接把图扔进 `zzz/themes/` 根目录了——必须再套一层主题文件夹（`zzz/themes/主题名/`）。也别以 `.` 开头命名文件夹。
- **改了 `theme.json` 但保存后提示颜色无效，或者没生效**
  先检查有没有漏引号、多逗号、或者写了 `//` 注释；再确认 8 位色值是不是把 `AA` 写在最前面（`#AARRGGBB`）。具体是哪一行解析报错，去 `高级 -> 实时运行日志` 里看 `ThemeManager` 相关的警告就行。
- **换了同名背景图或改完 JSON，画面没变**
  回到 **界面与主题配置** 再点一次 **保存并应用**，会强制清掉内存里的背景和图标缓存并重新加载。
- **玻璃卡片上的字看不清**
  如果图比较杂，不要一味把文字调刺眼，稍微把 `glass_tint` 的透明度（前两位 `AA`）往上加一点，或者把 `glass_blur_radius` 调到 `7 ~ 10`、压一下 `scrim_top / scrim_bottom`，质感通常比硬加不透明底色好看得多。
- **壁纸很好看，但卡片感觉太“糊”或太“实”**
  把 `glass_tint` 的 `AA` 降到 `30 ~ 50` 左右（比如 `#36FFFFFF`），模糊半径降到 `3 ~ 5`，通透感马上就出来了。
- **怎么打包分享给别人**
  直接把整个 `主题名/` 文件夹压缩成 `.zip` 就行，对方解压到自己的 `/sdcard/Android/media/com.tencent.mobileqq/zzz/themes/` 下，打开设置选中就能用。