# Notify

**文档语言**  [简体中文](README.md) · [English](docs/translations/en/README.md) · [日本語](docs/translations/ja/README.md) · [한국어](docs/translations/ko/README.md) · [Español](docs/translations/es/README.md)

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Language-Kotlin-blue.svg)](https://kotlinlang.org)
[![License](https://img.shields.io/badge/License-GPL--3.0-orange.svg)](LICENSE)
[![Android CI](https://github.com/LiuChip/Notify/actions/workflows/android-ci.yml/badge.svg)](https://github.com/LiuChip/Notify/actions/workflows/android-ci.yml)

Notify 是一款以通知为入口的轻量 Android 助手。它在本地保存日程、待办、备忘和对话，并使用用户选择的 AI 模型协助整理信息。

## 项目定位

- 用户数据默认保存在设备上。云端模型请求和工具操作由用户配置并授权。
- 应用以通知捕获、日程和待办管理、提醒及 AI 整理为核心，不以通用项目管理或自动化平台为目标。
- 应用显示名称为 `Notify`，当前 Android `applicationId` 为 `com.github.liuchip.notify`。Kotlin 源码包暂保留 `com.example.qqaihelper`，以减少与应用身份迁移无关的文件路径改动。
- Notify 的首个正式版本为 **1.0**（Android `versionCode` 为 `10`）。版本规则与变更见[更新日志](CHANGELOG.md)。
- Release APK 与 AAB 分别不得超过 100,000,000 字节。安装后应用、模型、数据库、附件、运行时和缓存合计硬上限为 300,000,000 字节。用户工具包和其专属依赖单独计量。

## 主要功能

### 通知与日程

- 监听用户选择的应用通知，并支持过滤、处理记录和安全重试。
- 将通知整理为一个或多个日程、待办或备忘候选，用户可以逐条审阅。
- 日程、待办和备忘使用统一的数据规则，支持来源记录、变更历史、提醒、子任务和回收站恢复。
- 底部有「日程」「对话」「工具」「设置」四栏。日程为空时，可在「今日」打开「快速上手」，也可随时从设置中重新打开。
- 在「日程」中切换「全部」「今日」或事件分组。「今日」会显示今天截止或今天有提醒的待办。没有截止时间的待办需要设置单次或循环提醒。
- 支持搜索、按日期范围筛选、查看草稿、勾选完成和撤销删除。删除的事项也能从回收站恢复。
- 在「设置 → 关于」点「检查更新」查看正式版，或点「源代码」在浏览器打开项目仓库。
- 支持通过标准 iCalendar 文件导入和导出。应用数据库仍是内部数据源。

### AI 对话与输入

- 支持 OpenAI-compatible 模型端点、多轮对话、本地会话和按任务绑定模型。
- 在云端模型设置中查看 `/models` 返回的能力，按需调整工具调用、流式输出、协议格式和上下文及输出上限。发送图片和文件前须分别确认对应能力。
- Agent 使用模型原生工具调用执行日程、提醒、查询和工具操作，应用会重新检查权限和工具状态。
- 支持系统分享的文字、图片和文件，以及在发送前审阅附件。
- 支持模型调用次数和 Token 统计。只有 Provider 明确返回 Token 数时才记录为准确值。
- 可选本地模型由 `localllm` 模块提供。模型权重不默认打入主 APK。下载和解压模型也受 300 MB 总预算限制。清单中的模型可能因剩余预算不足而无法安装。

### 工具与数据保护

- 支持用户工具包的导入、审阅、启停和删除。第三方代码沿用应用权限运行，不应视为操作系统级沙箱。
- 支持受控 Python 与文档处理入口。Python 环境和大型模型按需初始化。
- 支持完整备份预览与恢复、回收站以及设备迁移。API Key、端点密钥和第三方授权不会作为普通备份内容迁移。
- 文件与存储操作遵守 300 MB 应用数据预算。超限时优先处理可清理缓存，保留用户数据。

## 迁移旧数据

- 旧应用 `com.example.qqaihelper` 可与 Notify 并存。先在旧版导出备份，再到 Notify 的“设置 → 应用备份与迁移 → 预览并恢复”选择合并。核对数据和提醒、重新授权并配置密钥前，请保留旧应用和备份。
- 只迁移旧备忘时，到“设置 → 导入旧备忘”优先选择 `memo_list.txt`。旧 ZIP 可能含有密钥，请勿分享。
- 旧版没有导出入口，或已安装同一应用 ID 但签名不同的调试版时，请先阅读[迁移指南第 8 节](DEVELOPMENT.md)。在备份可用性得到验证前，请勿卸载或清除数据。

## 隐私与权限

通知读取、通知显示、精确闹钟、麦克风、应用查询和 Agent 工具等能力需要由用户启用或确认。具体权限取决于功能和 Android 版本。

API Key、端点密钥和个人应用数据不得写入源码、测试夹具、日志或公开 Issue。导出的备份、附件、通知内容和工具工作区可能包含敏感信息。漏洞报告和数据边界见 [SECURITY.md](SECURITY.md)。

## 从源码构建

当前构建使用 JDK 21、Gradle Wrapper、Android API 37、NDK 27.2.12479018 和 CMake 3.22.1。干净设备上的安装、构建、签名与测试说明见 [DEVELOPMENT.md](DEVELOPMENT.md)。

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

常规开发仅运行受改动影响的测试。发布批次、必要的跨模块验证或明确要求时再运行更大范围测试。真机测试应由开发者指定设备，模拟器结果不能代替厂商后台策略验收。

## 仓库结构

```text
app/src/main/java/com/example/qqaihelper/
├── agent/       # Agent 运行、工具协议和 Python 接口
├── ai/          # 模型 Provider、解析和决策
├── data/        # 能力图、SQLite、Repository 和迁移
├── input/       # 音频、图片和文件输入
├── reminder/    # 提醒调度与恢复
├── tools/       # 工具包、导入审查和文档适配器
└── ui/          # Activity、Fragment、ViewModel 和交互
localllm/        # 可选的本地模型模块
tools/           # 可复现的检查和构建辅助脚本
docs/            # 稳定的验收矩阵与主要文档译文
```

## 项目文档

| 文档 | 内容 |
| --- | --- |
| [DEVELOPMENT.md](DEVELOPMENT.md) | 工具链、构建和发布准备 |
| [CONTRIBUTING.md](CONTRIBUTING.md) | 贡献流程与代码要求 |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | 社区讨论与协作行为准则 |
| [SECURITY.md](SECURITY.md) | 安全边界与漏洞报告 |
| [CHANGELOG.md](CHANGELOG.md) | 面向用户的版本记录 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | AppGraph 与能力图的职责边界 |
| [docs/ACCEPTANCE-MATRIX.md](docs/ACCEPTANCE-MATRIX.md) | 主机、模拟器、真机和发布验收矩阵 |
| [GitHub Issues](https://github.com/LiuChip/Notify/issues) | 产品需求和任务状态 |

实现计划、一次性调试日志、设备截图、机器路径和本地交接资料不属于公开产品文档，不应提交到仓库。

## 许可证

本项目使用 [GPL-3.0](LICENSE) 许可证。第三方组件和运行时的许可证以对应源码及 APK 内的许可文件为准。
