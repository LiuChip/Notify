# 开发环境与构建指南

本文用于在一台干净的开发设备上从仓库开始工作。它记录当前仓库配置和 CI 实际使用的工具链；若 Gradle 配置或 CI 更新，应同步修订本文。产品方向和功能优先级以 GitHub Issues 为准。

## 1. 当前构建基线

以仓库配置为准，当前 Android 主工程使用：

| 项目 | 当前要求 |
| --- | --- |
| JDK | 21（与 `.github/workflows/android-ci.yml` 一致） |
| Gradle | Wrapper 9.6.0（由 `gradle/wrapper/gradle-wrapper.properties` 固定） |
| Android Gradle Plugin | 9.4.1（由 `gradle/libs.versions.toml` 固定） |
| Android SDK Platform | API 37（`compileSdk` / `targetSdk`） |
| Android NDK | 27.2.12479018（`app/build.gradle.kts` 固定） |
| CMake | 3.22.1（`app/build.gradle.kts` 固定） |
| Python 3 | 运行仓库中少量打包/检查测试时需要；不是 Android APK 构建的运行时依赖 |

应用 `minSdk` 为 26。上述是当前源码的要求，不是对未来工具版本的保证。优先使用 Android Studio 的 SDK Manager 安装对应 SDK Platform、NDK 和 CMake；不要为绕过构建错误而私自降低 `compileSdk`、`targetSdk`、NDK 或 Gradle 版本。

普通 Debug 构建不需要接入手机或模拟器，也不要求 Docker、Termux payload、本地模型权重或 API Key。`localllm` 是仓库中的可选本地模型模块；不要为普通构建下载或复制模型权重。

## 2. 获取源码与本机配置

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

从现有开发分支继续工作时，先确认分支和工作区状态，再按 GitHub Issue 的说明切换/建立分支。不要把另一台设备的缓存目录、SDK、模拟器镜像或个人临时交接文件复制进仓库。

首次构建前安装 Git、JDK 21、Android SDK Platform API 37、NDK 27.2.12479018 和 CMake 3.22.1。可使用 Android Studio 安装组件，也可以使用已有 Android SDK。Gradle Wrapper 会按仓库配置下载 Gradle 9.6.0 和 Maven 依赖；首次构建需要网络和额外磁盘空间。

Android Gradle Plugin 通过 SDK Manager 或 Android Studio 找到 Android SDK。若本机未由 IDE 写入 SDK 路径，可在仓库根目录创建仅限本机使用的 `local.properties`（该文件已被 Git 忽略）：

```properties
sdk.dir=/本机/Android/Sdk
```

路径仅为格式示例，请替换成当前设备实际路径。不要提交 `local.properties`。

## 3. 常用构建与检查

在仓库根目录执行：

```bash
# 确认 Java/Gradle 运行环境
java -version
./gradlew --version

# 受改动影响的 Kotlin/JVM 测试
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'

# Android 静态检查
./gradlew :app:lintDebug

# Debug APK
./gradlew :app:assembleDebug

# Release APK 与 AAB（分别检查 100 MB 上限）
./gradlew :app:assembleRelease :app:bundleRelease
```

针对 `dev` 和 `master` 的推送与 PR，CI 会运行以上检查，并扫描 Debug 和未签名 Release APK。若本机安装了 Python 3，可复现相关轻量检查：

```bash
python3 -B -m unittest discover -s tools/termux -p 'test_packaging.py'
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/release/app-release-unsigned.apk
```

签名构建请将上述 Release 扫描路径替换为实际 APK 路径。遇到失败时记录完整命令和脱敏后的错误信息，请勿公开提交包含本机路径、通知、密钥或用户数据的日志。

Debug APK 通常位于 `app/build/outputs/apk/debug/app-debug.apk`。安装到个人测试设备是可选步骤，需由开发者明确选择设备并确保安装包身份符合预期。模拟器/自动化测试不能替代真机对通知权限、后台限制、系统设置跳转、重启恢复和厂商省电策略的验收；将未实际执行的步骤标为“未验收”。

## 4. Release 签名

Release 签名不是普通 Debug 构建的前置条件。构建脚本只会在本机 `local.properties` 提供完整配置时创建 Release 签名配置；否则生成的 Release 产物不能视为可直接分发的正式签名包。当前读取的配置键为：

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

签名文件和密码只能通过安全的本机配置或受保护的 CI Secret 注入。不得把密钥、签名文件、API Key 或私有端点提交到源码、Issue、日志、测试夹具或截图中。不要复用本指南中的示例路径作为真实配置。

## 5. 可选的 Termux/CPython payload

普通 `assembleDebug` 不要求 `termuxPayloadDir`。只有明确要验证/构建携带 CPython 运行时 payload 的特定变体时，才需单独准备经过验证的 payload，并按 `app/build.gradle.kts` 要求提供：

- `bootstrap-arm64-v8a.zip`
- `bootstrap-arm64-v8a.zip.sha256`
- `jniLibs/arm64-v8a/libpython3.so`

随后通过本地 Gradle 属性 `-PtermuxPayloadDir=<payload目录>` 指定。payload 应按对应 Issue/工具说明从源码构建或安全获取；不要把运行时 payload、Docker 镜像、构建缓存或试验性目录加入普通源码提交。`task33CpythonSpike` 与 `task33NativeLauncherSpike` 是实验开关，不属于常规开发/发布流程。

## 6. 真机验收边界

只有在改动涉及设备行为时才需要设备验收。至少区分：

- **自动化/单元测试**：纯逻辑、Repository、协议和状态机；
- **模拟器验收**：界面布局、常规交互、权限流程和可重复场景；
- **真机验收**：真实通知来源、通知访问权限、后台存活/冻结、应用重启、提醒触发、厂商系统行为。

真机连接、安装、卸载、清理应用数据或更改系统设置前，先确认目标设备和操作范围。不要默认使用 root；不要删除用户文件或无关应用数据。记录是否因冻结白名单、锁屏状态、网络、权限或其他环境条件影响结果，但避免记录敏感内容。

## 7. 产物、缓存和数据卫生

以下内容属于本机或生成数据，不应提交：

- `local.properties`、签名材料、API Key、端点凭据；
- Android SDK/NDK、模拟器镜像、Gradle/Maven 缓存；
- `build/`、`.gradle/`、`.cxx/`、`.externalNativeBuild/`、APK/AAB、测试报告；
- 设备日志、通知/附件样本、测试截图和用户数据库。

构建产物和缓存通常位于仓库忽略目录或用户目录下。磁盘空间不足时，先检查具体占用，再使用 Android Studio/SDK Manager、Gradle 或系统提供的管理方式清理；不要执行范围不明的批量删除，也不要把用户数据误当缓存。清理缓存不会改变源码和测试结论。

## 8. Notify 身份与应用数据迁移

产品显示名称为 `Notify`，Android applicationId 为 `com.github.liuchip.notify`。Kotlin `namespace` 和源码包暂保留 `com.example.qqaihelper`，不做无必要的目录级迁移。仓库地址为 `https://github.com/LiuChip/Notify`。

旧版和新版的 applicationId 不同，因此 Android 不会自动沿用旧版应用数据。迁移时在旧版导出备份，在新版导入并检查日程、待办、草稿、画像、对话和附件。完成核对前保留旧版安装。API Key、端点密钥和第三方授权需在新版重新配置或审查。详细约束见 [Issue #35](https://github.com/LiuChip/Notify/issues/35)。

## 9. 定向测试与验收

常规开发只运行受改动影响的测试类。例如：

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

完整验收分层和 Release 门槛见 [docs/ACCEPTANCE-MATRIX.md](docs/ACCEPTANCE-MATRIX.md)。真机测试应等维护者指定设备就绪后执行，不通过自动枚举设备选择目标。未实际执行的真机项目应保持待验收状态。
