# Notify

> 项目原名 messageAIHelper；产品名称已确定为 Notify，Android 应用标识与代码迁移跟踪于 [Issue #35](https://github.com/LiuChip/messageAIHelper/issues/35)。当前源码/已安装版本尚未完成该迁移。

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Language-Kotlin-blue.svg)](https://kotlinlang.org)
[![License](https://img.shields.io/badge/License-GPL--3.0-orange.svg)](LICENSE)
[![Android CI](https://github.com/LiuChip/messageAIHelper/actions/workflows/android-ci.yml/badge.svg)](https://github.com/LiuChip/messageAIHelper/actions/workflows/android-ci.yml)

> 在设备本地捕获通知、整理日程与信息，并通过可配置的 AI、工具包和本地模型完成自动化。

## 1. 项目定位

`Notify` 是一款以通知为入口的轻量 Android 助手：监听用户选择的应用通知，协助整理为日程、待办或备忘，并在本地保存信息。AI 对话和工具用于支持这一核心流程，不以扩展成通用项目管理、笔记或自动化平台为目标。

项目的基本原则是：

- 用户数据默认留在设备上；
- 功能遵循轻量化原则：优先保障通知捕获、日程/待办跟踪与必要的 AI 整理；
- 发布 APK 目标上限为 100 MB；本体、用户数据和缓存占用目标为 300 MB，最终硬上限仍待在 300–500 MB 范围内确认；用户工具包作为扩展单独计量，不计入该占用预算；
- 云端请求只在用户配置并启用对应服务后发出，图片、音频等手动输入遵循单独的确认流程；
- 任何会产生副作用的 Agent 工具都必须经过应用侧权限与参数检查；
- 构建产物、模拟器数据、设备日志、SDK 和本机缓存不进入 Git；
- 复杂的开发计划和一次性验收记录放在 GitHub Issues/PR 中，不作为产品文档维护。

> 当前仓库仍处于持续演进阶段。AI Agent、多模态附件、工具包运行时和界面正在逐步收敛，发布版本的具体变化以 [CHANGELOG.md](CHANGELOG.md) 为准。

## 2. 当前能力

### 2.1 通知与信息整理

- 通过 Android `NotificationListenerService` 监听用户选择的应用，支持读取系统提供的展开文本与多条消息；
- 支持包名、应用和关键词过滤；
- 将通知交给云端 OpenAI-compatible 模型或本地模型分析；
- 将纯信息归档为备忘；
- 对包含明确时间的信息生成日程或待办候选；
- 支持草稿、确认、撤销和基础冲突检查。

### 2.2 日程与待办

- 日程、待办、备忘和草稿在应用内本地保存；
- 支持手动新建、编辑、完成、删除和提醒；
- 未完成的逾期待办会保留在日程列表顶部，已结束的日程可通过搜索查看；
- 支持全天事项、起止日期和提醒恢复；
- AI 对话可以通过工具调用创建、查询、修改或删除日程，但实际写入必须以工具执行结果为准；
- 当前项目的主要真源是应用自身的数据存储和提醒模块，系统日历同步不作为所有版本都保证的行为。

### 2.3 AI 对话与 Agent

- 多轮会话、模型选择和本地历史；
- 支持模型原生 `tool_calls` 的 Agent 循环；
- 支持日程工具、会话工作区、文件读写、工具包管理、受限 Python 和受限终端；
- 工具执行过程、确认状态和结果可以在对话中查看；
- 需要用户确认的操作不会仅凭模型文字宣称而执行。

当前 Agent 能力正在从“可用的工具调用循环”继续重构为统一的、可恢复的 Agent Runtime。后续会逐步完善结构化 transcript、进程恢复、幂等执行和原生多模态消息。

### 2.4 工具包、Python 与文档处理

- 支持创建、导入、审核、启用、停用和删除用户工具包；
- 支持应用内 CPython、受限 Python 计算和受控的 `pip install`；
- 支持已审核工具使用固定的文档处理入口；
- 内置 PDF/XLSX/DOCX 处理能力按版本提供，具体支持范围以应用中的工具状态为准；
- “终端”是受限命令执行器，不是完整的 Termux、Bash 或 root shell；
- 第三方工具沿用应用权限运行，不等同于操作系统级沙箱，使用前必须审查源码和能力声明。

### 2.5 输入、模型与本地能力

- 支持 OpenAI-compatible 云端模型端点、连接测试和远程模型检索；
- 文本模型默认连接超时 15 秒，首个输出等待 120 秒。收到思考、回答或工具调用片段后，允许空闲 120 秒，单次请求最长 10 分钟。
- 文本请求上限 2 MiB，超限时从最早的完整对话轮次开始裁剪。当前轮超限会在发送前提示。非流式响应、单个流式事件和累计回答文本各限 1 MiB，完整流式响应限 8 MiB。
- 支持音频录入和可选的本地 Whisper 转写；
- 输入能力依发布版本和 Provider 能力而定；统一附件存储、系统分享入口和文本/图片/文件同消息发送方案仍在 Issue [#10](https://github.com/LiuChip/messageAIHelper/issues/10) 与 [#25](https://github.com/LiuChip/messageAIHelper/issues/25) 中规划，不把未完成的能力描述为已交付；
- 支持可选的 `localllm` 本地模型模块，模型插件和权重不默认塞入主 APK。模型服务仅监听本机回环地址 `127.0.0.1`，应用不接收局域网消息投递。

## 3. 隐私、权限与数据边界

应用可能使用以下系统能力，均应由用户主动开启或确认：

- 通知读取；
- 网络访问；
- 日历相关权限（仅在对应功能实际需要时）；
- 精确闹钟和通知权限；
- 麦克风；
- 前台服务、开机启动和悬浮窗；
- 查询已安装应用；
- 用户明确开启的 Agent 工具能力。

API Key、端点、筛选规则和应用数据只保存在本地，不写入源码、资源、测试数据或提交记录。导出的备份、日志、模型请求和工具工作区可能包含敏感内容，请勿上传到公开 Issue 或 Pull Request。详细安全边界、漏洞报告方式和第三方工具注意事项见 [SECURITY.md](SECURITY.md)。

## 4. 快速开始

### 4.1 使用发布包

1. 安装 APK；
2. 在“设置/权限”中主动开启通知读取、通知、精确闹钟等需要的能力；
3. 在模型设置中填写 OpenAI-compatible 端点、Key 和模型名；
4. 使用“连接测试”确认端点可以访问；
5. 选择需要监听的应用和规则；
6. 首次使用 AI 工具、图片、音频或 Python 时，只开启实际需要的权限。

部分定制系统会冻结后台进程。若要依赖后台通知处理，请将应用加入系统电池优化或后台冻结白名单；具体操作随 ROM 版本变化。

### 4.2 从源码构建

仓库使用 Gradle Wrapper，版本以 `gradle/wrapper/gradle-wrapper.properties` 为准。当前主模块使用 Android API 37、NDK 27.2.12479018 和 CMake 3.22.1；CI 使用 JDK 21。干净设备上的完整安装、构建、签名和验收说明见 [DEVELOPMENT.md](DEVELOPMENT.md)。

```bash
# 查看 Gradle 与 Java 工具链
./gradlew --version

# JVM 单元测试
./gradlew :app:testDebugUnitTest

# 静态检查
./gradlew :app:lintDebug

# 构建 Debug / Release
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

首次构建可能需要下载 Gradle、Android SDK、NDK 和 Maven 依赖。`local.properties` 只保存本机路径或签名配置，不能提交。Release 签名信息只允许通过本机配置或 CI Secret 注入。

### 4.3 本地构建环境清理原则

本项目不要求把完整 Android SDK、模拟器镜像、Docker 镜像、Gradle 缓存、ADB 日志、APK/AAB、测试截图或临时工具保留在项目目录中。构建完成后可以按本机需要清理这些内容；清理时优先使用系统回收站、Android Studio/SDK Manager 或 Docker 自身的清理功能，不要把清理后的绝对路径、密钥、设备日志和用户数据写入 Git。

仓库只保留能够说明源码构建和必要检查的配置、脚本与许可证。生成目录由 [`.gitignore`](.gitignore) 排除。

## 5. 仓库结构

```text
app/src/main/java/com/example/qqaihelper/
├── ai/          # LLM 客户端、端点、模型能力和解析
├── agent/       # Agent 循环、工具协议、权限和 Python 运行入口
├── data/        # SQLite、Repository、会话和数据迁移
├── input/       # 音频、图片和文件输入
├── python/      # CPython / pip 安装桥接
├── reminder/    # 提醒调度与恢复
├── tools/       # 内置工具、工具包导入与审核
└── ui/          # 页面、Fragment、ViewModel 和交互

localllm/        # 可选本地模型插件模块
tools/           # 可复现的源码检查和少量打包辅助脚本
.github/         # CI、Issue 模板和 Pull Request 模板
```

## 6. 文档与协作规则

仓库中的文档按用途保持最小集合：

| 文件 | 用途 |
| --- | --- |
| `README.md` | 项目定位、能力、安装、构建和公开路线图 |
| `SECURITY.md` | 安全边界、漏洞报告和敏感数据处理 |
| `CONTRIBUTING.md` | 协作流程、代码要求和仓库卫生规则 |
| `DEVELOPMENT.md` | 干净设备的工具链、构建、签名和验收指南 |
| `CHANGELOG.md` | 面向用户的版本变更记录 |
| `LICENSE`、`CODE_OF_CONDUCT.md` | 许可和社区规则 |
| `.github/ISSUE_TEMPLATE/` | Bug 和功能需求收集模板 |

详细的拆分计划、临时验收记录、设备截图、主机路径、一次性调试日志和交接笔记不应直接进入仓库。它们应进入对应的 GitHub Issue、Pull Request 或本机忽略目录；如果内容对用户长期有价值，再提炼为本 README、`SECURITY.md` 或 `CHANGELOG.md` 的稳定说明。

## 7. 产品原则与路线图

Notify 是通知型软件，路线图按轻量、可解释、可恢复的原则推进。每项后续能力均以 Issue 跟踪；下表表示讨论中的方向，不是版本或交付承诺。

| 方向 | Issue |
| --- | --- |
| 通知可靠性、处理状态、多事项整理、变更追踪与提醒 | [#18](https://github.com/LiuChip/messageAIHelper/issues/18)、[#19](https://github.com/LiuChip/messageAIHelper/issues/19)、[#20](https://github.com/LiuChip/messageAIHelper/issues/20)、[#21](https://github.com/LiuChip/messageAIHelper/issues/21)、[#22](https://github.com/LiuChip/messageAIHelper/issues/22)、[#23](https://github.com/LiuChip/messageAIHelper/issues/23)、[#24](https://github.com/LiuChip/messageAIHelper/issues/24) |
| 多模态系统分享、分类用户画像、模型指定与调用统计 | [#25](https://github.com/LiuChip/messageAIHelper/issues/25)、[#26](https://github.com/LiuChip/messageAIHelper/issues/26)、[#27](https://github.com/LiuChip/messageAIHelper/issues/27)、[#28](https://github.com/LiuChip/messageAIHelper/issues/28) |
| 子任务拆解、空闲时间查询 | [#29](https://github.com/LiuChip/messageAIHelper/issues/29)、[#30](https://github.com/LiuChip/messageAIHelper/issues/30) |
| 回收站、完整备份迁移、iCalendar 文件交换 | [#31](https://github.com/LiuChip/messageAIHelper/issues/31)、[#32](https://github.com/LiuChip/messageAIHelper/issues/32)、[#33](https://github.com/LiuChip/messageAIHelper/issues/33) |
| 应用体积预算与 Notify 品牌/应用标识迁移 | [#34](https://github.com/LiuChip/messageAIHelper/issues/34)、[#35](https://github.com/LiuChip/messageAIHelper/issues/35) |
| 今日视图、日程与卡片交互 | [#12](https://github.com/LiuChip/messageAIHelper/issues/12)、[#13](https://github.com/LiuChip/messageAIHelper/issues/13) |

构建 Release APK 或 AAB 时，Gradle 和 CI 检查每个最终文件的实际大小，超过 100 MB（100,000,000 字节）即失败。安装后，应用本体、缓存和用户数据的磁盘占用目标为 300 MB，硬上限待确认。用户工具包单独统计，缓存清理不能误删用户数据。详见 [#34](https://github.com/LiuChip/messageAIHelper/issues/34)。

## 8. 贡献与反馈

- Bug：使用 [Bug Issue 模板](https://github.com/LiuChip/messageAIHelper/issues/new?template=bug_report.md)；
- 功能建议：使用 [Feature Issue 模板](https://github.com/LiuChip/messageAIHelper/issues/new?template=feature_request.md)；
- 代码贡献：先阅读 [CONTRIBUTING.md](CONTRIBUTING.md)；
- 安全问题：不要公开发布 Key、日志或可利用细节，先阅读 [SECURITY.md](SECURITY.md)；
- 版本变化：查看 [CHANGELOG.md](CHANGELOG.md)。

## 9. 许可证

本项目使用 [GPL-3.0](LICENSE) 许可证。第三方组件、模型运行库、Whisper、NanoHTTPD、PDF/XLSX 依赖及其许可证以 APK 内的 `assets/licenses/` 和对应源码目录为准。第三方名称仅用于识别对应项目，不代表其对本项目进行审核、赞助或背书。

## English summary

`Notify` is a local-first Android notification assistant for notification capture, schedule/task organization, AI conversations, user-approved tools, Python runtimes and optional local models. User data stays on-device by default. Cloud requests, permissions and side-effecting tools are explicit and user-controlled.

The repository intentionally keeps only stable public documentation. Detailed implementation plans, temporary acceptance evidence, screenshots, host-specific paths and generated build artifacts belong in GitHub Issues/PRs or ignored local directories, not in the source tree.

See [SECURITY.md](SECURITY.md), [CONTRIBUTING.md](CONTRIBUTING.md) and [CHANGELOG.md](CHANGELOG.md) for security, development and release information.
