# QQNT-Patcher

主人好喵！欢迎来到 QQNT-Patcher~ 这是一个专门给 Android QQNT 做修补、去签和跑脚本的小工具，不用 Root 也不用装 Xposed 或 LSPosed 框架就能直接用喵！

- Telegram 频道：[ZcraftMod](https://t.me/ZcraftMod)
- GitHub 仓库：[Cattafish/QQNT-Patcher](https://github.com/CattaFish/QQNT-Patcher)

---

## 项目简介

QQNT-Patcher 会在本地把官方 QQ 安装包拆开，通过直接修改 DEX 字节码加上各种实用功能，再搭配去签壳和 BeanShell 3 脚本环境重新打包，装上就能直接用。

---

## 实现原理

核心做法是直接修改官方 QQ 的 DEX 字节码，注入功能与去签模块后重新签名。

- **去签原理**：打包时会将原版 QQ 放进 `assets/Zcraft/meow.apk`，未改动的文件共用同一份数据，包体积只会增加改过 Dex 和新增的库的体积。运行时，`libzcraft.so` 和 Java 代理会拦截签名与安装包读取请求，让 QQ 看到内嵌的原版信息；新增的资源则通过 `PatchAssetHelper` 从外层读取。这样无需 Root 或 Xposed 框架即可安装使用。
- **签名方式**：重打包后无法保留腾讯签名，常规重签工具又会破坏上述共享数据布局，因此项目会直接将签名块原地写入 APK。配置正式密钥后使用 V2 + V3 轮换签名：Android 9 及以上可从旧 `testkey` 无缝覆盖升级到正式私钥，Android 7–8.1 仍兼容 V2；未配置时回退至本地 `debug.keystore`。
- **动态定位**：各功能的修改规则存放在 `rules/` 目录，主要依据相对固定的字符串特征查找目标类和方法，不写死混淆名称，QQ 升级后大多数规则仍可继续生效。
- **打包流程**：
  1. 检查构建工具，编译扩展代码；
  2. 提取原包信息，扫描 DEX 定位修改点；
  3. 修改目标 DEX（未变动的分包复用缓存）；
  4. 汇总 DEX、so 库、图标与配置；
  5. 拼装 APK 并原地写入签名。

---

## 兼容版本

- **支持版本**：QQ `9.2.90` ~ `9.5.5`
- **支持架构**：按原包自带的架构注入对应的 `libzcraft.so`。

---

## 当前功能

### 聊天增强
- **消息防撤回**：拦截私聊、群聊和漫游同步里的他人撤回；漫游同步会先查本地是否已有原消息，自己主动撤回正常放行，灰条支持点击跳回原消息。
- **闪照破解**：把收到的闪照和历史闪照转成普通图片，取消画廊大图的查看和保存限制。
- **发送者 QQ 版本识别**：在好友设置和群成员设置页面显示对方的客户端版本、系统、架构、发布渠道、捕获时间和历史捕获记录，未收录号段支持区间推测，并会自动从云端同步版本字典。
- **打开本地聊天记录**：在设置里输入好友 QQ、UID 或群号，直接调用官方界面查看本地保存的历史消息，就算被单删或已退群也能看。
- **修改图片外显**：自定义发送图片和商城大表情的外显文字（超 30 字自动截断），支持固定文本、从本地 `.txt` 词库（默认 `summary.txt`，支持自定义路径和生成示例）随机抽，或配 HTTP API（支持 JSON 字段提取和测试）自动获取。
- **Telegram 表情包**：读取本地外部表情包文件夹，支持 `.png/.jpg/.jpeg/.gif/.webp/.webm`（WebM 按需转码为透明 GIF89a 并独立优先队列调度），支持调整 3 到 8 列排版、一键归档根目录散落图片，也可以顺便隐藏官方商城表情和杂项入口。
- **表情允许保存到手机**：为聊天、频道、收藏（兼容新旧版管理页）和聊天记录表情 Tab 的各类表情补充「保存到手机」选项，支持商城大表情解密保存、批量保存、放行分区存储权限检查，以及单帧静态 GIF 自动转 PNG。
- **群文件显示下载次数**：读取群文件回包，在文件列表里直接显示下载次数，同时兼容经典群文件列表。
- **上传 APK 自动重命名**：发送本地 `.apk` 时自动按 `应用名_版本号.APK` 重命名，并清掉回包里被加上的 `.1` 等数字后缀。
- **消息复读**：支持左滑消息直接复读，或者在气泡旁边显示 `+1` 按钮点击复读。
- **语音转发**：长按语音气泡多出转发按钮，可以把语音转发给好友或群聊，支持附带留言。
- **文字表情混排**：输入框有文字或处于回复状态时，点击表情会先放进输入框，和文字一起发送，并避免点表情时自动清空回复条。
- **解除左滑回复限制**：允许对所有类型的消息左滑回复。
- **去除回复自动艾特**：引用回复消息时，不再自动往输入框里塞 `@`。
- **查看聊天记录回复图片**：允许查看聊天记录里引用的图片消息。
- **喵喵助手**：发消息前按自定义词条规则替换文字，还可以在句尾加上语气词、符号及自定义匹配正则。

### 净化与限制解除
- **屏蔽群聊 @全体成员**：过滤群聊 `@全体成员` 强提醒与横幅通知。
- **静默群待办强提醒**：屏蔽群待办通知弹窗。
- **隐藏主页横幅广告**：隐藏消息列表顶部的 VIP 续费、活动和游戏推广横幅，保留断网、通话、多端在线等系统提示条，并直接把对应的广告请求拦下来。
- **屏蔽超级 QQ 秀**：屏蔽新版 QQ 秀头像、资料卡形象、ZPlan 底层鉴权以及消息页/抽屉顶栏入口，同时保留抽屉大卡片点赞功能。
- **动态页直达空间**：点击底部「动态」直接内嵌显示新版 QQ 空间 FeedPro 页，兼容平板模式，支持点底栏回顶刷新、返回键透传、底栏红点过滤、主题实色顶栏与深色冷启动链接色修正，并支持免重启热切换。
- **隐藏空间广告**：隐藏 QQ 空间说说流和详情页底部的推广广告。
- **侧滑栏精简**：按需隐藏侧滑栏里的相册、收藏、文件、钱包、会员中心等常用入口与小金库等扩展入口，支持隐藏红点推广与推广副标题、自动清理多余分割线，并支持免重启即时生效。
- **查看被封禁群聊**：解除被封禁群聊进不去、看不了资料以及长按消息菜单被限制的问题。
- **去除相册扫码登录检验**：允许从相册选图或长按图片二维码完成登录授权，兼容旧版第三方 OpenSDK 扫码限制。
- **去除更新检测**：去掉关于页更新提示和强制更新弹窗，降级使用时不容易被强制踢下线。
- **强制平板模式**：把设备类型判定改成平板，开启双栏界面，重启 QQ 生效。
- **伪装非多窗口模式**：绕过分屏状态检测，解除分屏时无法扫码等功能的使用限制。
- **禁用内置浏览器网页拦截**：绕过 `c.pc.qq.com` 安全提示中转页，直接在内置浏览器打开第三方网页。

### 杂项与界面增强
- **更换应用图标与名称**：打包前把自定义 `.png/.webp` 图标和可选的 `names.txt` 放进 `icons/` 目录（支持 `文件名=显示名称` 绑定，也支持只填名称搭配默认图标），装上后在杂项设置里随时切换桌面图标和名字；透明背景图标会自动套纯白自适应底，也支持从相册选图创建桌面快捷方式。
- **账号备份管理**：备份与切换本地免登录凭证，支持附带设备参数（如 QIMEI）、恢复时可选清空应用数据重置、未备份提醒，以及可在「高级」分类里开关和自定义的 AES-256 加密保护。
- **Zzz 设置备份**：导出与导入 Zzz 模块开关和配置 JSON，支持本地目录、系统文件管理器另存/选取和剪贴板导入导出，导入时可选覆盖现有设置或合并还原。
- **自定义界面 (实验性)**：用液态玻璃风格重构登录、导流欢迎、注册、短信验证、上行短信、国家区号选择页、登录半屏弹窗及全局 `QQCustomDialog` / `ActionSheet`；内置「冰川蓝 / 樱落粉 / 星夜紫」三套主题，支持跟随 QQ 或强制浅色/深色、从 `zzz/themes/` 热加载外部主题包与背景/图标、生成示例主题和免退号页面预览。想自己做主题可以看 [主题制作指南](THEME_GUIDE.md)。
- **登录页设置入口**：在登录页底部功能栏加上 `Zzz` 设置按钮（默认开启，可在杂项设置中关闭）。
- **开启好友近况**：开启联系人页顶部的隐藏功能「好友近况」入口，兼容旧版与 `9.5.0+` 分组架构，返回联系人页可免重启即时刷新。
- **一键点赞**：在他人资料卡或访客 / 谁赞过我 / 我赞过谁页面点赞时，自动点满当日可赞次数。
- **突破非好友点赞上限**：将非好友每日可点赞次数上限提升至 50 次，并在发包时对超过 10 赞的请求自动分包发送。

### 脚本与设置
- **动态脚本**：内置 BeanShell 3 引擎，把脚本放进指定目录就能跑。支持消息收发监听、拍一拍/禁言/进退群监听、群管操作、发包、Cookie 与 RKey 获取、气泡长按菜单以及聊天界面的悬浮球快捷菜单；也支持构建前把脚本或 `.zip` 压缩包放进 `preset_plugins/` 自动预装。
- **设置、日志与更新**：在 QQ 原生设置页加上「Zzz」和「动态脚本」入口，接入设置搜索且支持结果置顶；Zzz 设置按「聊天 / 净化 / 杂项 / 高级」分类，高级页提供账号备份加密开关与密钥、Logcat 调试开关、实时运行日志（支持按级别筛选、复制或导出成文件）和检查更新。

---

## 外部目录与脚本编写

装好改过的安装包后，外部资源、备份和脚本统一放在手机存储的这个目录里：

```text
/sdcard/Android/media/com.tencent.mobileqq/zzz/
├── latest.log           # 在设置里导出生成的运行日志
├── subid_cache.json     # 已捕获的用户客户端 SubID 历史缓存
├── subid_dict.json      # 云端增量同步的 SubID 版本字典
├── summary.txt          # 本地图片外显词库，每行写一条文本
├── accounts/            # 账号登录凭证备份目录 (.zip)
├── backups/             # Zzz 设置导入导出备份目录 (.json)
├── themes/              # 自定义界面外部主题包目录
│   └── 示例主题/
│       ├── theme.json
│       ├── bg_login_portrait.png
│       └── icons/
├── stickers/            # 外部表情包目录，每个子文件夹是一个表情包
│   └── 示例表情包/
│       ├── __cover__.png
│       ├── 01.png
│       └── 02.webp
└── plugins/             # 动态脚本目录
    └── 示例脚本/
        ├── info.prop    # 脚本信息，包含 ID、名称等
        └── main.java    # 脚本入口源码
```

如果想把自定义桌面图标、名称配置或预设脚本直接打进包里，可以在构建前把图标图片（`.png/.webp`）和可选的 `names.txt` 放进项目根目录的 `icons/`，把脚本目录或压缩包放进 `preset_plugins/`。

### 怎么做主题

把主题文件夹丢进 `zzz/themes/` 就能直接在设置里切换，改完也不用重装 QQ，详见 [THEME_GUIDE.md](THEME_GUIDE.md)。

### 怎么写脚本

动态脚本的语法和接口直接沿用了 QFun 模块的规范，想自己写脚本可以直接参考 QFun 的官方文档：

- [QFun Plugin API 文档](https://github.com/oneQAQone/QFun/blob/main/doc/Plugin%20API.md)

---

## 环境准备

构建环境需要准备 Python 3、JDK 17、Android SDK 构建工具如 d8 和 apksigner，以及 curl。

### Linux 与 WSL 环境
```bash
sudo apt update
sudo apt install python3 openjdk-17-jdk android-sdk-build-tools curl -y
```

### Termux 环境
```bash
pkg update
pkg install python openjdk-17 d8 apksigner android-tools curl -y
```

---

## 快速开始

### 步骤 1：下载基础依赖库

在项目根目录下运行下面的命令，把需要的依赖下载到 `tools/` 目录：

```bash
mkdir -p tools

# 字节码解析与资源修改工具
curl -L -o tools/baksmali.jar https://bitbucket.org/JesusFreke/smali/downloads/baksmali-2.5.2.jar
curl -L -o tools/smali.jar https://bitbucket.org/JesusFreke/smali/downloads/smali-2.5.2.jar
curl -L -o tools/dexlib2.jar https://repo1.maven.org/maven2/org/smali/dexlib2/2.5.2/dexlib2-2.5.2.jar
curl -L -o tools/guava.jar https://repo1.maven.org/maven2/com/google/guava/guava/18.0/guava-18.0.jar
curl -L -o tools/arsclib.jar https://repo1.maven.org/maven2/io/github/reandroid/ARSCLib/1.4.0/ARSCLib-1.4.0.jar

# 脚本引擎与协议依赖
curl -f -L -o tools/bsh.aar https://repo1.maven.org/maven2/io/github/copylibs/beanshell-android-lambda/3.0.0.beta10/beanshell-android-lambda-3.0.0.beta10.aar
python3 -c "import zipfile, os; open('tools/bsh.jar', 'wb').write(zipfile.ZipFile('tools/bsh.aar').read('classes.jar')); os.remove('tools/bsh.aar')"
curl -L -o tools/dx.jar https://repo1.maven.org/maven2/com/jakewharton/android/repackaged/dalvik-dx/9.0.0_r3/dalvik-dx-9.0.0_r3.jar
curl -L -o tools/protobuf.jar https://repo1.maven.org/maven2/com/google/protobuf/protobuf-java/3.25.3/protobuf-java-3.25.3.jar

# Android 编译期桩库
curl -L -o tools/android.jar https://raw.githubusercontent.com/Sable/android-platforms/master/android-30/android.jar

# 正式签名与 V3 轮换依赖（仅使用自有私钥 / .signing/ 时需要）
curl -f -L -o tools/apksig.jar https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.3.0/apksig-8.3.0.jar
```

---

### 步骤 2：准备原生库与打包引擎

1. **准备 `tools/killer_lib`**：放好编译完成的各架构 `libzcraft.so`，或者直接从官方 Releases 下载解压。
2. **准备 `tools/neoapk.jar`**：放好编译完成的 NeoApk 单体 JAR 包。

---

### 步骤 3：放入原版 APK 并开始构建

把官方原版 QQ 安装包改名为 `QQ.apk` 放到项目根目录下：

#### 方式 A：默认带去签打包
内嵌官方原包并注入去签模块，免 Root 直接安装：
```bash
python3 patcher.py QQ.apk QQ_Patched.apk
```

#### 方式 B：Debug 签名打包
不注入去签壳也不嵌原包，直接使用 Debug 密钥签名，配置了 .signing/ 或正式密钥时同样走正式签名：
```bash
python3 patcher.py --signer=debug QQ.apk QQ_Patched.apk
# 也可以简写为
python3 patcher.py --no-killer QQ.apk QQ_Patched.apk
```

#### 方式 C：不签名打包
跳过签名步骤，方便后续自己签名：
```bash
python3 patcher.py --signer=none QQ.apk QQ_Patched.apk
# 也可以简写为
python3 patcher.py -n QQ.apk QQ_Patched.apk
```

#### 常用调试参数
```bash
# 清空构建缓存
python3 patcher.py --clean

# 跳过修改宿主 DEX，只编译注入扩展代码
python3 patcher.py --skip-dex-patch

# 只启用指定规则
python3 patcher.py --only "闪照"

# 跳过指定规则
python3 patcher.py --skip "群文件"

# 静态体检与离线回归测试
python3 scan_files.py --check
python3 tests/run_tests.py
```

#### 可选：自有私钥与 V3 轮换签名
- **默认回退**：未配置任何正式密钥时，本地构建会自动回退到 `tools/debug.keystore` 并打印警告；GitHub Actions 未配置 Secrets 时，产物文件名会自动带上 `_UNOFFICIAL_DEBUG` 后缀，不会与正式包混淆。
- **本地 `.signing/` 自动探测**：将 `release.p12`（或 `release.jks`）、`testkey.pk8`、`testkey.x509.pem`、`lineage.bin` 放进项目根目录 `.signing/`（已被 `.gitignore` 忽略），直接运行 `python3 patcher.py` 即可自动启用正式 V2 + V3 轮换签名。密钥库密码可通过环境变量 `PATCH_SIGN_KS_PASS` 提供，或运行到签名阶段时交互输入。
- **环境变量 / CI Secrets**：支持显式环境变量 `PATCH_SIGN_KS`、`PATCH_SIGN_ALIAS`、`PATCH_SIGN_KS_PASS`、`PATCH_SIGN_KEY_PASS`、`PATCH_OLD_PK8`、`PATCH_OLD_CERT`、`PATCH_SIGN_LINEAGE`、`PATCH_MIN_SDK`、`PATCH_ROTATION_MIN_SDK`（优先级高于 `.signing/`）。GitHub Actions 对应的 Secrets 为 `RELEASE_KEYSTORE_B64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`（可选）、`TESTKEY_PK8_B64`、`TESTKEY_CERT_B64`、`SIGNING_LINEAGE_B64`。

---

## 项目结构

```text
QQNT-Patcher/
├── pipeline/                      # 打包流程各个步骤的脚本
│   ├── __init__.py                # 主调度入口
│   ├── context.py                 # 构建参数与上下文
│   ├── features.py                # 功能开关与依赖关系
│   ├── killer_config.py           # 去签配置
│   ├── killer_payload.py          # 编译去签 Application DEX
│   ├── subid_sync.py              # 同步云端 SubID 字典
│   ├── stage1_prepare.py          # 阶段 1：检查环境与编译扩展代码
│   ├── stage2_rules.py            # 阶段 2：读取原包指纹并生成修改规则
│   ├── stage3_transform.py        # 阶段 3：批量修改目标 DEX
│   ├── stage4_pack.py             # 阶段 4：整理 DEX、so 库、资产和自定义图标
│   ├── stage5_sign.py             # 阶段 5：打包并签名
│   └── providers/                 # 不同签名模式的实现
├── rules/                         # 各功能的 DEX 扫描与插桩规则
├── src/                           # 注入进 QQ 运行的 Java 源码（含 uiengine/ 液态玻璃主题引擎）
├── compile_stubs/                 # 仅参与编译期 javac 的宿主桩类
├── tools/                         # 打包工具链与依赖库
│   ├── NeoPacker.java             # 负责流式打包、复用原包条目和 V2 签名
│   ├── IconManifestPatcher.java   # 修改 Manifest 和 resources.arsc 注入桌面图标与名称
│   └── RotationSigner.java        # 基于 apksig 原地注入 V2/V3 签名块与轮换链
├── killer/                        # 去签 Application Java 模板与 stub
├── killer_native/                 # libzcraft.so 的 C 源码与 xHook
├── assets/                        # 图标、内置主题和版本字典等静态资产
├── icons/                         # 打包时放入的自定义桌面图标与 names.txt
├── preset_plugins/                # 打包时预装的动态脚本目录
├── tests/                         # 离线 JVM 回归测试与运行时桩
├── DexPatcher.java                # 多线程反汇编、改 Smali 和重汇编 DEX
├── patcher.py                     # 构建入口脚本
├── scan_files.py                  # 上下文打包与发版静态体检脚本
├── DEVELOPER_GUIDE.md             # 开发与代码贡献指南
├── README.md
└── THEME_GUIDE.md                 # 自定义主题制作指南
```

---

## 鸣谢

- [qqDecoder](https://github.com/CattaFish/qqDecoder)：提供客户端 SubID 版本映射信息
- [NeoApk / NPatch](https://github.com/HSSkyBoy/NeoApk)：提供流式 ZIP 处理与 V2 签名实现
- [ApkSignatureKillerEx](https://github.com/CattaFish/ApkSignatureKillerEx)：提供免 Root 去签思路与底层拦截参考
- [QAuxiliary](https://github.com/cinit/QAuxiliary)：部分初期功能的参考
- [QFun](https://github.com/oneQAQone/QFun)：提供 QQNT 防撤回思路、脚本引擎与 API 设计参考
- [Smali / Baksmali / Dexlib2](https://github.com/JesusFreke/smali)：提供 DEX 反汇编与重汇编支持
- [ARSCLib](https://github.com/REAndroid/ARSCLib)：提供 Manifest 与资源表修改支持
- [apksig](https://android.googlesource.com/platform/tools/apksig/)：提供 APK Signature Scheme v2/v3 原地签名块与轮换链支持

---

## 免责声明

本项目仅供 Android 逆向学习、安全研究与技术交流使用，请勿用于任何违反法律法规或侵犯他人合法权益的场景，由此产生的一切后果由使用者自行承担。