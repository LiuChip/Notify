# 贡献指南

感谢你对 `Notify` 的关注。项目欢迎 Bug 报告、功能建议、文档改进和代码贡献。

## 1. 先从 Issue 开始

提交代码前，先搜索现有 [Issues](https://github.com/LiuChip/Notify/issues)：

- Bug 使用 Bug 模板；
- 新功能使用 Feature 模板；
- 较大的重构先建立 Issue，写清楚目标、非目标、风险和验收标准；
- 一次性实施计划、设备验收记录、临时调试日志不要直接提交到仓库；
- 如果计划最终对用户有价值，只把稳定结论提炼到 `README.md`、`SECURITY.md` 或 `CHANGELOG.md`。

项目需求和优先级以 GitHub Issues 为准。

## 2. 开发环境

可使用 Android Studio 或等效 Android 工具链；仓库的精确 JDK、Android SDK、NDK、CMake 版本与干净设备的构建步骤见 [DEVELOPMENT.md](DEVELOPMENT.md)。真机或模拟器仅用于验收，不应把设备数据、ADB 日志或模拟器镜像复制进仓库。

不要提交 `local.properties`、签名文件、API Key、模型 Key、用户数据或含敏感信息的日志。Release 签名必须通过本机未跟踪配置或 CI Secret 提供。

## 3. 常用检查

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

普通开发按改动范围运行定向测试，不需要每次启动全量回归。验收分层和 Release 门槛见 [docs/ACCEPTANCE-MATRIX.md](docs/ACCEPTANCE-MATRIX.md)。

Release 构建和签名的约束见 [DEVELOPMENT.md](DEVELOPMENT.md)；签名配置缺失时不要把产物当作可分发的正式包。

如果修改了本地模型、Python、文档解析、工具包或通知后台能力，还应在 Issue 或 Pull Request 中说明：

- 使用的构建参数；
- 是否需要额外的本地 payload；
- JVM/设备测试结果；
- 是否进行了真机验收；
- 尚未覆盖的风险。

## 4. 代码和架构要求

- 遵循 Kotlin 官方风格，优先保持纯逻辑可单元测试；
- UI 不应直接持有数据库或工具执行细节；
- Agent 工具必须在应用侧重新检查权限、参数和副作用，不能相信模型的文字描述；
- 网络请求、文件输入、Python 输出和日志必须有大小、时间和生命周期边界；
- 新的持久化字段必须考虑迁移、旧数据兼容和失败回滚；
- 不要为了修一个页面问题复制一套新的 Repository、LLM 客户端或工具协议；
- 不要在系统提示词中放入 Key、端点、设备路径或其他机密。

## 5. 文档和仓库卫生

仓库只保留稳定、可复用的公开文档：

- `README.md` 介绍项目定位、使用方法、数据迁移和构建步骤，并提供语言与文档索引。
- 更新主要文档时，请同步核对 [`docs/translations/`](docs/translations/README.md) 中对应的四种译文。
- `SECURITY.md`：安全边界和漏洞报告；
- `CONTRIBUTING.md`：协作规则；
- `DEVELOPMENT.md`：开发机环境与构建指南；
- `CHANGELOG.md`：面向用户的版本变化；
- `docs/ACCEPTANCE-MATRIX.md`：主机、模拟器、真机和发布验收要求；
- 许可证、行为准则、Issue/PR 模板。

以下内容不应提交：

- Android SDK、NDK、模拟器镜像、Docker 镜像或 Gradle 缓存；
- `build/`、`.cxx/`、`.externalNativeBuild/`、APK/AAB、测试报告和临时截图；
- ADB/Logcat 输出、真实设备信息、用户附件、API 请求全文；
- 主机绝对路径、一次性交接文档、过期 Plan、批次验收证据和个人工作笔记。

本地清理时优先使用 Android Studio/SDK Manager、Docker 自带清理功能或系统回收站。不要把清理动作涉及的个人路径和设备数据写进文档或提交记录。

## 6. Commit 与 Pull Request

提交信息应说明结果而不是过程，例如：

```text
fix(agent): persist tool result before rendering final answer
docs: clarify local build artifacts and security boundaries
refactor(schedule): introduce unified organized item model
```

Pull Request 至少需要包含：

- 变更目的和关联 Issue；
- 影响范围和已知非目标；
- 测试命令及结果；
- 数据库、权限、网络和兼容性影响；
- 如有未完成验收，明确列出，不要把模拟器通过当成真机通过。

## 7. 安全问题

不要在公开 Issue、PR 或日志中发布 API Key、个人数据或可利用细节。请遵循 [SECURITY.md](SECURITY.md) 的报告流程。
