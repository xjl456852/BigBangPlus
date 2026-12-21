<div align="center">

<img src="docs/app_icon.png" width="112" height="112" alt="万能分词 BigBangPlus Icon" />

# 万能分词 · BigBangPlus

**新一代 100% 全离线 Android AI 识图、防复制深度取词、离线全量词典与智能分词引擎**  
**Next-Generation 100% Offline Android AI OCR, Anti-Block Text Extraction, Offline Dictionaries & Smart Word-Segmentation Toolkit**

[![Release](https://img.shields.io/badge/Release-v2.10.3-00897B?logo=github)](https://github.com/xjl456852/BigBangPlus/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%20--%2017%20(API%2029--37)-3DDC84?logo=android&logoColor=white)](https://github.com/xjl456852/BigBangPlus)
[![16KB Page Size](https://img.shields.io/badge/16%20KB%20Page%20Size-Native%20Compliant-00BFA5)](#)
[![OCR](https://img.shields.io/badge/Offline%20OCR-PaddleOCR%20PP--OCRv6__medium%20(50%20Langs)-283593)](#)
[![Offline Dict](https://img.shields.io/badge/Offline%20Dict-310k%2B%20CN%20%2B%20ECDICT-00695C)](#)
[![Segmenter](https://img.shields.io/badge/Offline%20NLP-Jieba%20350k%20%2B%20HMM-3949AB)](#)
[![Author](https://img.shields.io/badge/Author-%E8%A7%A3%E6%B1%9F%E7%A3%8A-1A237E)](https://github.com/xjl456852/BigBangPlus)

<p>
  <a href="https://github.com/xjl456852/BigBangPlus/releases/latest">⬇️ 下载最新 APK (v2.10.3)</a> •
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

👉 前往 **[GitHub Releases (v2.10.3)](https://github.com/xjl456852/BigBangPlus/releases/latest)** 直接下载单文件免配置安装包：

- **安装包名**：`WanNengFenCi_v2.10.3_PPOCRv6_medium_arm64.apk`（`arm64-v8a`，单 APK 内置全部离线 OCR 模型 + Jieba 35 万词库 + 31 万条离线中文词典/成语/注音库 + 全量离线 ECDICT 英汉词典）
- **独立包名**：`com.xjl.bigbangplus`（与原版 BigBang 完全独立，支持直接覆盖升级）
- **Android 17 / 16 KB 内存页**：全部 4 个原生 `.so` 均通过 `zipalign -P 16` 严格校验，零兼容性警告

---

<a name="-中文文档"></a>
## 🇨🇳 中文文档

### ✨ 为什么打造「万能分词 (BigBangPlus)」？

手机上大量 App（如企业安全软件、聊天工具、自研防泄密应用、最新微信与系统应用分身等）禁止外部粘贴、禁用剪贴板甚至屏蔽系统无障碍文本节点；而多年前的经典取词工具早已停更，既不兼容 **Android 15–17（16 KB 内存页）**，又充斥着过期云端接口、后台轮询耗电以及失效的翻译/搜索引擎。

**万能分词（BigBangPlus）** 由 **解江磊** 深度重构并独立演进（独立包名 `com.xjl.bigbangplus`，全新图标与 Indigo-Teal 视觉风格），将端侧旗舰离线 AI 识图、中文分词、离线新华字典/汉语词典/成语大词典与跨用户粘贴引擎融为一体，真正做到 **零广告、零后台空闲耗电、离线即满血、支持免 Root Shizuku 与 Root (SukiSU Nova) + Vector 全场景增强**。

---

### 🚀 核心亮点一览（至 `v2.10.3`）

| 模块 | 能力特性 | 技术细节 |
| :--- | :--- | :--- |
| **📖 全量离线中文字典·词典·成语（v2.10）** | **断网秒查汉字、词语、成语与整句注音，全带标准声调拼音** | 纯 Android 内置 SQLite（零额外 `.so`，16 KB 绝对安全），内置 **新华字典（2.67 万汉字，含部首/笔画/繁体/组词）+ 现代汉语词典（26.4 万词）+ 汉语成语大词典（3.09 万条，含出处/例句/首字母反查如 `hldj`）+ 15.3 万多音字短语整句注音**，`<1ms` 秒出结果 |
| **🌐 智能翻译 10 语种下拉 + 离线 ECDICT 词典** | **点击右上角下拉直选 10 种目标语种，断网仍可秒查英汉词典** | 翻译面板与中文字典采用双标签一键切换；支持 **自动中英 / 简中 / 英语 / 日语 / 韩语 / 法语 / 德语 / 俄语 / 西班牙语 / 繁中** 下拉直选并记忆；内置全量 **ECDICT 离线英汉 SQLite 词典**，联网自动级联 **微软 Bing LLM（国内直连）→ Google GTX → MyMemory → 有道词典** |
| **🔍 搜索引擎下拉即切即存 + 长按速切（v2.10）** | **一键切换并持久化默认引擎，支持自定义新增/排序** | 内置浏览器顶栏升级为直观 `🔍 百度 ▾` 下拉切换并自动保存，支持 **百度 / 必应 / 谷歌 / 知乎 / 维基百科 / 哔哩哔哩 / 淘宝** 及自定义引擎；**长按分词顶栏搜索图标**也可直接弹出切换菜单；开启 `DOMStorage` 并拦截 App 劫持跳转 |
| **⚡ 5 层自校验万能粘贴 + 双击输入框零误触（v2.6–v2.9）** | **微信/分身/加密密码框精准单次粘贴，便签长按与拖光标不误弹** | 结合 **Vector 原生进程内注入（`EditText` / `Editable` / `InputConnection.commitText`）+ 无障碍 + Root/Shizuku HID 硬件按键回填**，单次 ACK 确认彻底杜绝微信连粘 2 遍；支持 3 信号密码框校验与防误触冷却算法（屏蔽便签长按选字与拖拽光标） |
| **🔄 ColorOS 系统应用分身（USER 999）跨用户互通（v2.9）** | **微信分身双击直接弹出主用户完整历史并精准回填，零权限报错** | 检测到非主用户（如 `USER 999`）时自动进入**轻量中继模式**，不挂载冲突悬浮窗、避免 `OplusViewRootImpl` 报错，通过 `am broadcast --user 0 / --user 999` 与主用户 `USER 0` 实时共享同一份历史库与单次粘贴回执 |
| **✂️ 全离线智能分词 + 空格/换行独立开关（v2.9）** | **毫秒级精准分词，跨行连续滑选不断档，默认保留原文空格** | 内置 **Jieba 35 万词库 + HMM 维特比算法** + URL/邮箱/日期/代码正则预保护；底栏与极速弹窗均提供**空格保留开关（默认开）**、回车分段开关与标点开关；分词顶栏新增 **`典`** 字快捷查词典按钮 |
| **🛡️ 反剪贴板劫持盾（v2.1）** | 专克「后台自动替换剪贴板」的防复制加密软件 | 检测到防复制软件在后台用假文字覆盖剪贴板时，自动拦截假文本不污染历史，并在**切出该软件的瞬间自动恢复真实复制内容**回系统剪贴板 |
| **📋 全系统多媒体剪贴板历史 + 列表一键回贴（v2.10.3）** | **文字 + 图片 + 文件**全自动收录，历史卡片新增并列 **「粘贴」** 按钮直贴原界面 | 历史卡片提供 **`粘贴` · `分词` · `复制` · `编辑` · `置顶` · `删`** 快捷栏；点击 **`粘贴`** 自动写剪贴板、瞬切回原应用并等待焦点就绪后触发万能粘贴——**既支持常规输入框，也支持拨号盘等无输入框页面**；顶栏、功能抽屉与双击浮窗均直达 **⚙ 完整设置中心** 与 **📖 离线词典** |
| **📂 应用缓存探测 & 指定目录另存为（v2.4）** | 专治没有「保存」按钮且文件管理器搜不到的缓存文件/图片 | 长按悬浮球「截屏」或在历史顶栏点 **`📂 缓存`** 进入：一键扫描当前前台 App 的 `Android/data` 与 Root `/data/data` 最近文件，按**文件头魔数**自动识别无后缀图片/PDF/Office/音视频并支持 **SAF 指定文件夹另存为** |
| **🧠 全离线旗舰 OCR + 定格原图 0px 选框** | 50 种语言高精度识图，零 Toast 遮挡，智能滤除背景水印 | 内置 **PaddleOCR `PP-OCRv6_medium`**（34.5M 参数）+ **ONNX Runtime 1.24.3** + **OpenCV 4.12.0**；截屏前自动抑制自身提示避免挡字，支持 `流畅 768px` / `超清 1088px` 一键切换与上下自由拖动工具栏 |
| **📜 无缝连续滚动采集** | **自然下滑、无需停顿**，后台双线程自动去重拼接 | 异步**生产者-消费者流水线**：支持「无障碍 + Shizuku」双通道 ~460ms 高速采样、`<1ms` 画面差异去重、84% 近似句智能去重与边缘残行修复 |
| **🫧 永不掉线贴边侧边条** | 支付宝/支付页常驻可见，横竖屏独立记忆，永不漂移消失 | 采用系统无障碍穿透级 **`TYPE_ACCESSIBILITY_OVERLAY`** + 重力锁定贴边（横竖屏各自独立记住左右边与高度）+ 0% 耗电事件驱动自愈看门狗 |
| **📱 原生 Android 17 适配** | 告别 16 KB 页面大小兼容性弹窗 | 全部 4 个 `arm64-v8a` 原生 `.so` 库均通过 `PT_LOAD 0x4000` 与 `zipalign -P 16` 严格校验，0% 后台空闲耗电 |

---

<a name="-架构与工作原理--architecture"></a>
### 🏗️ 架构与工作原理 / Architecture

```mermaid
flowchart LR
    A["任意 App / 系统分身 USER 999<br/>(微信 / 防复制软件 / 支付宝 / 浏览器)"] --> B{"智能感知路由"}
    B -->|"开放无障碍节点"| C["无障碍深度提取<br/>(0% 空闲功耗 · 事件驱动)"]
    B -->|"屏蔽节点 / 自绘页面"| D["混合无延迟截屏<br/>(A11y + Shizuku/Root)"]
    D --> E["视觉选框模式<br/>定格原图 0px 精准映射"]
    D --> F["异步连续滚动队列<br/>(Producer ~460ms 采样)"]
    F --> G["后台离线识图 Consumer<br/>PaddleOCR PP-OCRv6_medium"]
    E --> G
    C --> H["TextVault 多媒体历史库<br/>(反劫持盾 · 跨用户共享)"]
    G --> H
    H --> I["Jieba 35万词离线分词<br/>(连续滑选 / 保留空格 / 搜引擎)"]
    I --> K["离线中文字典·词典·成语<br/>(31万词条带声调拼音)"]
    I --> L["10语种智能翻译 + 离线 ECDICT"]
    H --> M["5层自校验万能回填粘贴<br/>(Vector直写 / A11y / Root HID)"]
```

---

### 📱 上手指南（3 步起飞）

1. **安装并授权基础权限**：安装 `万能分词` 后，在 **设置中心** 首页卡片开启 **无障碍服务** 与 **悬浮窗权限**（若手机已 Root 或激活 **Shizuku**，点一下 **「Root / Shizuku 授权」** 即可自动放行 Android 17 受限设置并一键恢复无障碍）。
2. **开启悬浮球**：点击首页 **「开启悬浮球」**，悬浮球会自动收起为一条紧贴屏幕边缘的细线，横竖屏各自记忆位置且穿透支付宝等支付页面。
3. **在任意 App 随时取词、查词典与极速粘贴**：
   - **分词与离线词典**：选中任意词句后，点分词顶栏 **`典`** 按钮立即离线查 **新华字典 / 现代汉语词典 / 成语大词典（全带标准声调拼音与整句注音）**；点翻译图标可下拉直选 **10 种语言**；点搜索图标或**长按搜索图标**自由切换搜索引擎。
   - **轻点悬浮球 → `全局` / `滚动` / `OCR` / `截屏`**：普通 App 秒出精简文字块；微信/支付宝「我的」/自绘防抓 App 自动定格原图并用 `PP-OCRv6` 精准框选；`滚动` 支持自然下滑无缝采集。
   - **任意输入框快速双击**：在微信、微信分身（USER 999）、浏览器、密码框等输入框内**快速连点两下**，秒弹磨砂极速历史窗口——支持多词搜索、直接粘贴或**原位「分词粘贴」**，且自动过滤便签长按与拖动光标误触。
   - **历史与设置中心互通**：轻点悬浮球 → `历史` 打开多媒体历史中心（顶栏常驻 **`📖 词典`**、**`⚙ 设置`**、**`📂 缓存`** 与 **`☰ 功能`** 抽屉），所有设置与词典工具 1 步直达。

---

<a name="-编译指南--build-from-source"></a>
### 🛠️ 编译指南 / Build from Source

仓库已包含完整的 `PP-OCRv6_medium` 离线模型、Jieba 35 万词库、全量离线中文词典/成语/注音库及全量离线 ECDICT 词典，克隆后即可直接编译出单 APK：

- **环境要求**：JDK 17+（已在 JDK 21 验证）、Android SDK（API 35 + Build Tools 36.0.0）、Gradle 8.10.2（Wrapper 已内置）

```bash
git clone https://github.com/xjl456852/BigBangPlus.git
cd BigBangPlus

# Windows PowerShell
$env:ANDROID_HOME="D:\soft\sdk"
.\gradlew.bat :app:assembleDebug --no-daemon

# Linux / macOS
export ANDROID_HOME=~/Android/Sdk
./gradlew :app:assembleDebug --no-daemon
```

编译产物位于：`app/build/outputs/apk/debug/app-debug.apk`（独立包名 `com.xjl.bigbangplus`，可与原版共存）。

---

<a name="-english-documentation"></a>
## 🇺🇸 English Documentation

### Overview

**BigBangPlus (万能分词)** is a completely modernized, independent, **offline-first** Android text-extraction, AI OCR, offline dictionary, and smart word-segmentation toolkit authored by **Xie Jianglei (解江磊)**. Built for modern **Android 10–17** devices (including strict **16 KB ELF page-size** kernels), it solves the toughest mobile text-copying barriers — including anti-copy enterprise apps, obfuscated Accessibility trees (such as WeChat 8.0.52+ & Alipay), dual-app sandboxes (`USER 999`), and clipboard-hijacking apps.

### Key Highlights (`v2.10.3`)

- **Complete Offline Chinese Dictionaries with Tone-Marked Pinyin (`v2.10`)**: Pure Android SQLite (zero extra `.so`, 100% 16 KB safe) bundling **Xinhua Character Dictionary (26.7k Hanzi)**, **Modern Chinese Word Dictionary (264k words)**, **Chinese Idiom Dictionary (30.9k idioms with derivations, examples & initial-letter reverse lookup like `hldj`)**, plus **152.8k polyphone phrase entries** for full-sentence Pinyin annotation — `<1ms` lookup with zero network.
- **10-Language Translation Dropdown + Offline ECDICT (`v2.5–v2.10`)**: Direct `PopupMenu` target selector (`Auto CN↔EN / Simplified CN / English / Japanese / Korean / French / German / Russian / Spanish / Traditional CN`) with a dual-tab Translate & Chinese Dictionary panel, instant offline **ECDICT** English-Chinese lookup, and keyless multi-route online failover (**Bing LLM → Google GTX → MyMemory → Youdao**).
- **Fixed Search Engine Switcher & Ubiquitous Settings Access (`v2.10`)**: One-tap persistent engine dropdown inside the built-in browser (`Baidu / Bing / Google / Zhihu / Wikipedia / Bilibili / Taobao` + custom engines), long-press Search icon quick-switcher in BigBang, and prominent 1-tap Settings Center & Offline Dictionary shortcuts across History, Quick Overlay, and Home Dashboard.
- **5-Tier Self-Verifying Universal Paste & Multi-User Relay (`v2.6–v2.9`)**: Eliminates WeChat double-paste via single-shot ACK barriers, handles password fields via 3-signal verification + Root/Shizuku HID keystrokes, eliminates Notes long-press/cursor-drag false triggers, and relays ColorOS `USER 999` dual-app triggers seamlessly to `USER 0` with a shared history vault.
- **Universal Multimedia Clipboard Vault & Anti-Hijack Shield**: Automatically archives copied Text, Images, and Files (≤24 MB), blocks background fake-clipboard replacements, supports space-preservation toggle during segmentation (default ON), edit-and-copy auto-archiving, and SAF-powered App Cache Sniffing.
- **100% Offline Flagship OCR & Jieba 350k Segmentation**: Ships with **PaddleOCR `PP-OCRv6_medium`** (50 languages) on **ONNX Runtime 1.24.3** + **OpenCV 4.12.0**, dual watermark filtering, zero-drift frozen visual selection, seamless continuous scroll OCR, and **Jieba 350k + HMM Viterbi** segmentation.
- **Native Android 17 16 KB Alignment & Zero Idle Drain**: All 4 `arm64-v8a` `.so` libraries verified with `zipalign -P 16`, event-driven Accessibility overlay (`TYPE_ACCESSIBILITY_OVERLAY`) with per-orientation edge memory, and full Root (SukiSU Nova) / Vector / Shizuku integration.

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
- [chinese-xinhua](https://github.com/pwxcoo/chinese-xinhua), [pinyin-data](https://github.com/mozillazg/pinyin-data), [phrase-pinyin-data](https://github.com/mozillazg/phrase-pinyin-data) & [ECDICT](https://github.com/skywind3000/ECDICT)
- [Shizuku](https://github.com/RikkaApps/Shizuku)
- Inspired by the classic open-source Android BigBang concept, thoroughly rebuilt for the modern Android 17 & offline AI era.
