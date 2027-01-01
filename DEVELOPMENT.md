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
git clone --branch dev https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

从现有开发分支继续工作时，先确认分支和工作区状态，再按 GitHub Issue 的说明切换/建立分支。不要把另一台设备的缓存目录、SDK、模拟器镜像或个人临时交接文件复制进仓库。

首次构建前安装 Git、JDK 21、Android SDK Platform API 37、NDK 27.2.12479018 和 CMake 3.22.1。可使用 Android Studio 安装组件，也可以使用已有 Android SDK。Gradle Wrapper 会按仓库配置下载 Gradle 9.6.0 和 Maven 依赖；首次构建需要网络和额外磁盘空间。

Android Gradle Plugin 通过 SDK Manager 或 Android Studio 找到 Android SDK。若本机未由 IDE 写入 SDK 路径，可在仓库根目录创建仅限本机使用的 `local.properties`（该文件已被 Git 忽略）：

```properties
sdk.dir=/path/to/Android/Sdk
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
PYTHONPATH="$PWD/app/src/main/assets/python-dependencies.zip" python3 -B -m unittest discover -s app/src/test/python
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/release/app-release-unsigned.apk
```

签名构建请将上述 Release 扫描路径替换为实际 APK 路径。遇到失败时记录完整命令和脱敏后的错误信息，请勿公开提交包含本机路径、通知、密钥或用户数据的日志。

Debug APK 通常位于 `app/build/outputs/apk/debug/app-debug.apk`。安装到个人测试设备是可选步骤，需由开发者明确选择设备并确保安装包身份符合预期。模拟器/自动化测试不能替代真机对通知权限、后台限制、系统设置跳转、重启恢复和厂商省电策略的验收；将未实际执行的步骤标为“未验收”。

## 4. 版本与 Release 签名

Notify 首个正式版本的 `versionName` 为 `1.0`，Android `versionCode` 为 `10`。后续可升级版本使用递增的整数 `versionCode`。

- 前两位表示版本系列，当前为 `1.1`。每个系列从第 1 批开始，第三位随开发批次递增。
- 同一批重复构建沿用原版本号。第 10 批为 `1.1.10`，下一批为 `1.1.11`。

在 `app/build.gradle.kts` 中用 `notifyMajor` 和 `notifyMinor` 指定系列，每批只更新一次 `notifyBatch`。Android `versionCode` 按 `notifyMajor * 100000 + notifyMinor * 1000 + notifyBatch` 计算，`1.1.10` 对应 `101010`。旧版导出工具沿用原版本号。

Release 签名不是普通 Debug 构建的前置条件。构建脚本只会在本机 `local.properties` 提供完整配置时创建 Release 签名配置；否则生成的 Release 产物不能视为可直接分发的正式签名包。当前读取的配置键为：

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

签名文件和密码只能通过安全的本机配置或受保护的 CI Secret 注入。不得把密钥、签名文件、API Key 或私有端点提交到源码、Issue、日志、测试夹具或截图中。不要复用本指南中的示例路径作为真实配置。

后续正式版更新需沿用兼容的签名身份。分发前核对应用 ID、版本和签名证书。第 8 节中的旧包导出工具单独签名。

## 5. 可选的 Termux/CPython payload

普通 `assembleDebug` 不要求 `termuxPayloadDir`。只有明确要验证/构建携带 CPython 运行时 payload 的特定变体时，才需单独准备经过验证的 payload，并按 `app/build.gradle.kts` 要求提供：

- `bootstrap-arm64-v8a.zip`
- `bootstrap-arm64-v8a.zip.sha256`
- `jniLibs/arm64-v8a/libpython3.so`

随后通过本地 Gradle 属性 `-PtermuxPayloadDir=<payload-directory>` 指定。payload 应按对应 Issue/工具说明从源码构建或安全获取；不要把运行时 payload、Docker 镜像、构建缓存或试验性目录加入普通源码提交。`task33CpythonSpike` 与 `task33NativeLauncherSpike` 是实验开关，不属于常规开发/发布流程。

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

产品显示名称为 `Notify`，Android `applicationId` 为 `com.github.liuchip.notify`。Kotlin `namespace` 和源码包暂保留 `com.example.qqaihelper`，不做无必要的目录级迁移。仓库地址为 `https://github.com/LiuChip/Notify`。

### 从旧应用迁移

旧应用 `com.example.qqaihelper` 和 Notify 的应用 ID 不同，两者可并存，Android 不会自动共享数据。详见 [Issue #35](https://github.com/LiuChip/Notify/issues/35)。

1. 在旧应用中创建备份，选择所需类别，建议加密并保存到应用私有目录之外。若没有导出入口，先阅读下一节。
2. 打开 Notify 的“设置 → 应用备份与迁移 → 预览并恢复”，选取文件，选择“合并，保留本机已有数据”。加密备份需输入密码。选择类别时，附件和工作区需与对应会话一起选中。核对预览中的新增、冲突和跳过项，再确认恢复。
3. 按实际导出范围核对日程、待办、备忘、草稿、画像、过滤规则、会话和附件，检查提醒。旧备份格式 1 不包含会话和附件。重新配置 API Key 和端点密钥，重新审核工具并授予所需权限。核验完成前保留旧应用与备份。失败时不要清除数据或卸载旧应用。

### 旧应用没有导出入口

在仓库根目录显式执行以下命令构建过渡包。

```powershell
./gradlew.bat :app:assembleRelease -PlegacyExport=true
```

此命令只生成未签名的 `app/build/legacy-export/outputs/apk/release/app-release-unsigned.apk`。它不使用 Notify 的签名配置。须用与已安装旧版证书匹配的私钥单独签名，并核对应用 ID、证书与版本码能否覆盖更新。**没有匹配的旧签名就不能覆盖安装。** 请保留原安装，使用已有备份或下方的备忘导入入口。

**覆盖安装会保留旧数据，并把旧应用的全部功能替换为仅导出模式。** 过渡包从数据库副本和设置中导出日程、待办、备忘、草稿、画像、过滤规则和可迁移的定时设置。没有日程数据库时，会尝试读取应用私有目录中的旧备忘。

过渡包默认不含会话和附件。需要时勾选“同时导出 AI 对话和附件”。工具、工作区、授权和密钥不迁移。必须输入并确认至少 8 个字符的备份密码，丢失密码后无法恢复。导出后按上面的步骤在 Notify 预览、合并并核验。

### 只导入旧备忘

在“设置 → 导入旧备忘”优先选择 `memo_list.txt`。此入口仅合并备忘，跳过旧 ZIP 中的设置。原始 ZIP 可能含有密钥，请妥善保管，勿上传或分享。

### 同一应用 ID 的调试版

若已安装的 Debug 版也使用 `com.github.liuchip.notify`，但签名证书与正式版不同，则无法直接覆盖。先将数据备份到应用目录外，验证备份可读、密码正确且包含所需内容，必要时在另一台测试设备试恢复。确认可恢复后，才卸载调试版、安装正式版并导入备份。

## 9. 定向测试与验收

常规开发只运行受改动影响的测试类。例如：

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

修改「快速上手」涉及的标签、操作或页面时，同步更新 `QuickStartSheet.kt` 和 `values*/quick_start.xml`。设置入口复用 `SettingsLink`，切换标签页的按钮从底部导航读取当前标签名。在自动化测试包上分别用 `-e guideLanguage zh` 和 `-e guideLanguage en` 运行 `QuickStartDeviceTest`，包括窄屏大字体场景，逐项核对跳转目标。

完整验收分层和 Release 门槛见 [docs/ACCEPTANCE-MATRIX.md](docs/ACCEPTANCE-MATRIX.md)。真机测试应等维护者指定设备就绪后执行，不通过自动枚举设备选择目标。未实际执行的真机项目应保持待验收状态。

### 多组模型服务回归

在独立验收包的「设置 → 模型与服务」分别添加两组返回同一模型 ID 的测试服务。可手填模型 ID，也可以检索并保存目录。服务名称仅用于展示，选择记录由服务编号、模型 ID 和配置指纹标识。原设备升级时沿用已有设置文件。应用备份不导出服务凭据。

- 在对话顶部搜索服务名并切换，发起下一轮，核对两端收包和历史。新会话继续使用默认服务。
- 绑定任务专用模型后切换默认服务，再验证原任务、跟随默认的任务和独立图片设置。更换密钥或删除被引用的服务，原选择应提示重新配置。
- 仅使用受控的本机测试服务检查 HTTP。地址限定为 localhost 或 127.0.0.1，免密必须明确勾选。切换地址或端口后重新确认。日志仅记录请求路径、模型 ID 和是否携带鉴权头。
- 重点测试为 ModelServicesTest、ModelServiceFormTest、ModelServicesActivityTest 和 ConversationModelsTest。

### 对话中联合修改事项和提醒

`query_schedule` 可用关键词、起止日定位事项。单独传 `group_keyword` 可查询同名事件的编号，再用 `list_reminders` 核实提醒编号。修改前应消除歧义。以下调用将会议改到当天 16:00，并把指定提醒改到 15:50。

```json
{
  "item_id": 42,
  "start_time": "16:00",
  "reminders": [
    { "action": "update", "reminder_id": 17, "minutes_before": 10 }
  ]
}
```

- `update_schedule` 只接收要改的字段。正文和标签用空字符串清空，移出分组用 `remove_from_event`，清空待办截止时间用 `clear_due`。未完成且无截止时间的待办仍需至少一条独立提醒。
- 数组中 `create` 新增一条，`update` 和 `cancel` 指定现有编号。同一编号只能操作一次。`minutes_before` 按修改后的事项时间计算并保存为固定提醒。绝对时间用带时区偏移的 `trigger_at`。单条替换仍兼容 `reminder_id` 与 `reminder_at`，不能和数组混用。
- 循环事项和循环提醒分别指定 `scope`。只改本次用 `this`，本次及后续用 `future`，清除循环规则用 `recurrence: "NONE"`。无法安全拆分时应显示原因并保留原记录。
- 只改提醒时使用提醒权限。联合修改需同时具备事项编辑和提醒权限。确认后在同一事务内复验、写入和登记调度任务。`sync_pending` 表示写入已经提交，请到日程页核对或重试系统调度，不要再次提交原请求。
- 用 `ScheduleUpdateToolTest`、`ScheduleItemPatchTest` 和 `ReminderLifecycleTest` 验证边界。在独立 automation 安装上运行 `ScheduleUpdateDeviceTest` 与 `SchedulePatchConversationDeviceTest`，核对通知、批准前后数据库状态及模型实际收到的回执。

### 整理日程的选择与冲突

- 从日程更多菜单或对话的加号打开整理。收起后可切换页面与会话，点顶部的整理提示回到同一个任务。停止生成和放弃建议会撤销暂存。进程终止后丢弃未确认的暂存，重新打开不会自动应用。
- `ScheduleRevision` 在运行库中跟踪有效变更。只写时间戳、暂存和失败回滚不会引起重试。旧备份继续使用原有数据格式，导出快照不带运行期触发器。整理生成时遇到变更会清理原暂存、重读事项并附加「日程已经更新」，连续变化最多重新生成三次。
- 进入预览后只在本地复核。选择以原始操作序号为准，关联的新分组由所选事项带入。确认时在写事务内复核并重新编号，只对实际写入的内容创建撤销记录。若冲突，取消勾选标记的行后可继续。Kotlin 和 Python 需要同步验证。
- JVM 覆盖 `AgentLoopTest`、`ScheduleRevisionTest`、`SqliteBackupCompatibilityTest` 和 `OrganizerSelectionTest`。独立 automation 安装覆盖 `OrganizeConcurrencyTest`、`OrganizeReviewDeviceTest`、`OrganizerGroupingGuardTest`、`ChangeTransactionStoreTest` 和 `OrganizeProductionIntegrationTest`。可选 Python 运行时缺失时，记录假设不满足的项目，另跑 Kotlin 的延迟响应取消用例。
