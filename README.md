# OASX-M · 阴阳师安卓端自动刷本

只做两件事：**八岐大蛇御魂（队长/队员）** 和 **当期爬塔活动** 的自动刷取。
装在手机上自己跑，**不用电脑、不用模拟器、不用 root**。

| 首页 | 悬浮面板 |
| :--: | :--: |
| ![首页](docs/screenshot-main.jpg) | ![悬浮面板](docs/screenshot-panel.jpg) |

> 悬浮球挂在游戏上层，点开是一张小卡片：模式 / 次数 / 开始。
> 跑起来球面上直接显示 `已完成/总数`。

---

## 一、用途与功能

### 用来干什么

阴阳师刷御魂、刷爬塔是个纯重复劳动：开战 → 打完 → 点继续 → 点结算 → 再开战。
这个 App 就用无障碍手势替你点这几下，并且**只在认得出画面的时候才点**，
认不出就等着，绝不盲点。适合一边刷本一边干别的，或者晚上挂着刷。

### 支持的玩法

| 模式 | 用途 | 它做哪几步 |
| --- | --- | --- |
| **爬塔**（活动） | 当期活动的战斗准备页 | 认「挑战」按钮 → 开战 → 打完点结算 → 再挑战 |
| **御魂 · 队长** | 自己建的组队房间 | 点「挑战」开战 → 胜利界面点继续 → 结算界面点福袋 |
| **御魂 · 队员** | 已经在别人队伍里 | 只做「胜利 / 结算」两下继续，开战交给队长 |

### 功能特点

- **只刷不配置**：没有一大堆开关，只有「模式 / 次数 / 开始 / 停止」，跑满次数自动停。
- **认图开战**：不写死坐标，按屏幕比例算位置；认的是右下角那个菱形「挑战」按钮 + 灰色的不可点状态。
- **认图过场**：胜利界面认太鼓（三巴纹红鼓），结算界面认红福袋，两个一起盯，鼓一闪而过也不会卡。
- **认不到就等**：任何一步识别不到目标就继续轮询，不会乱点把界面点飞。
- **禁区保护**：左下角的自动 / 自动挑战 / 语音 / 聊天 / 倍速 / 阵容是禁点区，
  中下部队友头像区也会避开（点开就是个人资料，一开就卡住）。
- **节奏可调**：开战前等待、胜利等待、结算等待、场间休息、每几场长休，都是区间随机；
  面板里有 `连贯 / 默认 / 慢一点` 三套预设，跑起来之前随便改，跑着的时候不允许改。

- **白天 / 黑夜双主题**：参考 Photoshop 界面配色，右上角一键切换并记住。
- **识图探针**：首页自带一个探针页，把当前画面的文字和坐标全列出来，认得不对时用它校准。

### 不做什么

- 不补体力、不买门票、不换阵容、不自动匹配队友 —— 这些还得你自己来。
- 不注入游戏进程、不读内存、不改包，只走「录屏 + 系统无障碍手势」。
- 只支持国服横屏全屏的《阴阳师》，其它游戏和竖屏界面不适用。

---

## 二、代码来源

**本项目是在 [OnmyojiAutoScript](https://github.com/runhey/OnmyojiAutoScript)（OAS）的基础上重新实现的安卓端版本**，
App 首页也是这么写的（「基于 OnmyojiAutoScript 制作的阴阳师轻量自动化脚本」）。

具体关系：

- **思路与行为设计**来自 OAS（GPL-3.0）：
  「点击随机化」这一整套做法是对着它一条条对齐的 ——
  取 3 个均匀随机数求平均近似正态、区域内正态分布落点、随机按压时长、批次间强制长休。
  `core/Human.kt`、`core/Tuning.kt` 里的注释写明了对应关系。
  识图找控件再点击的流程、认不到就不动的手感，也都沿自 OAS。
- **代码**：OAS 是 Python + ADB + Windows 桌面端，本项目是 **Kotlin + 无障碍服务 + 纯手机端**，
  平台和语言完全不同，代码是按 OAS 的设计重新写的，没有逐行翻译。
- **[Alas](https://github.com/LmeSzinc/AzurLaneAutoScript)**：OAS 的上游框架，间接参考。

**许可证**：OAS 是 GPL-3.0，本项目同样以 GPL-3.0 发布，符合其传染性要求。
如果后续有代码直接搬自 OAS，也必须保持 GPL-3.0，不能改成其它协议。

识图模板（`app/src/main/assets/*.png`）是从本机游戏画面里裁出来的小图块，
只含按钮/图标本身，用于图像匹配。

更细的实现说明（认图流程、禁区划分、参数含义）整理在 [docs/DESIGN.md](docs/DESIGN.md)。

---

## 三、适用环境

### 运行环境

| 项 | 要求 |
| --- | --- |
| 设备 | **安卓手机 / 平板真机**，不需要 root，不需要 ADB，不需要连电脑 |
| 系统 | Android 8.0（API 26）及以上（targetSdk 35）；开发与测试在 Android 15（API 35）的 1280×720 横屏环境完成 |
| 游戏 | 国服《阴阳师》，**横屏全屏**运行 |
| 分辨率 | 识图模板按 720 高度的画面裁取，运行时按**画面短边**（`min(宽, 高)`）等比缩放匹配；1280×720 与 1920×1080 最稳 |
| 网络 | 只影响游戏本身；本工具全程离线，不联网、不上传任何数据 |
| 必需权限 | 悬浮窗、无障碍服务、屏幕录制（MediaProjection） |
| 不需要 | root、Xposed、电脑、模拟器、Google 服务（文字识别用的是离线模型） |

> 模拟器上也能装，但本项目本来就是为「脱离电脑」写的，真机收益最大。

### 构建环境

| 项 | 版本 |
| --- | --- |
| JDK | 17 |
| Android SDK | Platform 35 / Build-Tools 35.0.0 |
| Gradle | 8.9（Wrapper 未入库，用本机 gradle 即可） |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.21 |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 |

---

## 四、用什么做的

- **语言**：Kotlin（100%，无 Java 业务代码）
- **平台**：Android 原生，`Activity + ViewBinding + 自定义悬浮窗 View`，没有用 Compose / Flutter / Unity
- **构建**：Gradle Kotlin DSL（`build.gradle.kts`）+ Android Gradle Plugin 8.7.3
- **异步**：Kotlin Coroutines（`Dispatchers.Default` 单协程跑主循环）
- **画面采集**：`MediaProjection` + `ImageReader`（`capture/ScreenGrabber.kt`），前台服务驻留
- **点击执行**：`AccessibilityService.dispatchGesture()`（`service/AutoAccessibilityService.kt`），
  走的是系统手势通道，不是 `input tap`
- **图标识别**：手写归一化互相关（NCC），缩到 1/4 分辨率灰度图 + 积分图加速，
  整屏扫一遍几十毫秒，纯 CPU、无第三方视觉库（`vision/IconMatch.kt`）
- **文字识别**：ML Kit `text-recognition-chinese`（离线中文模型，不依赖 GMS），只作兜底
- **依赖**：AndroidX Core/AppCompat、Material Components、Lifecycle、Coroutines，加上面这个 ML Kit，没有别的

### 目录

```
app/src/main/java/com/yysauto/
├── core/          Engine 主循环 · Tuning 参数 · Human 人类化输入 · Regions 有效区/禁区 · Rhythm 节奏
├── vision/        IconMatch 图标匹配 · Ocr 离线文字 · Keywords 词表
├── service/       无障碍点击服务 · 录屏前台服务
├── capture/       取帧
├── ui/            Overlay 悬浮球 + 小卡片 · Palette 配色
└── MainActivity / SimActivity（自测假战斗）/ ProbeActivity（识图探针）
app/src/main/assets/   icon_win.png（胜利鼓）· icon_settle.png（结算福袋）· icon_event_challenge.png（活动挑战）
```

---

## 五、构建与安装

```bash
# 项目根目录，local.properties 里写好 sdk.dir
gradle :app:assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk

# 装上（手机连电脑那一次也可以用 adb install）
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 首次使用（只需一次）

1. 打开 App → **悬浮窗权限** → 允许。
2. **无障碍** → 找到「OASX-M 点击服务」→ 打开。
3. **屏幕识别授权** → 系统弹「立即开始」→ 同意（Android 14+ 每次重启 App 都要点一次）。

### 每次使用

1. 游戏里先把页面停在对应位置：
   - 爬塔：活动战斗准备页（有「挑战」按钮那一页）
   - 御魂·队长：自己建的组队房间（有右下角「挑战」）
   - 御魂·队员：已经在别人的队伍里，等队长开战
2. 点小圆球展开卡片 → 选模式 → 填次数 → **开始**。点「收起」缩回球，球上显示 `已完成/总数`。
3. 跑满次数自动停；中途想停：点球 → 停止。

---

## 六、识图不对时怎么校准

首页 →「识图探针」：把当前画面的文字和坐标全列出来，`开战→ / 结算→` 标的是真正会被点的目标。

| 症状 | 怎么改 |
| --- | --- |
| 胜利 / 结算认不到 | 换一张干净的鼓 / 福袋截图，替换 `assets/icon_win.png`、`assets/icon_settle.png`（裁紧，只留图标） |
| 文字被认歪 | 改 `vision/Keywords.kt` 词表 |
| 按钮位置不对 | 改 `core/Regions.kt` |
| 等太急 / 太慢 | 浮窗右上角「节奏」里改，有五套参数可调 |

### 离线验证模板（不用装包上机试）

`tools/` 下两个脚本模拟 App 里 `IconMatch` 的完整流程
（长边缩 1280 → 1/4 降采样 → 按帧短边/720 缩放三档 → ROI 滑窗算 NCC），
可以直接在电脑上判断模板还能不能认到：

```powershell
# 校验：输出了每个模板的 NCC 分数（阈值 0.80，挑战类 0.84，活动页挑战 0.72）
python tools\template_check.py ..\shots\game1.png

# 重裁：参数是 截图 模板名 左 上 右 下（相对坐标 0~1）
# 默认只看不写，确认后加 --save 才写入 assets
python tools\template_crop.py ..\shots\new.png icon_settle 0.30 0.52 0.62 0.88
```

**裁剪时最要注意宽高比**：App 里模板按"帧短边/720"整体缩放，不会单独拉伸，
宽高比和游戏里不一致时 NCC 永远到不了阈值。曾经 `icon_challenge.png` 是
135x109（比例 1.24），而真实按钮是 94x98（比例 0.96），差了 20%，
这个模板一次都没认到过。

另外福袋模板要**裁掉底座**：结算界面福袋贴底时下面会被切掉，
带底座的模板一切边分数就掉。现在只保留永远可见的上半部分，切掉 35% 仍有 0.987。

---

## 七、已知限制

- 识图模板是从 1280×720 截取的，按画面短边等比缩放匹配；分辨率差异很大时建议重新裁模板。
- 不支持体力和门票自动补充，用光会停在提示上并写日志。
- 队长模式不负责匹配队友；「自动挑战」开着的时候本工具只做胜利/结算两下。
- 游戏版本更新导致界面改版时，模板和坐标可能需要重新校准。
- 活动换期后爬塔的「挑战」按钮位置可能变化，需要重新裁 `icon_event_challenge.png`。

---

## 八、免责声明

- 本项目**仅供学习与交流**，用于研究 Android 无障碍服务、画面识别与自动化输入。
- 使用自动化工具可能违反游戏的用户协议，**账号风险由使用者自行承担**，作者不承担任何责任。
- 本项目不收集、不上传任何数据；除游戏本身的网络连接外，App 不访问网络。
- 本项目免费开源。如果你在任何渠道花钱买到了它，请去退款。

---

## 九、许可

[GNU General Public License v3.0](LICENSE) © 2026 Rantera

本项目基于 [OnmyojiAutoScript](https://github.com/runhey/OnmyojiAutoScript)（GPL-3.0）的设计重新实现，同样以 GPL-3.0 发布。

---

> 本项目全部使用 **DeepSeek V4.1 Flash** 制作。

