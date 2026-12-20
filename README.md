<div align="center">

<img src="docs/app_icon.png" width="112" height="112" alt="万能分词 BigBangPlus Icon" />

# 万能分词 · BigBangPlus

**新一代 100% 全离线 Android AI 识图、防复制深度取词与智能分词引擎**  
**Next-Generation 100% Offline Android AI OCR, Anti-Block Text Extraction & Smart Word-Segmentation Toolkit**

[![Android](https://img.shields.io/badge/Android-10%20--%2017%20(API%2029--37)-3DDC84?logo=android&logoColor=white)](https://github.com/xjl456852/BigBangPlus)
[![16KB Page Size](https://img.shields.io/badge/16%20KB%20Page%20Size-Native%20Compliant-00BFA5)](#)
[![OCR](https://img.shields.io/badge/Offline%20OCR-PaddleOCR%20PP--OCRv6__medium%20(50%20Langs)-283593)](#)
[![Segmenter](https://img.shields.io/badge/Offline%20NLP-Jieba%20350k%20%2B%20HMM-3949AB)](#)
[![No Root](https://img.shields.io/badge/No--Root-Shizuku%20Boosted-FF6D00)](#)
[![Author](https://img.shields.io/badge/Author-%E8%A7%A3%E6%B1%9F%E7%A3%8A-1A237E)](https://github.com/xjl456852/BigBangPlus)

<p>
  <a href="#-中文文档">中文文档</a> •
  <a href="#-english-documentation">English Docs</a> •
  <a href="#-架构与工作原理--architecture">核心架构</a> •
  <a href="#-编译指南--build-from-source">编译构建</a> •
  <a href="#-给作者加鸡腿--support-the-author">给作者加鸡腿 🍗</a>
</p>

<img src="docs/hero_banner.jpg" width="100%" alt="万能分词 BigBangPlus Banner" />

</div>

---

<a name="-中文文档"></a>
## 🇨🇳 中文文档

### ✨ 为什么打造「万能分词 (BigBangPlus)」？

手机上大量 App（如企业安全软件、聊天工具、自研防泄密应用、最新微信等）禁止外部粘贴、禁用剪贴板甚至屏蔽系统无障碍文本节点；而多年前的经典取词工具早已停更，既不兼容 **Android 15–17（16 KB 内存页）**，又充斥着过期云端接口和后台轮询耗电。

**万能分词（BigBangPlus）** 由 **解江磊** 深度重构并独立演进（独立包名 `com.xjl.bigbangplus`，全新图标与 Indigo-Teal 视觉风格），将最先进的端侧离线 AI 识图与中文分词塞进单个 APK，真正做到 **零联网、零广告、零后台空闲耗电、免 Root 即满血**。

---

### 🚀 核心亮点一览

| 模块 | 能力特性 | 技术细节 |
| :--- | :--- | :--- |
| **🛡️ 反剪贴板劫持盾（v2.1）** | 专克「后台自动替换剪贴板」的防复制加密软件 | 检测到防复制软件在后台用假文字覆盖剪贴板时，自动拦截假文本不污染历史，并在**切出该软件的瞬间自动恢复真实复制内容**回系统剪贴板 |
| **📋 全系统多媒体剪贴板历史** | **文字 + 图片 + 文件**全自动收录保存，永不丢失 | 分词复制、全局复制、任意外部 App 复制的文本/图片/PDF/文档（≤24MB）均持久备份至私有安全库，支持 **📌置顶收藏**、自定义保存上限、**一键图片离线 OCR**、存相册与分享 |
| **⚡ 输入框双击极速弹窗（v2.4 Vector 原生穿透）** | 微信空白输入框/企业微信/浏览器双击 100% 秒弹，**原位分词零闪退回填** | 新增 **Vector 原生 `Activity.dispatchTouchEvent` 触控 Hook** + 无障碍双引擎，彻底攻克微信 `CustomTextView (cedit)` 与空白输入框不发无障碍事件难题；内置**原位 Jieba 35万词分词面板**与三层回填通道 |
| **📂 应用缓存探测 & 指定目录另存为（v2.4）** | 专治没有「保存」按钮且文件管理器搜不到的缓存文件/图片 | 长按悬浮球「截屏」或在历史 `☰ 功能` 进入：一键扫描当前前台 App 的 `Android/data` 与 Root `/data/data` 最近文件，通过**文件头魔数**自动识别无后缀图片/PDF/Word/Excel/PPT/音视频并标出疑似加密块，显示完整路径并支持 **SAF 自定义文件夹另存为** |
| **🧠 全离线旗舰 OCR** | 50 种语言高精度识图，智能滤除背景水印 | 内置 **PaddleOCR `PP-OCRv6_medium`**（34.5M 参数）+ **ONNX Runtime 1.24.3** + **OpenCV 4.12.0** + 倾斜角度与低对比度双重水印过滤，支持 `流畅 768px` / `超清 1088px` 一键切换 |
| **✂️ 全离线智能分词** | 毫秒级精准分词，跨行连续滑选不断档 | 内置 **Jieba 35 万词库 + HMM 维特比算法** + URL/邮箱/日期/代码正则预保护，连续多行拖拽自动覆盖整段文字 |
| **🌐 离线全量词典 + 多路免费神经翻译（v2.5）** | **断网秒查全量 ECDICT 词典 + 联网免费 LLM 整句互译** | 内置预索引 **ECDICT 全量离线英汉 SQLite 词典**（含音标、牛津/柯林斯/四六级/考研/雅思/托福标签与中英反查，零常驻内存、`<2ms` 瞬查）；联网自动级联 **微软 Bing LLM（国内直连）→ Google GTX → MyMemory → 有道词典**，零 API Key、无次数限制 |
| **🎯 定格原图 0px 视觉选框（零提示遮挡）** | 攻克微信 8.0.52+ / 支付宝「我的」/ 自绘引擎防抓取页面 | 截屏前自动静默消除并抑制所有自身 Toast 提示（绝不遮挡原文或被误识别），截屏定格原图后叠加 `PP-OCRv6` 完整行选框；顶栏/底栏均可**上下自由拖动**并支持一键 `隐栏/显栏` |
| **📜 无缝连续滚动采集** | **自然下滑、无需停顿**，全程零 Toast 干扰 | 异步**生产者-消费者双线程流水线**：支持「无障碍 + Shizuku」双通道 ~460ms 高速采样、`<1ms` 画面差异去重、84% 近似句智能去重与边缘残行修复 |
| **🫧 永不掉线贴边侧边条（v2.3）** | 支付宝/支付页常驻可见，横竖屏独立记忆，永不漂移消失 | 采用系统无障碍穿透级 **`TYPE_ACCESSIBILITY_OVERLAY`** + 重力锁定贴边（横竖屏各自独立记住左右边与高度）+ 0% 耗电事件驱动自愈看门狗，彻底根治后台回收导致的侧边条消失问题 |
| **🗂️ 极简历史界面 + 统一「功能」抽屉** | 历史页清爽直达搜索与记录，全部控制收纳于单一「功能」菜单 | 顶部仅保留**即时搜索栏 + `☰ 功能`按钮 + 分类标签**；导出（`.md`/`.txt`/`.json`）、提取链接、OCR 切换、权限授权与批量清理全部优雅收纳于底部功能面板 |
| **🛡️ Root (SukiSU Nova) + Vector + Shizuku 三擎** | 免 Root 可用，Root + Vector 全满血增强 | 优先直连原生 Root (`su` UID=0) 与 Shizuku 备选，一键放行 Android 17 受限设置、悬浮窗、后台剪贴板与防杀白名单；内置 **Vector / LSPosed 模块** 强制突破 `setHideOverlayWindows` 与后台剪贴板替换 |
| **📱 原生 Android 17 适配** | 告别 16 KB 页面大小兼容性弹窗 | 全部 4 个 `arm64-v8a` 原生 `.so` 库均通过 `PT_LOAD 0x4000` 与 `zipalign -P 16` 严格校验，0% 后台空闲耗电 |

---

<a name="-架构与工作原理--architecture"></a>
### 🏗️ 架构与工作原理 / Architecture

```mermaid
flowchart LR
    A["任意 App 页面<br/>(微信 / 防复制软件 / 浏览器)"] --> B{"智能感知路由"}
    B -->|"开放无障碍节点"| C["无障碍深度提取<br/>(0% 空闲功耗 · 事件驱动)"]
    B -->|"屏蔽节点 / 自绘页面"| D["混合无延迟截屏<br/>(A11y + Shizuku 双通道)"]
    D --> E["视觉选框模式<br/>定格原图 0px 精准映射"]
    D --> F["异步连续滚动队列<br/>(Producer ~460ms 采样)"]
    F --> G["后台离线识图 Consumer<br/>PaddleOCR PP-OCRv6_medium"]
    E --> G
    C --> H["TextVault 自动去重归档<br/>(边缘残行修复 · 历史中心)"]
    G --> H
    H --> I["Jieba 35万词离线分词<br/>(连续跨行滑选 / 编辑 / 复制)"]
    H --> J["多格式本地导出<br/>(.md / .txt / .json)"]
```

---

### 📱 上手指南（3 步起飞）

1. **安装并授权基础权限**：安装 `万能分词` 后，在首页卡片点击 **「历史 / 导出」** → 开启 **无障碍服务** 与 **悬浮窗权限**（若手机已激活 **Shizuku**，点一下 **「Shizuku 授权」** 即可自动放行受限设置并一键开启无障碍）。
2. **开启悬浮球**：点击首页 **「开启悬浮球」**，悬浮球会自动收起为一条紧贴屏幕边缘的细线，不挡视野。
3. **在任意 App 随时取词**：
   - **轻点悬浮球 → `全局`**：普通 App 瞬间弹出精简选框；微信/防抓 App 自动定格画面并用 `PP-OCRv6` 框出每一行完整文字。
   - **轻点悬浮球 → `滚动`**：直接自然往下滑动长聊天记录或长文（无需停顿），滑完点边缘红球自动去重拼接并直达分词！长按 `滚动` 还可切换 **自动翻页**、**强制 PP-OCRv6 滚动**、**视觉框选**。
   - **轻点悬浮球 → `OCR` / `截屏`**：`OCR` 一键静默全屏离线识图并分词；`截屏` 手动框选区域保存、分享或识图。
   - **任意输入框快速双击**：在微信、浏览器、备忘录等任意输入框内**快速连点两下**，立即弹出磨砂极速历史窗口——支持多词搜索、分类筛选，点条目**直接粘贴到光标处**，或点 **「分词粘贴」** 精准选词后自动回填！双击间隔与历史上限均可在 **「剪贴板与双击设置」** 中自由定制。
   - **轻点悬浮球 → `历史`**：打开超级历史中心（即时搜索、置顶收藏、图片离线 OCR、提取全部链接、清理非置顶及导出 `.md` / `.txt` / `.json`）；**长按 `历史`** 随时在任意界面唤出极速悬浮历史弹窗！

---

<a name="-编译指南--build-from-source"></a>
### 🛠️ 编译指南 / Build from Source

仓库已包含完整的 `PP-OCRv6_medium` 离线模型与 Jieba 离线词库，克隆后即可直接编译出单 APK：

- **环境要求**：JDK 17+（已在 JDK 21 验证）、Android SDK（API 35 + Build Tools 36.0.0）、Gradle 8.10.2（Wrapper 已内置）

```bash
git clone https://github.com/xjl456852/BigBangPlus.git
cd BigBangPlus

# Windows PowerShell
$env:ANDROID_HOME="D:\soft\sdk"
.\gradlew.bat assembleDebug --no-daemon

# Linux / macOS
export ANDROID_HOME=~/Android/Sdk
./gradlew assembleDebug --no-daemon
```

编译产物位于：`app/build/outputs/apk/debug/app-debug.apk`（独立包名 `com.xjl.bigbangplus`，可与原版共存）。

---

<a name="-english-documentation"></a>
## 🇺🇸 English Documentation

### Overview

**BigBangPlus (万能分词)** is a completely modernized, independent, **100% offline** Android text-extraction, AI OCR, and smart word-segmentation utility authored by **Xie Jianglei (解江磊)**. Built for modern **Android 10–17** devices (including strict **16 KB ELF page-size** kernels), it solves the toughest mobile text-copying barriers — including apps that block external paste, obfuscate Accessibility trees (such as WeChat 8.0.52+), or disable selection altogether.

### Key Highlights

- **Universal Multimedia Clipboard Vault (`v2.0`)**: Automatically records copied **Text**, **Images**, and **Files** (up to 24 MB) from BigBang or any external app, with persistent local backup, **Pin/Unpin favorites** (protected from max-count pruning), **1-tap Image Offline OCR**, Gallery save, Share, Link Extraction, and configurable max history limits.
- **Input-Box Rapid Double-Tap Quick History Popup (`v2.0`)**: Rapidly double-tapping **any input box** pops up an obsidian-glass floating history sheet without disturbing cursor position — featuring live multi-keyword search, category filters (`All / Pinned / Text / Image / File / Links`), configurable double-tap speed (`150–800ms`), **1-tap Direct Paste**, and **Segment-Then-Paste-Back** (`分词粘贴`) via a 3-tier paste pipeline (`ACTION_PASTE` → `ACTION_SET_TEXT` → Root/Shizuku `KEYCODE_PASTE`).
- **100% Offline Flagship OCR**: Ships with **PaddleOCR `PP-OCRv6_medium`** (50 languages) running on **ONNX Runtime 1.24.3** + **OpenCV 4.12.0** with dual physical watermark filtering and switchable `Smooth 768px` / `Ultra-HD 1088px` presets — zero cloud calls, zero API keys.
- **100% Offline Smart Word Segmentation**: Powered by **Jieba (349,045-word DAG + HMM Viterbi)** plus regex preservation for URLs, emails, dates, and identifiers, paired with gap-free continuous multi-line drag selection.
- **Zero-Drift Frozen Visual Selection (`Global Copy`)**: Automatically detects Accessibility-shielded screens, freezes the exact captured frame behind `PP-OCRv6` full-line bounding boxes (`0.0px` alignment error), with freely draggable top/bottom toolbars and 1-tap hide/show.
- **Seamless Zero-Pause Continuous Scroll OCR**: Asynchronous **Producer-Consumer pipeline** captures frames smoothly while you scroll naturally (~460ms cadence with Shizuku dual-channel capture), deduplicates overlapping lines, heals edge-clipped fragments, and opens the segmented text automatically when you tap Stop.
- **Native 16 KB Alignment & Zero Idle Battery Drain**: Event-driven AccessibilityService (zero idle polling), single unified process, and verified `zipalign -P 16` native `.so` libraries for Android 15–17.
- **No-Root Shizuku + Optional Root/LSPosed**: Full power without root via Shizuku; includes optional LSPosed hooks (`FLAG_SECURE` & clipboard-wipe bypass) for rooted devices.
- **Independent Package & Refreshed Design**: Separate `applicationId` (`com.xjl.bigbangplus`), custom flagship icon, modern Deep Indigo & Cyber Teal UI, and automatic local vault exporting to `.md`, `.txt`, and `.json`.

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
- [Shizuku](https://github.com/RikkaApps/Shizuku)
- Inspired by the classic open-source Android BigBang concept, thoroughly rebuilt for the modern Android 17 & offline AI era.
