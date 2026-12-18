# messageAIHelper

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Language-Kotlin-blue.svg)](https://kotlinlang.org)
[![License](https://img.shields.io/badge/License-GPL--3.0-orange.svg)](LICENSE)
[![Version](https://img.shields.io/badge/Version-1.2.2-brightgreen.svg)](https://github.com/SWSP-Git/messageAIHelper/releases)
[![Android CI](https://github.com/SWSP-Git/messageAIHelper/actions/workflows/android-ci.yml/badge.svg)](https://github.com/SWSP-Git/messageAIHelper/actions/workflows/android-ci.yml)

> 🔔 捕获通知 · 🤖 AI 智能解析 · 📅 静默写日历 · 📝 智能归档备忘录 · 🧠 本地小模型 · 🌐 中英双语

---

## 📖 项目简介

**messageAIHelper** 是一款基于 Android 系统通知监听与 AI 大模型接口的**本地化自动化助手**。

它可以实时捕获微信、QQ、钉钉等应用的通知消息，通过兼容 OpenAI 格式的 AI 接口（如硅基流动、DeepSeek 等）智能解析消息内容：

- ✅ 含明确时间的消息 → **自动静默写入手机系统日历**，并同时归档到备忘录
- ✅ 纯信息类消息（验证码、取件码、账号等）→ **自动归档到备忘录**，关键信息红字醒目展示
- ✅ AI 为每条消息生成**行动建议**，可选结合用户现有日程做**冲突检测**
- ✅ 备忘录支持**重要性分级**（高/中/低），默认只显示中高重要性的条目
- ✅ **支持离线本地小模型**（可选）：无需联网、不消耗 API 额度，完全在手机本地推理
- ✅ **音频录入**：录音或选择 WAV/M4A；可导入校验过的 Whisper base 模型离线转写，也可选择云端转写（上传前单独确认），转写文字经预览确认后才分析
- ✅ **四栏主界面**：日程（含草稿箱入口）、AI 对话、工具、设置
- ✅ **AI 对话**：多轮历史、模型选择、首 token 流式输出、可折叠思考/文件读取过程，支持编辑重新生成与撤回
- ✅ **模型端点管理**：连接测试、自动检索并搜索/分组远端模型；API 端点与 Key 由用户本地配置，不写入代码
- ✅ **文档与图片录入**：图片识别前展示发送目的地；PDF/XLSX 使用内置确定性解析并提供可编辑预览；未知格式生成工具只能进入待审核状态

**数据持久化**：备忘录默认写入外部存储（`/sdcard/Download/messageAIHelper/`），App 卸载重装不丢数据；同时支持 **ZIP 备份导出/导入**。

**国际化**：内置中英双语，切换即时生效。

用户数据默认留在设备上。只有你明确选择云端分析/转写或确认图片识别时，相关内容才会发送到你配置或确认的服务；本地模型与本地 Whisper 不发送云端。录音在 App 私有缓存中临时保存并按输入流程清理。开发者不收集任何用户数据。

**messageAIHelper** is a **localized automation assistant** based on Android notification listening and AI LLM APIs.

It captures notifications from WeChat, QQ, DingTalk, and parses them via OpenAI-compatible APIs:

- ✅ Messages with clear time → **silently written to system calendar**, also archived to Memo
- ✅ Pure information (codes, accounts, amounts) → **archived to Memo** with key info highlighted
- ✅ AI generates **action suggestions**, optionally checking **schedule conflicts**
- ✅ Memos support **importance levels** (High/Medium/Low), default shows only medium+ entries
- ✅ **Offline local model** (optional): no network, no API quota, fully on-device inference

**Data Persistence**: Memos stored in external storage (`/sdcard/Download/messageAIHelper/`), survives uninstall; also supports **ZIP backup export/import**.

**i18n**: Built-in Chinese/English with instant switching.

User data stays on-device by default. Content is sent only when you choose cloud analysis/transcription or confirm an image-recognition destination; local LLM and local Whisper processing remain on-device. Temporary recordings are held in app-private cache and cleaned by the input flow. The developer does not collect user data.

---

## ✨ 核心特性

### 🔔 消息监听与 AI 解析

| 功能 | 说明 |
|------|------|
| 📱 多应用通知监听 | QQ、微信、钉钉、企业微信（可自定义白名单） |
| 🔍 关键词过滤 | 每个应用独立规则，支持 **AND / OR** 逻辑 |
| ⚡ 智能防抖 | 10 秒内重复通知自动去重，节省 AI 额度 |
| 📅 静默写日历 | 原生 `CalendarContract`，无需 Shizuku / MacroDroid |
| 🔑 关键信息提取 | 验证码、取件码、金额以红字突出显示 |
| 💡 AI 智能建议 | 为每条消息生成下一步行动建议 |
| ⚠️ 日程冲突检测 | 写入前查询 ±30 分钟，有冲突则提醒 |
| ⭐ 重要性分级 | 高/中/低三档，默认过滤低重要性 |

### 📝 备忘录模块

- AI 自动识别「纯信息」类消息并归档；**日程类消息也会同时归档**（便于回溯）
- **卡片折叠 / 展开**：默认精简显示（重要性 / 发送人 / 时间 / 关键信息 / 建议 / 摘要），单击展开详情
- **多选管理**：长按卡片进入多选，支持全选 / 分享 / 删除 / 取消
- 关键信息红字加粗、AI 建议蓝字提示
- **重要性标签**：高红 / 中橙 / 低灰三色胶囊
- **智能过滤**：默认隐藏低重要性，一键切换显示全部
- 数据存储于外部存储，卸载重装不丢失

### 🧠 本地小模型（离线推理）

- **完全离线**：基于 [MNN](https://github.com/alibaba/MNN) 引擎在手机本地运行小模型（如 Qwen2.5-1.5B 4bit），无需联网、不消耗 API 额度
- **⬇️ 应用内下载**：内置「下载模型」按钮，从 **ModelScope 国内 CDN** 直接下载（多线程加速、断点续传、SHA-256 校验、完成自动安装）
- **插件化分发**：模型以 `.zip` 插件导入（含 `plugin.json` 清单 + 权重），APK 本体保持轻量
- **自动搜寻**：一键扫描 Download / Documents 目录，识别插件包并列出，点击即安装
- **模型来源二选一**：在「AI 与日程设置」中切换「云端 / 本地」，本地服务运行于 `127.0.0.1`
- 支持安装多个插件、自由切换（同一时刻加载一个）

> ⚠️ 本地推理仅支持 **arm64-v8a** 架构。

### 🌐 中英双语

- 完整覆盖所有 UI 文字
- 语言切换即时生效
- 支持「跟随系统」模式

### 💾 数据备份

- **外部存储持久化**：备忘录写入 Download 目录
- **ZIP 导出/导入**：一键备份所有数据（备忘录 + 配置）
- **存储位置指示**：清晰展示当前使用路径

### 🤖 统一日程与画像分析

云端与本地提供方使用同一分析协调器；每次分析都带入全部有效日程和已确认画像，不再提供旧的三档分析模式或“未来 N 天”开关。提醒和写入前的冲突检查由应用逻辑执行。

### 💬 AI 对话与模型端点

- 主界面固定为「日程 / AI 对话 / 工具 / 设置」四栏；草稿箱由日程页进入。
- AI 对话支持多轮本地会话、模型选择、流式回答、长按编辑并重新生成、撤回当前消息及其后续依赖内容。
- 模型过程与文件读取记录可折叠查看。思考状态会显示，但不会默认泄露模型内部思维链正文；用户可打开已读取附件核对实际发送内容。
- 云端模型设置可测试连接并自动读取兼容 OpenAI 的模型清单。端点和 API Key 只由用户在本机设置，不包含在源码、资源、测试或文档中。
- 超时仅限制等待首个流式思考/回答片段；首片段后不设置总生成时限。非流式兼容服务只能以首个响应字节作为近似信号。

### 🎙️ 音频、图片与文档录入

- 录音和 WAV/M4A 文件都遵循“转写 → 可编辑预览 → 用户确认 → 分析”；麦克风权限仅在用户点录音时申请。
- 本地 Whisper 模型需由用户导入，并通过固定 SHA-256 校验后保存在 App 私有目录。云端转写会在上传前显示服务主机并要求确认；本地录音文件为临时数据，流程结束或页面离开时清理。
- 考试表等截图：在「AI 对话 → ＋ → 语音、图片或文档录入 → 从相册选择图片」选择截图。使用支持图片输入的 HTTPS 模型（基础地址和完整接口均可），也可在 AI 设置里单独配置图片模型。核对并编辑转写结果后，若每行是一条完整安排，可勾选「按行分别分析」（2–20 行，每行一次分析请求）。未勾选时仍按一段文字处理。
- 图片会显示将接收图片的服务目的地；图片识别请求不携带日程和画像。PDF/XLSX 用预置解析器，预览确认后才提交分析。生成式第三方工具必须先进入 pending 并由用户审核。

### 🔌 Webhook 开放端口

- 内置轻量级 HTTP 服务器（NanoHTTPD）
- 局域网设备可通过 HTTP 请求向手机投递消息
- Token 鉴权 + 消息长度限制

### 🛡️ 后台保活

- **前台常驻服务** — 通知栏显示处理消息计数
- **1 像素透明悬浮窗** — 提升进程优先级
- **开机自启** — 重启后自动恢复保活选项
- **电池优化白名单** — 一键跳转系统设置

### 📋 应用内日志查看器

- 无需电脑，手机上查看运行日志
- 一键分享（FileProvider 发出 .txt 附件）
- 日志自动限制 2MB 避免膨胀

### 🎨 UI / UX

- **深色主题** — 除主页外所有页面深色背景 + 白色卡片
- **未保存更改保护** — 修改后返回会询问是否保存
- **页面切换动画** — 完整划入划出，接近手机桌面翻页
- **Material Ripple** — 所有按钮的水波纹反馈
- **弹窗动画** — 缩放 + 淡入淡出

---

## 🛠️ 系统要求

- Android 8.0 (API 26) 及以上
- 兼容 OpenAI 格式的 AI 服务，推荐 [硅基流动 SiliconFlow](https://siliconflow.cn/)
- **推荐**：授予"所有文件访问权限"（Android 11+），让备忘录写入外部存储

---

## 🚀 使用指南

### 1. 初始配置

1. 安装 APK 并打开 App；按需授予通知权限。
2. 进入「设置」→「权限管理」，按功能申请通知/录音/日历权限，或打开通知读取等系统授权页。
3. 进入「设置」→「云端 API 端点与模型」，填写服务地址和 Key 后可测试连接；选择「检索模型」自动读取模型清单，或手动填写模型名，再保存。
4. 在「AI 对话」页选择已配置模型即可开始对话；点击输入框左侧的加号可读取文字文件，或进入语音、图片、文档录入流程。

### 2. 授予存储权限（推荐）

1. 进入「更多设置」→ 找到「📁 存储位置」卡片
2. 如显示红色警告，点击「🔓 授予存储权限」
3. 在系统设置里打开「所有文件访问权限」
4. 返回 App 后看到绿色提示即为成功

### 3. 配置监听与过滤

1. 点击「📱 选择要监听的应用」勾选目标应用
2. 点击「🔍 配置过滤规则」添加关键词（AND/OR 逻辑）
3. 开启「启用消息监听服务」开关

### 4. 语言切换

「更多设置」→「🌐 语言 / Language」→ 选择中文 / English / 跟随系统

### 5. 数据备份

「更多设置」→「💾 数据备份」：
- **导出数据**：选择保存位置，生成 ZIP
- **导入数据**：选择 ZIP 文件，恢复数据

### 6. 启用本地模型（可选，离线）

进入「备忘录 → 右上角齿轮 → AI 与日程设置」，选「本地模型（离线）」，然后三选一获取模型：

**方式一（推荐）：应用内下载**
1. 点「⬇️ 下载模型」→ 选择 Qwen2.5
2. 设置下载线程数（建议 16–32）→ 开始下载
3. 下载完成会自动校验并安装

**方式二：手动导入**：点「📥 导入插件 (.zip)」选择已下载的 zip

**方式三：自动搜寻**：把 zip 放到手机 Download 目录，点「🔍 自动搜寻」

安装后点「🔄 加载 / 重载」载入内存（首次约需数十秒），再点「保存设置」。

> ⚠️ 仅支持 arm64-v8a 架构；1.5B 模型约占 1–2GB 内存。
> ⚠️ 手动导入 / 自动搜寻需先授予「所有文件访问权限」（更多设置 → 存储位置）。

### 7. Webhook 使用示例

```bash
curl "http://<手机IP>:8080/?token=<您的Token>&msg=明天下午3点开会"
```

成功返回：`✅ 消息已成功交给 App 处理`

---

## 🧱 技术栈

| 类别 | 技术 |
|------|------|
| 语言 | Kotlin |
| 网络 | OkHttp 4.x (HTTP/1.1), Coroutines |
| 本地服务 | NanoHTTPD（Webhook + 本地模型 OpenAI 兼容接口） |
| 本地推理 | MNN 引擎（JNI / C++），插件化模型分发 |
| 存储 | SharedPreferences + 外部文件存储 |
| 系统 API | NotificationListenerService, CalendarContract, WindowManager, Foreground Service, Storage Access Framework |
| 国际化 | AppCompatDelegate.setApplicationLocales |
| 架构 | Strategy Pattern (AI 引擎抽象), Observer Pattern (配置监听) |

---

## 📂 项目结构

```
app/src/main/java/com/example/qqaihelper/
├── BaseActivity.kt              # Activity 基类（统一页面切换动画）
├── HomeActivity.kt              # 主入口（四栏导航）
├── MainActivity.kt              # 遗留配置界面（当前不作为主入口）
├── SettingsActivity.kt          # 更多设置（保活、定时、Webhook、语言、备份）
├── AiOptionsActivity.kt         # 云端/本地模型设置与插件管理
├── MemoListActivity.kt          # 备忘录列表（折叠/多选）
├── LogViewerActivity.kt         # 日志查看器
├── ModelCatalog.kt              # 可下载模型清单（可扩展）
├── ModelDownloader.kt           # 多线程下载（分段/续传/校验）
├── DownloadService.kt           # 下载前台服务（进度通知）
├── QQNotificationListener.kt    # 核心服务：监听 → AI → 写入
├── AiReplyParser.kt             # 纯逻辑：AI 回复解析（可单测）
├── MemoParser.kt                # 纯逻辑：备忘录解析与过滤（可单测）
├── MessageFilter.kt             # 纯逻辑：关键词过滤与包名映射（可单测）
├── ScheduleWindow.kt            # 纯逻辑：定时窗口判断（可单测）
├── WebhookServer.kt             # 局域网 HTTP 服务
├── KeepAliveService.kt          # 前台保活服务
├── PixelWindowManager.kt        # 1 像素悬浮窗
├── BootReceiver.kt              # 开机自启
├── MemoAdapter.kt               # 备忘录适配器（折叠/展开、多选）
├── LocaleHelper.kt              # 语言管理工具
├── StorageHelper.kt             # 存储路径管理（外部优先，私有降级）
├── DataExporter.kt              # 数据导出（ZIP）
├── DataImporter.kt              # 数据导入（ZIP）
└── AppLogger.kt                 # 全局日志工具
```

本地模型插件模块（可整体删除以移除本地模型功能）：

```
localllm/src/main/
├── java/com/example/qqaihelper/localllm/
│   ├── LocalLlmManager.kt       # 总控 API（插件查询 / 加载 / 服务生命周期）
│   ├── PluginManager.kt         # 插件管理（安装 / 列表 / 删除 / 自动搜寻）
│   ├── LocalLlmServer.kt        # 127.0.0.1:8090 OpenAI 兼容服务
│   └── LocalLlmEngine.kt        # JNI 桥（load / chat / release）
├── cpp/llm_jni.cpp              # MNN LLM 的 JNI 封装
└── jniLibs/arm64-v8a/           # libMNN.so / liblocalllm.so / libc++_shared.so
```

---

## 🔒 隐私与安全

- ✅ 用户配置（API Key、过滤规则、Token）仅保存在手机本地 SharedPreferences
- ✅ 备忘录存储在设备外部存储（Download 目录），用户可直接查看
- ✅ 日志存储在 App 私有目录
- ✅ 日程/消息分析只发送到你选择的云端服务，或由本地模型离线处理；云端转写、图片识别等单独数据流会先展示目的地并要求确认
- ✅ 录音暂存于 App 私有缓存并在流程结束/页面离开时清理；导入的 Whisper 模型仅存于 App 私有文件目录
- ✅ 图片识别请求只包含所选图片和必要的任务说明，不附带日程/画像；解析器预览确认前不会进入统一分析
- ✅ 导出的 ZIP 备份包含敏感信息，请妥善保管
- ⚠️ Webhook 默认关闭，仅局域网可访问，请设置强 Token
- ⚠️ 请勿使用不可信的 API 服务商

---

## ⚠️ 免责声明

1. 本软件仅供个人学习与效率提升使用，请勿用于任何非法用途
2. 系统通知监听方案下，部分定制 ROM（MIUI、ColorOS 等）可能杀后台，需手动设置电池白名单
3. 开发者不对因系统限制、API 服务商问题导致的功能失效负责

---

## 🤝 贡献与反馈

| 类型 | 链接 |
|------|------|
| 提交 Bug | [Issues](https://github.com/SWSP-Git/messageAIHelper/issues) |
| 代码贡献 | [贡献指南](CONTRIBUTING.md) |
| 行为规范 | [行为准则](CODE_OF_CONDUCT.md) |
| 安全漏洞 | [安全政策](SECURITY.md) |
| 更新日志 | [CHANGELOG.md](CHANGELOG.md) |
| 详细文档 | [Wiki](https://github.com/SWSP-Git/messageAIHelper/wiki) |

---

## 📄 开源协议与第三方声明

本项目采用 [GPL-3.0 License](LICENSE) 协议开源。原始项目版权归 SWSP-Git；贡献者与后续修改记录见仓库提交历史。除非相应文件另有说明，项目内新增与修改内容不改变上游作品的版权与许可声明。APK 内的 `assets/THIRD-PARTY-NOTICES.txt` 及 `assets/licenses/` 收录 MNN、whisper.cpp、NanoHTTPD 与应用许可证；PDF/XLSX Python 依赖的许可证保留在 `assets/python-dependencies.zip` 各依赖的 dist-info 目录中。第三方名称仅用于识别对应项目；本项目的集成或修改不代表上游审核、赞助或背书。

---

## 🌟 支持项目

如果这个项目对你有帮助，欢迎点个 ⭐ **Star** 支持一下！

---

---

# messageAIHelper (English)

> 🔔 Capture notifications · 🤖 AI parsing · 📅 Silent calendar · 📝 Smart memo · 🌐 Bilingual

## 📖 Introduction

**messageAIHelper** is a **localized automation assistant** based on Android notification listening and AI LLM APIs.

It captures notifications from WeChat, QQ, DingTalk, and parses them via OpenAI-compatible APIs:

- ✅ Messages with clear time → **silently written to system calendar**
- ✅ Pure information (codes, accounts, amounts) → **archived to Memo** with key info highlighted in red
- ✅ AI generates **action suggestions**, optionally checking **schedule conflicts**
- ✅ Memos support **importance levels** (High/Medium/Low), default shows only medium+ entries

**Data Persistence**: Memos stored in external storage (`/sdcard/Download/messageAIHelper/`), survives uninstall; also supports **ZIP backup export/import**.

**i18n**: Built-in Chinese/English with instant switching.

All data processed locally. Only AI parsing sends message text to your configured API.

## ✨ Features

### 🔔 Notification Monitoring & AI Parsing

| Feature | Description |
|---------|-------------|
| 📱 Multi-app monitoring | QQ, WeChat, DingTalk, WeCom (customizable) |
| 🔍 Keyword filtering | Per-app rules with **AND / OR** logic |
| ⚡ Debouncing | 10-second dedup to save AI quota |
| 📅 Silent calendar write | Native `CalendarContract`, no Shizuku/MacroDroid |
| 🔑 Key info extraction | Codes, pickup IDs, amounts highlighted in red |
| 💡 AI suggestions | Next-step action advice per message |
| ⚠️ Conflict detection | Checks ±30 min before writing |
| ⭐ Importance levels | High/Medium/Low, low entries filtered by default |

### 📝 Memo Module

- AI auto-archives "pure information" messages; **schedule messages are also archived**
- **Collapsible cards**: compact view by default (importance/sender/time/key info/suggestion/summary), tap to expand details
- **Multi-select**: long-press to select, with select-all / share / delete / cancel
- Key info in red, AI suggestions in blue
- **Importance tags**: red/orange/gray pills for High/Medium/Low
- **Smart filter**: hides low-importance by default, one-tap to show all
- Data survives app uninstall (external storage)

### 🧠 Local Model (Offline Inference)

- **Fully offline**: runs a small model (e.g., Qwen2.5-1.5B 4bit) on-device via the [MNN](https://github.com/alibaba/MNN) engine; no network, no API quota
- **⬇️ In-app download**: built-in "Download Model" button, fetching from **ModelScope CDN** (multi-thread, resumable, SHA-256 verified, auto-install)
- **Plugin-based**: models imported as `.zip` plugins (with `plugin.json` + weights); keeps the APK lightweight
- **Auto Scan**: one-tap scan of Download / Documents to find and install plugin packages
- **Cloud/Local switch**: toggle in "AI & Schedule"; local service runs at `127.0.0.1`
- Multiple plugins supported; one loaded at a time

> ⚠️ Local inference supports **arm64-v8a** only.

### 🌐 Bilingual (Chinese / English)

- Full UI coverage
- Instant language switching
- "Follow System" option

### 💾 Data Backup

- **External storage persistence**: memos written to Download folder
- **ZIP export/import**: one-tap backup of all data
- **Storage status indicator**

### 🤖 Unified Schedule and Profile Analysis

Cloud and local providers share one analysis coordinator. Every analysis receives all effective schedule items and confirmed profiles; the legacy three-mode and “look ahead N days” controls are retired. Reminder and pre-write conflict checks are performed by app logic.

### 🎙️ Audio, Image, and Document Input

- Recording and WAV/M4A files use a fixed “transcribe → editable preview → explicit confirmation → analyze” pipeline. Microphone permission is requested only after the user taps Record.
- The user imports a Whisper base model, which is SHA-256 verified before private app storage. Cloud transcription displays its destination and requires consent before upload. Temporary recordings are removed when processing ends or the input page is left.
- For timetables, choose an image from the manual input screen in AI Chat. Use a vision-capable HTTPS model (base URL or full route); a separate image model can be configured in AI settings. Review and edit the text before submission. If each line is a complete event, opt into separate analysis (2–20 lines, one request per line). Otherwise the text is analyzed as a single entry.
- Image recognition displays its destination and does not send schedule/profile context. PDF/XLSX use bundled deterministic parsers and an editable preview. Generated third-party tools remain pending until manually reviewed.

### 🔌 Webhook HTTP Server

- Built-in lightweight HTTP server (NanoHTTPD)
- LAN devices can POST messages via HTTP
- Token auth + message length limit

### 🛡️ Background Keep-Alive

- **Foreground service** with processed-message counter
- **1-pixel transparent overlay** to boost process priority
- **Boot auto-start**
- **Battery optimization whitelist**

### 📋 In-App Log Viewer

- View runtime logs without PC
- One-tap sharing via FileProvider
- Auto-truncates log file at 2MB

### 🎨 UI / UX

- **Dark theme** for all pages except home
- **Unsaved changes protection**
- **Page transition animations** — full slide-in/out
- **Material Ripple** on all buttons
- **Dialog animations** — scale + fade

## 🛠️ Requirements

- Android 8.0 (API 26) or higher
- OpenAI-compatible AI service (e.g., [SiliconFlow](https://siliconflow.cn/))
- **Recommended**: Grant "All files access" (Android 11+) for external storage

## 🚀 Usage Guide

### 1. Initial Setup
1. Install APK and launch; grant notification permission when requested.
2. Open **Settings → Permissions** to request runtime permissions as needed or open Android special-access pages.
3. Open **Settings → Cloud API Endpoint and Model**, enter the service endpoint and key, test the connection, discover models, and save.
4. Choose the configured model in **AI Chat**. Use the plus button beside the composer for text files or the audio/image/document input workflows.

### 2. Grant Storage Permission (Recommended)
1. Go to "More Settings" → "📁 Storage Location"
2. If red warning, tap "🔓 Grant Storage Permission"
3. Enable "All files access" in system settings
4. Return to app; green indicator means success

### 3. Configure Monitoring
1. Tap "📱 Select Apps to Monitor"
2. Tap "🔍 Configure Filter Rules" to add keywords (AND/OR)
3. Enable the monitoring service switch

### 4. Language Switch
"More Settings" → "🌐 Language / 语言" → Choose 中文 / English / Follow System

### 5. Data Backup
"More Settings" → "💾 Data Backup":
- **Export**: choose location, generates ZIP
- **Import**: pick ZIP to restore

### 6. Enable Local Model (Optional, Offline)

Go to "Memo → gear icon → AI & Schedule", select "Local Model (Offline)", then obtain the model in one of three ways:

**Option 1 (recommended): In-app download**
1. Tap "⬇️ Download Model" → choose Qwen2.5
2. Set download threads (16–32 suggested) → Start
3. It auto-verifies and installs when done

**Option 2: Manual import**: tap "📥 Import Plugin (.zip)" and pick a downloaded zip

**Option 3: Auto Scan**: put the zip in Download, tap "🔍 Auto Scan"

Then tap "🔄 Load / Reload" to load into memory (first load takes tens of seconds), and "Save".

> ⚠️ arm64-v8a only; a 1.5B model uses ~1–2GB RAM.
> ⚠️ Manual import / Auto Scan require "All files access" (More Settings → Storage Location).

### 7. Webhook Example

```bash
curl "http://<phone-IP>:8080/?token=<your-token>&msg=Meeting tomorrow 3pm"
```

Success: `✅ 消息已成功交给 App 处理`

## 🧱 Tech Stack

| Category | Tech |
|----------|------|
| Language | Kotlin |
| Network | OkHttp 4.x (HTTP/1.1), Coroutines |
| Local Server | NanoHTTPD (Webhook + local model OpenAI-compatible API) |
| Local Inference | MNN engine (JNI / C++), plugin-based model distribution |
| Storage | SharedPreferences + External file storage |
| System APIs | NotificationListenerService, CalendarContract, WindowManager, Foreground Service, SAF |
| i18n | AppCompatDelegate.setApplicationLocales |
| Patterns | Strategy (AI Engine), Observer (Config) |

## 📂 Project Structure

```
app/src/main/java/com/example/qqaihelper/
├── BaseActivity.kt              # Activity base (transition animations)
├── HomeActivity.kt              # Home dashboard
├── MainActivity.kt              # Config Center (API, whitelist, filters)
├── SettingsActivity.kt          # More Settings (keep-alive, schedule, webhook, language, backup)
├── AiOptionsActivity.kt         # AI & Schedule Settings (+ local model)
├── MemoListActivity.kt          # Memo list (collapse/multi-select)
├── LogViewerActivity.kt         # Log viewer
├── ModelCatalog.kt              # Downloadable model catalog
├── ModelDownloader.kt           # Multi-thread downloader
├── DownloadService.kt           # Download foreground service
├── QQNotificationListener.kt    # Core service: listen → AI → write
├── AiReplyParser.kt             # Pure logic: AI reply parser (unit-testable)
├── MemoParser.kt                # Pure logic: memo parser & filter (unit-testable)
├── MessageFilter.kt             # Pure logic: keyword filter & package mapping
├── ScheduleWindow.kt            # Pure logic: schedule time window
├── WebhookServer.kt             # LAN HTTP server
├── KeepAliveService.kt          # Foreground keep-alive service
├── PixelWindowManager.kt        # 1-pixel overlay
├── BootReceiver.kt              # Boot auto-start
├── MemoAdapter.kt               # Memo adapter (collapse/expand, multi-select)
├── LocaleHelper.kt              # Language management
├── StorageHelper.kt             # Storage path manager (external-first)
├── DataExporter.kt              # Data export (ZIP)
├── DataImporter.kt              # Data import (ZIP)
└── AppLogger.kt                 # Global logger
```

Local model plugin module (removable to drop the local-model feature):

```
localllm/src/main/
├── java/com/example/qqaihelper/localllm/
│   ├── LocalLlmManager.kt       # Control API (plugin query / load / server lifecycle)
│   ├── PluginManager.kt         # Plugin mgmt (install / list / delete / auto-scan)
│   ├── LocalLlmServer.kt        # OpenAI-compatible server at 127.0.0.1:8090
│   └── LocalLlmEngine.kt        # JNI bridge (load / chat / release)
├── cpp/llm_jni.cpp              # MNN LLM JNI wrapper
└── jniLibs/arm64-v8a/           # libMNN.so / liblocalllm.so / libc++_shared.so
```

## 🔒 Privacy & Security

- ✅ User configs (API Key, filters, tokens) stored locally in SharedPreferences
- ✅ Memos stored in device external storage (Download folder)
- ✅ Logs stored in app's private directory
- ✅ Schedule/message analysis uses the selected cloud provider or local inference; cloud transcription and image recognition are separate data flows with destination disclosure and explicit consent
- ✅ Temporary recordings stay in app-private cache and are cleared after the flow/page lifecycle; imported Whisper models remain in app-private storage
- ✅ Image recognition sends the selected image and task instruction only, without schedule/profile context; parsed content is not analyzed until preview confirmation
- ✅ Exported ZIP contains sensitive info; keep it safe
- ⚠️ Webhook disabled by default, LAN-only; use strong Token
- ⚠️ Do not use untrusted API providers

## ⚠️ Disclaimer

1. For personal learning and efficiency purposes only
2. Some customized ROMs (MIUI, ColorOS) may kill background processes; manual whitelist setup required
3. Developer not responsible for failures caused by system restrictions or API provider issues

## 🤝 Contributing & Feedback

| Type | Link |
|------|------|
| Report bugs | [Issues](https://github.com/SWSP-Git/messageAIHelper/issues) |
| Code contribution | [CONTRIBUTING.md](CONTRIBUTING.md) |
| Code of conduct | [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) |
| Security policy | [SECURITY.md](SECURITY.md) |
| Changelog | [CHANGELOG.md](CHANGELOG.md) |
| Full docs | [Wiki](https://github.com/SWSP-Git/messageAIHelper/wiki) |

## 📄 License and Third-Party Notices

This project is licensed under [GPL-3.0](LICENSE). The original project copyright belongs to SWSP-Git; contributors and subsequent modifications are recorded in Git history. Unless a file says otherwise, project changes do not replace upstream copyright or license notices. The APK includes `assets/THIRD-PARTY-NOTICES.txt` and `assets/licenses/` for MNN, whisper.cpp, NanoHTTPD and the application license. Licenses for the PDF/XLSX Python dependencies are retained in each dependency's dist-info directory inside `assets/python-dependencies.zip`. Third-party names identify their respective projects; integration or modification here does not imply upstream review, sponsorship, or endorsement.

## 🌟 Support

If this project helps you, please give it a ⭐ **Star**!
