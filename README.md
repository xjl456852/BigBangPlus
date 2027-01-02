<div align="center">

<img src="docs/app_icon.png" width="112" height="112" alt="万能分词 BigBangPlus Icon" />

# 万能分词 · BigBangPlus

**新一代 100% 全离线 Android AI 识图、无痕改字、防复制深度取词、离线全量词典与智能分词引擎**  
**Next-Generation 100% Offline Android AI OCR, Zero-Injection Seamless Visual Text Editing, Anti-Block Extraction, Offline Dictionaries & Smart Word-Segmentation Toolkit**

[![Latest Release](https://img.shields.io/github/v/release/xjl456852/BigBangPlus?color=00897B&logo=github&label=Release)](https://github.com/xjl456852/BigBangPlus/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/xjl456852/BigBangPlus/total?color=00796B&logo=github&label=Downloads)](https://github.com/xjl456852/BigBangPlus/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%20--%2017%20(API%2029--37)-3DDC84?logo=android&logoColor=white)](https://github.com/xjl456852/BigBangPlus)
[![16KB Page Size](https://img.shields.io/badge/16%20KB%20Page%20Size-Native%20Compliant-00BFA5)](#)
[![OCR](https://img.shields.io/badge/Offline%20OCR-PaddleOCR%20PP--OCRv6__medium%20(50%20Langs)-283593)](#)
[![Offline Dict](https://img.shields.io/badge/Offline%20Dict-310k%2B%20CN%20%2B%20ECDICT-00695C)](#)
[![Segmenter](https://img.shields.io/badge/Offline%20NLP-Jieba%20350k%20%2B%20HMM-3949AB)](#)
[![Author](https://img.shields.io/badge/Author-%E8%A7%A3%E6%B1%9F%E7%A3%8A-1A237E)](https://github.com/xjl456852/BigBangPlus)

<p>
  <a href="https://github.com/xjl456852/BigBangPlus/releases/latest">⬇️ 下载最新 APK</a> •
  <a href="#-中文文档">中文文档</a> •
  <a href="#-english-documentation">English Docs</a> •
  <a href="#-架构与工作原理--architecture">核心架构</a> •
  <a href="#-编译指南--build-from-source">编译构建</a> •
  <a href="#-给作者加鸡腿--support-the-author">给作者加鸡腿 🍗</a>
</p>

<img src="docs/hero_banner.jpg" width="100%" alt="万能分词 BigBangPlus Banner" />

</div>

---

## ⬇️ 下载成品安装包 / Download APK

👉 前往 **[GitHub Releases 最新版](https://github.com/xjl456852/BigBangPlus/releases/latest)** 直接下载单文件免配置安装包（应用内亦内置自动检测更新与商店通道跳转）：

- **安装包格式**：`WanNengFenCi_*_PPOCRv6_medium_arm64.apk`（`arm64-v8a`，单 APK 内置全部离线 OCR 模型 + Jieba 35 万词库 + 31 万条离线中文词典/成语/注音库 + 全量离线 ECDICT 英汉词典）
- **独立包名**：`com.xjl.bigbangplus`（与原版 BigBang 完全独立，云端构建与本地包签名一致，支持直接覆盖升级且不丢历史与收藏数据）
- **Android 17 / 16 KB 内存页**：全部原生 `.so` 均通过 `zipalign -P 16` 严格校验，零兼容性弹窗

---

<a name="-中文文档"></a>
## 🇨🇳 中文文档

### ✨ 为什么打造「万能分词 (BigBangPlus)」？

手机上大量 App（如企业安全软件、金融/银行应用、聊天工具、防泄密客户端与系统应用分身等）禁止复制粘贴、禁截屏、后台劫持剪贴板或屏蔽系统无障碍节点；而早年的经典取词工具早已停更，既不兼容 **Android 15–17（16 KB 内存页）**，又充斥着失效接口与后台轮询耗电。

**万能分词（BigBangPlus）** 由 **解江磊** 深度重构并持续演进（独立包名 `com.xjl.bigbangplus`），将 **全离线旗舰 AI 识图、免注入像素级无痕改字、防禁止截屏多引擎、离线全量中英词典/成语/发音、智能分词、全自动剪贴板永久收藏库与跨用户万能粘贴** 融为一体——**零广告、零数据上传、空闲零耗电、严格尊重系统自启动开关、支持免 Root Shizuku 与 Root (SukiSU Nova) + Vector 全场景增强**。

---

### 🚀 核心亮点一览

| 模块 | 能力特性 | 技术细节 |
| :--- | :--- | :--- |
| **🎨 免注入画面无痕改字（旗舰能力）** | **不改原应用、不依赖注入，改后保存如同原生界面自带文字** | **原字位像素克隆（`体:原字★`）+ 同屏数字采集 + 本机目标应用原字库自动匹配**，新打字符与原图 100% 像素级重合；支持**安全空白跑道智能横向延展**（加长位数不压扁）、**左右拖柄「调框」缩选范围**、**自由「框选改」/「+加字」**、**PS 级色板/16进制/点屏吸管取色**、**微信彩色表情原图精灵保留**、**单行省略号保留**、**纯净「隐藏框」预览**与**无悬浮球全分辨率无痕保存** |
| **🧠 全离线旗舰 OCR + 极简去杂选框** | **50 种语言高精度识图，极简框 / 全部框一键切换，支持滑选与反选** | 内置 **PaddleOCR `PP-OCRv6_medium`**（34.5M 参数）+ **ONNX Runtime** + **OpenCV**，后台预热秒启；**极简框**基于像素墨水密度与重叠去重精准过滤空框杂框，自动剥离右侧误吞的灰色 `>` 箭头；**混合无障碍 + 漏框补齐**兼顾速度与完整性；支持长按连续滑选、底部一键**反选**、水印滤除与零 Toast 遮挡 |
| **📸 智能多引擎防黑屏截屏** | **自动识别禁截屏页面并切换引擎，长按截屏可手动选模式** | 内置普通截屏、特权截屏与 **`DisableFlagSecure` 防黑屏截屏引擎**，普通页面极速截取，遇到禁止截屏/黑屏应用自动切至突破引擎；截屏瞬间自动隐藏自身悬浮球与侧边条 |
| **📖 全量离线中文字典·词典·成语·英汉音标发音** | **断网秒查汉字/词语/成语/整句注音与英文音标，支持英美双音朗读** | 纯 Android 内置 SQLite（零额外 `.so`，16 KB 绝对安全），内置 **新华字典（2.67 万字，含部首/笔画/繁体/组词）+ 现代汉语词典（26.4 万词）+ 成语大词典（3.09 万条，含出处/例句/首字母反查）+ 15.3 万整句注音 + 全量离线 ECDICT 英汉词典（音标 + 发音）**，`<1ms` 秒出结果 |
| **🌐 10 语种智能翻译下拉 + 搜索引擎速切** | **翻译直选 10 语种，中译英出词后自动展示英音/美音朗读** | 翻译与中文字典双标签一键切换，联网自动级联 **Bing LLM（国内直连）→ Google GTX → MyMemory → 有道**；内置浏览器顶栏 `🔍` 下拉即切即存并支持自定义引擎，**长按分词搜索图标**亦可速切 |
| **📋 全自动静默剪贴板历史 + 永久收藏 + 反劫持盾** | **连续复制无感自动入库，支持文字/图片/文件、收藏过滤与列表一键粘贴** | 特权 `IClipboard` 守护进程 + 零抢焦事件感知，连续复制静默入库且**绝不打断便签选字菜单**；精准区分含空格/不可见字符内容；新增独立**永久收藏**按钮与收藏/置顶/搜索组合过滤；内置主动**反剪贴板劫持盾**，拦截防复制软件的假文本覆盖并自动恢复真文本 |
| **⚡ 5 层自校验万能粘贴 + 双击输入框零误触** | **微信/分身/密码框精准单次粘贴，也支持拨号盘等无输入框页面** | 结合 **Vector 进程内直写 + 无障碍 + Root/Shizuku HID 按键回填**，单次 ACK 确认杜绝连粘 2 遍；支持 **ColorOS 系统分身（USER 999）跨用户中继共享主历史库**；防误触算法彻底屏蔽便签/微信公众号选字与拖光标误弹 |
| **✂️ 全离线智能分词 + 空格/换行开关** | **毫秒级精准分词，跨行滑选不断档，默认保留原文空格** | 内置 **Jieba 35 万词库 + HMM 维特比算法** + URL/邮箱/日期/代码正则预保护；底栏与极速浮窗均支持**空格保留开关（默认开）**、换行开关、标点开关与顶栏 **`典`** 快捷查词 |
| **📂 应用缓存探测 & 指定目录另存为** | **专治微信/企业微信无「保存」按钮且文件管理器找不到的缓存文件** | 历史页 **`📂 缓存`** 或功能抽屉一键进入：扫描前台 App 的 `Android/data` 与 Root `/data/data` 最近文件，按**文件头魔数**自动识别无后缀图片/PDF/Office/音视频并支持 **SAF 指定目录另存为**与正常分享 |
| **📜 无缝连续滚动采集** | **自然下滑无需停顿，后台双线程自动去重拼接** | 异步**生产者-消费者流水线**：无障碍 + Shizuku 双通道高速采样、`<1ms` 画面差异去重、近似句智能去重与边缘残行修复 |
| **🫧 永不掉线贴边侧边条 & 严格自启动管控** | **支付宝/支付页常驻可见，横竖屏独立记忆位置，自启动开关真实生效** | 采用系统无障碍穿透级 **`TYPE_ACCESSIBILITY_OVERLAY`** + 横竖屏独立记忆靠边位置；精简交互去掉多余开关；严格联动系统自启动配置，开启可正常开机启动、关闭后重启绝不偷跑 |
| **🚀 智能双通道版本更新 + 商店上架合规双模式** | **国内高速镜像 + GitHub 双源检测更新，自动适配各大应用商店规范** | 自动识别安装来源（华为/OPPO/小米/vivo/荣耀/应用宝/酷安/Google Play 等），商店渠道优先直跳对应商店更新，独立版支持多线路加速下载、**APK 证书签名固定 + SHA-256 双重校验**与后台覆盖安装；内置 `storeRelease` 商店专用构建档位自动移除安装未知应用权限 |

---

<a name="-架构与工作原理--architecture"></a>
### 🏗️ 架构与工作原理 / Architecture

```mermaid
flowchart LR
    A["任意 App / 系统分身<br/>(微信 / 支付宝 / 银行 / 防复制软件)"] --> B{"智能感知路由"}
    B -->|"开放无障碍节点"| C["无障碍极简去杂 + 后台漏框补齐<br/>(0% 空闲功耗 · 事件驱动)"]
    B -->|"屏蔽节点 / 禁截屏 / 自绘页"| D["多引擎截屏<br/>(常规 / 特权 / DisableFlagSecure)"]
    D --> E["定格原图 0px 视觉选框"]
    D --> F["异步连续滚动队列"]
    E --> G["离线 AI 引擎<br/>PaddleOCR PP-OCRv6_medium"]
    F --> G
    C --> H["TextVault 剪贴板历史 & 永久收藏<br/>(静默同步 · 反劫持盾 · 缓存探测)"]
    G --> H
    C --> V["🎨 免注入无痕改字引擎<br/>(原字位克隆 · 应用原字库 · 智能延展 · 调框)"]
    E --> V
    H --> I["Jieba 35万词离线分词<br/>(保留空格 / 连续滑选 / 搜索引擎)"]
    I --> K["全量离线中英词典·成语·音标·朗读"]
    I --> L["10语种智能翻译 + 离线 ECDICT"]
    H --> M["5层自校验万能回填粘贴<br/>(单次 ACK / 跨用户中继)"]
```

---

### 📱 上手指南（3 步起飞）

1. **安装并授权基础权限**：安装 `万能分词` 后，在 **设置中心** 开启 **无障碍服务** 与 **悬浮窗权限**（若手机已 Root 或激活 **Shizuku**，点一下 **「Root / Shizuku 授权」** 即可自动放行 Android 受限设置并一键恢复无障碍）。
2. **开启侧边悬浮条**：开启悬浮窗后自动贴边收纳为极简细线，横竖屏各自独立记住左右边与高度，且可在支付宝等界面正常显示。
3. **随处取词、无痕改字、查词典与极速粘贴**：
   - **轻点悬浮条 → `全局` / `滚动` / `OCR` / `截屏`**：普通页面秒出「极简框」（可切「全部框」），长按连续滑选或一键反选；点击 **`改字`** 即可进入免注入无痕改字（支持点击任意框、**`调框`** 拖柄微调、**`框选改`**、**`+加字`**、**`隐藏框`** 预览与 **`无痕保存`**）；长按 **`截屏`** 可切换截屏引擎。
   - **分词与全离线词典**：选中词句后点顶栏 **`典`** 即离线查询 **新华字典 / 现代汉语词典 / 成语大词典（带声调拼音）** 与 **ECDICT 英汉音标发音**；点翻译图标下拉直选 **10 种语种**；长按搜索图标速切搜索引擎。
   - **输入框双击 / 历史一键粘贴**：在任意输入框快速双击，或在侧边条点 **`历史`**，均可按关键词、**收藏**、**置顶**快速筛选，一键**粘贴**、**分词**、**复制**或进入 **`📂 缓存`** 探测另存文件。
   - **检测更新**：在 **设置中心 → 其他 → 检测更新**（或顶栏更新胶囊 / 关于弹窗）随时一键检查新版本。

---

<a name="-编译指南--build-from-source"></a>
### 🛠️ 编译指南 / Build from Source

仓库已包含完整的 `PP-OCRv6_medium` 离线模型、Jieba 35 万词库、全量离线中文词典/成语/注音库、全量离线 ECDICT 词典及开源几何/DIN 字体，克隆后即可直接构建：

- **环境要求**：JDK 17+（已在 JDK 21 验证）、Android SDK（API 35 + Build Tools 36.0.0）、Gradle 8.10.2（Wrapper 已内置）

```bash
git clone https://github.com/xjl456852/BigBangPlus.git
cd BigBangPlus

# 1. 标准直装版（含应用内多线路下载与覆盖安装）
# Windows PowerShell
$env:ANDROID_HOME="D:\soft\sdk"
.\gradlew.bat :app:assembleDebug --no-daemon

# Linux / macOS
export ANDROID_HOME=~/Android/Sdk
./gradlew :app:assembleDebug --no-daemon

# 2. 应用商店上架合规版（自动移除 REQUEST_INSTALL_PACKAGES，仅跳应用商店更新）
.\gradlew.bat :app:assembleStoreRelease --no-daemon
```

- 仓库内置 **GitHub Actions** 自动构建工作流：推送 `v*` 标签后将自动完成编译、16 KB 对齐检验、签名校验并发布至 GitHub Releases。

---

<a name="-english-documentation"></a>
## 🇺🇸 English Documentation

### Overview

**BigBangPlus (万能分词)** is a modernized, independent, **offline-first** Android text-extraction, AI OCR, zero-injection visual text editing, offline dictionary, and smart word-segmentation toolkit authored by **Xie Jianglei (解江磊)**. Built natively for **Android 10–17** (100% **16 KB ELF page-size** compliant), it solves real-world mobile text barriers across anti-copy apps, `FLAG_SECURE` screens, obfuscated Accessibility trees, dual-app sandboxes, and clipboard-hijacking apps.

### Key Highlights

- **Zero-Injection Seamless Visual Text Editing**: Edit, erase, or add text over any screen without root or app injection (100% HMA-OSS safe). Features pixel-level native glyph cloning, on-device target-app APK font matching, automatic horizontal expansion into uniform background runways, interactive edge-handle box trimming, freehand box-select, PS-grade HSV/HEX/screen-eyedropper color picker, inline colorful emoji sprite preservation, single-line ellipsis preservation, clean chrome-free preview, and full-resolution export.
- **100% Offline Flagship OCR & Ultra-Clean Box Filtering**: Powered by **PaddleOCR `PP-OCRv6_medium`** (50 languages) on **ONNX Runtime** + **OpenCV** with background prewarming, ink-density deduplication, trailing chevron auto-trimming, hybrid missing-box gap-fill, swipe multi-select, invert selection, watermark filtering, and continuous scroll capture.
- **Smart Multi-Engine Screenshot (`DisableFlagSecure`)**: Automatically adapts between standard, privileged, and `DisableFlagSecure` capture modes (plus long-press manual mode selection) while hiding its own floating overlays.
- **Complete Offline Chinese & English Dictionaries with Pronunciation**: Pure SQLite (zero extra `.so`) bundling **Xinhua Dictionary (26.7k Hanzi)**, **Modern Chinese Dictionary (264k words)**, **Idiom Dictionary (30.9k idioms)**, **152.8k sentence-level Pinyin annotations**, **ECDICT** with IPA phonetics & UK/US speech playback, plus a 10-language translation dropdown and persistent search engine switcher.
- **Silent Clipboard Vault, Permanent Favorites & Anti-Hijack Shield**: Background `IClipboard` monitoring archives copied text (preserving exact whitespace/invisible characters), images, and files without disrupting native text-selection toolbars; includes permanent Favorites filtering, active anti-clipboard-hijack protection, 5-tier single-ACK universal paste (with `USER 999` multi-app relay), and SAF-powered App Cache Sniffing.
- **Dual-Mode Update Checker & App-Store Compliance**: Fast parallel update checking across China CDN mirrors (`version.json`) and GitHub Releases; auto-detects installing app stores (Huawei/OPPO/Xiaomi/vivo/Honor/CoolApk/Google Play, etc.) to redirect store installs cleanly while giving direct installs accelerated download with signing-certificate pinning & SHA-256 verification, plus a dedicated `storeRelease` build type with zero `REQUEST_INSTALL_PACKAGES` permission.
- **Native Android 17 16 KB Alignment & Strict Autostart Respect**: All `arm64-v8a` `.so` libraries pass `zipalign -P 16`, event-driven `TYPE_ACCESSIBILITY_OVERLAY` edge sidebar with per-orientation memory, and strict respect for system autostart toggles.

---

<a name="-给作者加鸡腿--support-the-author"></a>
## 🍗 给作者加鸡腿 / Support the Author

- **作者 / Author**：**解江磊 (Xie Jianglei)**
- **开源仓库 / Repository**：[https://github.com/xjl456852/BigBangPlus](https://github.com/xjl456852/BigBangPlus)

本项目完全开源免费、无广告、无数据上传。如果 **万能分词 (BigBangPlus)** 帮你解决了工作或生活中的取词烦恼，欢迎给仓库点个 ⭐ **Star**，或者扫码给作者加个鸡腿！

If **BigBangPlus** saves you time and frustration, feel free to leave a ⭐ **Star** on GitHub or buy the author a drumstick below!

<div align="center">
  <img src="docs/donate_qr.png" width="520" alt="给作者解江磊加鸡腿收款码 (微信 / 支付宝)" />
  <br/>
  <sub>微信支付 / 支付宝均可扫码支持 · 感谢您的鼓励与支持！</sub>
</div>

---

## 🙏 致谢 / Acknowledgments

- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) (`PP-OCRv6_medium`) & [RapidOCR](https://github.com/RapidAI/RapidOCR)
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) & [OpenCV](https://opencv.org/)
- [Jieba Analysis](https://github.com/huaban/jieba-analysis)
- [Plus Jakarta Sans](https://github.com/tokotype/PlusJakartaSans) & [DINish](https://github.com/playbeing/dinish) (SIL OFL 1.1)
- [chinese-xinhua](https://github.com/pwxcoo/chinese-xinhua), [pinyin-data](https://github.com/mozillazg/pinyin-data), [phrase-pinyin-data](https://github.com/mozillazg/phrase-pinyin-data) & [ECDICT](https://github.com/skywind3000/ECDICT)
- [Shizuku](https://github.com/RikkaApps/Shizuku)
- Inspired by the classic open-source Android BigBang concept, thoroughly rebuilt for the modern Android 17 & offline AI era.
