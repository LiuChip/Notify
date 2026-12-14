# Android 真机验收记录（2026-12-14）

第一轮截至 `04c7d2f`，隔离 APK 在 Android 17（API 37、arm64-v8a）上通过全部 284 项自动化测试。正式发布和真实服务验收仍有缺口，见文末。

## 第一轮结果核对

| 范围 | 结果 | 计数口径 |
| --- | --- | --- |
| Android 非界面组 | 258 通过，123.427 秒 | 同一次后台运行，白名单开启后每 5 秒采样，未观察到主进程冻结 |
| Android 界面组 | 26 通过 | 分别打开 AUTOTEST 后单项运行，每项都收到正常结束和成功状态 |
| JVM | 515 通过，82 套，0 失败、错误或跳过 | `app/build/test-results/testDebugUnitTest/TEST*.xml` |
| Python | 145 通过，另有 132 个通过的子测试 | 含应用 Python、打包工具和 OCR 清理检查 |
| 默认构建 | lint、Debug、未签名 Release、AndroidTest APK 均成功 | 默认应用仍为 `com.example.qqaihelper`，桌面名 `messageAIHelper` |

用 `-e log true` 枚举最终 APK 中的测试方法，按 `类名#方法名` 对照实际运行结果。两个分组没有交集，合计与清单完全一致。只计 `INSTRUMENTATION_STATUS_CODE: 0` 且运行以 `INSTRUMENTATION_CODE: -1` 正常结束的测试。枚举、旧 APK、失败后重试、被主动停止的轮次均不额外计数。早期界面连续启动曾在第 8 项等待，主动终止产生的 `Process crashed` 没有计作自发崩溃。未确定连续启动等待的具体原因。

## 第一轮已验证的行为

- 手工 QA 和自动化分包。更新手工包后首页连续 40 秒保持前台。另一次显式冷启动耗时 855 毫秒，10、20、30 秒采样均为同一进程、首页位于前台。历史原包有一条 2026-11-27 退出记录为异常崩溃，缺少堆栈，原因仍未确定。原包未更新、清理或卸载。
- 日程与通知使用测试数据。`OrganizeProductionIntegrationTest` 验证了 40 条有效日程、预览、取消、提交和撤销，以及独立进程死亡后的草案回滚与已提交事务恢复。`NotificationBurstDeviceTest` 通过两个来源的 60 条输入验证了 6 批过滤和 SQLite 统计。模型回复由测试提供。`SqliteBackupTest` 覆盖本地备份往返、旧版本、异常和重复还原，提醒测试包含真实闹钟设置与撤销。
- `ToolImportDeviceTest` 验证了开关关闭时文件和 URL 按钮禁用、风险提示取消与确认、关闭时拒绝三个导入入口、应用自有 `content://` ZIP 导入后处于待审状态，以及路径穿越样本被拒。`PackagedToolDeviceTest` 使用固定模型回复和真实 CPython 运行 `.course` 样本，检查审批、禁用、连续三次失败、手动修复、再审批及原脚本内容和修改时间。修改内置 DOCX 样本后体检报告失效，恢复并重新启用后通过。
- `OfflineSpeechDeviceTest` 用上游 JFK WAV 和转码的 44.1 kHz 双声道 M4A 运行 MediaCodec 和 Whisper base。取消较长识别任务后，后续转写能识别参考词。未精确测量原生推理响应取消的耗时。音频授权弹窗验证了目标域名和确认回调。图片拒绝后的迟到确认没有读文件或发起请求。`ImageSnapshotDeviceTest` 用生成的 JPEG 和 FileProvider 验证快照、取消、损坏输入、8 MiB 上限及文件清理。
- `PackagedPythonIntegrationTest` 9 项通过，覆盖 SQLite、SSL、zlib、事务、DOCX、PDF 和 XLSX。运行时从 APK 原生库目录启动。生成的 60 页 PDF 触发多个分块，每页 28 行全部按页核对，预览工作目录关闭后为空。界面组覆盖编辑、取消、确认和分块提交。依赖包中的 `et_xmlfile-2.0.0.dist-info/LICENCE.python` 曾导致实际 ZIP 安装回归失败，修复仅允许对应元数据位置，普通模块目录的同名文件仍会被拒。

## 复现条件

1. 按 [QA 载荷说明](../../../../../tools/task33-cpython-spike/README.md#isolated-device-qa-payload-2026-12-14) 构建。使用固定摘要的 CPython 3.14.4 Android ARM64 包，重建产物与实测载荷的标准库 ZIP 及原生文件逐字节一致，`verify_bootstrap.sh` 通过。使用 NDK 27.2.12479018 构建 QA 启动器。手机自带的 Python 模块未参与测试。
2. 先核对 APK 包名和测试目标。手工交互使用 `.acceptance`（messageAIHelper QA），自动化只使用 `.automation`（messageAIHelper AUTOTEST）和 `.automation.test`。自动化会重建测试数据库，不能指向真实用户数据。该设备默认 ADB 身份为 UID 0，本轮通过 `/system/bin/su 2000` 降至普通 shell，使用 `pm install -r -t -S` 流式更新隔离包。没有调整全局调试模式或自动授予通知权限。
3. 在自动化包的私有 `files/qa-fixtures` 准备 `jfk.wav`、`jfk.m4a` 和 `ggml-base.bin`。模型 SHA-256 为 `60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe`。在普通 shell 运行 `am instrument -w -r -e packagedPython true -e offlineSpeech true`，添加下述过滤参数，最后接 `com.example.qqaihelper.automation.test/androidx.test.runner.AndroidJUnitRunner`。
4. 后台用 `-e notClass` 排除下列类或方法，逗号连接，每项加前缀 `com.example.qqaihelper.`。界面组逐项用 `-e class` 指定完整类名和方法，每次先启动 `com.example.qqaihelper.automation/com.example.qqaihelper.HomeActivity`。没有后台白名单时，可对非界面测试选用 `-e listener com.example.qqaihelper.ForegroundTestListener` 显示 Debug 进度页。第一轮未使用该监听器。

```text
agent.OrganizeProductionIntegrationTest#activityRecreationKeepsPendingReviewUntilExplicitConfirmation
ai.TextInputIntegrationTest
input.UploadConsentDeviceTest#audioDialogShowsDestinationAndOnlyPositiveButtonStartsUpload
tools.DocxPreviewDialogTest
tools.PdfPreviewDialogTest
tools.ToolImportDeviceTest#disabledImportButtonsRemainUnavailableAfterCatalogLoads
tools.ToolImportDeviceTest#warningRequiresExplicitAcknowledgement
ui.ProfileSettingsIntegrationTest
ui.CaptureRulesSettingsIntegrationTest
```

## 第二轮扩展验收

隔离 APK 枚举得到 291 项。新增的 7 项包括 2 项备份与提醒、1 项 HTTP 连接中断、1 项模糊时间证据和 3 项本地模型测试。第一轮 284 项的通过数不计入第二轮。

- `BackupAndBootDeviceTest` 在私有 FileProvider URI 通过生产导出、导入入口连续还原两次，验证原提醒恢复和新增提醒移除。直接调用 `BootReceiver`，验证只重建未完成任务的提醒。没有重启整机或调用系统文件选择器。
- `TextInputIntegrationTest` 通过本机回环连接中断 HTTP 响应，检查原文可编辑、允许重试、没有日程或草稿写入。没有切换手机网络。
- `LocalModelDeviceTest` 仅在 `.automation` 包且显式传入 `-e localModel true` 时运行。使用 `models.json` 中 `qwen2.5-1.5b-mnn` 对应的 `files/qa-fixtures/qa-qwen15.zip`，SHA-256 为 `0a1d3074acf5b6437d046b5f03cd57aeac6cad4cb16f09a0068a57ab62a2960a`。运行前确认不存在同名已安装插件。每组校验和解压一次，每项分别清理推理实例、恢复偏好并重置隔离数据库。新生成的源码只供审阅，不自动批准或执行。重学的前序脚本是固定的 `print('fixture')`。
- 首次非界面运行在第 114 项被手动中止。此前 105 项返回成功、8 项失败。前台复测仍有 6 项 Python 整理失败，另有 1 项本地分析超时、1 项重学输出格式不合规。用户同时在批量安装其他应用，具体影响未单独测量。没有降低解析或审批要求，也没有延长模型总调用时限。

### 第二轮实测与恢复工作记录

按每个方法最近一次正常结束的正式测试结果统计，累计 289/291 通过。常规后台 217/217、Python 与整理 43/43、界面 27/27、离线音频 1/1、本地模型 1/3。结果来自多次构建和分组复测。生成和重学 `.course` 的正式复测仍有格式错误。

诊断运行中，插件路径含系统别名，原绝对路径检查跳过了推理配置。改用规范化插件目录作比较，临时配置采用 greedy 并关闭重复对话模板，3 个真实本地模型方法在 42.095 秒内通过。已移除诊断代码，进一步限制为仅匹配固定版本和出厂配置 SHA-256。回归测试先复现修改线程数仍被覆盖，再验证自定义配置、版本、原文件和异常清理。

暂停时已卸载四个隔离包。恢复后普通 shell 两次安装自动化包均返回 `INSTALL_FAILED_USER_RESTRICTED: Invalid apk`，两个 APK 的 v2 签名验证通过。复查只剩原应用。新版本仍需安装、重建私有测试素材、重复模型测试及在同版 APK 上完成全部 291 项。

### API 35 ARM64 只读模拟器补测（2026-12-14）

手机解锁后，流式和文件方式普通安装均仍返回 `INSTALL_FAILED_USER_RESTRICTED: Invalid apk`。手机端接收的两包 SHA-256 均与主机一致。未更改手机安装策略。相同安装包在 API 35 模拟器安装成功，自动化应用 SHA-256 为 `6287593cbb98c229004fb5e013a13230635ca5ef081b3ef5da214901f53487c7`，测试包为 `e6643f1b53798e1fc133e3f5250c288f2c55622b39464fa91dc5d2037dceae54`。

同版 APK 枚举 291 项，按方法核对 276 项通过。常规 217、Python 43、离线音频 1、本地模型 3 项全部通过，其中真实模型组耗时 386.272 秒（含校验和解压）。界面 12 项通过，剩余 15 项中，整理页重建等待超时后由脚本停止，日程撤销后 10 秒内列表未移除条目（数据库已标删除，闹钟已撤销），另有 13 项未获完整结果。因 Mac 可用空间下降关闭只读模拟器，不保存快照。此轮不合并至 API 37 真机统计。

## 第二轮主机复验

应用 JVM 83 套 523 项及本地模型模块 1 套 2 项通过，失败、错误、跳过均为 0。`HomeNavigationTest` 新增 5 个 Robolectric API 26 用例，覆盖启动、五栏、切换、重建与主题。Python 145 项和 132 个子测试通过。lint、Debug、未签名 Release、AndroidTest APK 构建成功。主机使用 JDK 17 和本地依赖缓存运行以下命令。

```sh
bash gradlew --offline :localllm:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest
pytest -q app/src/test/python tools/termux/test_packaging.py tools/test_check_no_bundled_ocr.py
git diff --check
```

普通 APK 的 `zipalign -c -P 16 4` 和 OCR 扫描通过。两包各核对了 8 项许可证与依赖资源、4 个 ARM64 库的 ELF LOAD 对齐，均达到 16 KiB。两包默认均未带 Python 解释器或 bootstrap。以下摘要仅用于定位这次本机构建。

| 产物 | SHA-256 |
| --- | --- |
| Debug | `f1d4aae7afe76ff747da3fdddf787f1dde7d6bbede5872b7f6174ad8b72c5d3c` |
| 未签名 Release | `5a332a7eaede4d5fca9001c9e106429d357197c0e2d0c72df60b5367c6994fc8` |

## 尚未完成的验收

1. 原应用异常需原包复现时间和对应堆栈。API 26 还需要兼容的 ARM64 目标，当前实测设备为 API 37。
2. 整机重启后检查提醒恢复，使用系统文件选择器导出和还原测试备份。
3. 在允许通知监听和提醒展示的测试环境中验证真实系统投递。
4. 使用实际配置的本地与云端模型，对照“近期交周报”的 180 天推断和 `due_raw`，验证断网时云端失败保留原文和本地可用性。
5. 真实模型生成、重新学习和审核 `.course`，通过系统文件选择器与受控 HTTPS 站点导入。
6. 中文录音、实际麦克风授权和云端语音转写。
7. 实际相机、相册、旋转返回和多模态服务，检查用户授权与请求内容。
8. [正式 Termux 构建](../../../../../tools/termux/BUILD.md) 的工具链兼容性和完整来源、许可清单仍需确认。仓库要求 NDK r28c，已有 Python 3.14 实验配方使用 r29/r30。正式载荷仍需独立构建与设备复验。

### 2026-12-14 断线恢复与定向复测补充

- USB 线重新连接后，序列号 `5fd74693` 恢复在线；`adb shell /system/bin/su 2000 id` 确认测试命令仍以普通 shell（UID 2000）执行，未使用 root。由于真机安装策略仍返回 `INSTALL_FAILED_USER_RESTRICTED: Invalid apk`，没有覆盖原应用，也没有改动系统安装设置。
- 使用保持唤醒、关闭锁屏干扰的 API 35 ARM64 只读模拟器定向复测界面组。撤销测试稳定复现“数据库已软删除、闹钟已撤销，但列表保留空事件容器”的 UI 问题；已在 `ScheduleViewModel` 中过滤无有效条目的事件容器，并以 `ScheduleViewModelTest.emptyEventContainersAreNotRendered` 回归覆盖。该单测及完整 JVM（app 与 localllm）均通过。
- 同轮其余受焦点影响的界面项在保持唤醒后通过；整理页测试仍受 Android 权限控制器抢焦点影响，出现模型请求已完成但确认窗口未获焦点的失败，尚不能作为稳定产品失败或通过。模拟器已关闭，未保存快照。
- 本轮 Python 全量门禁为 147 项、140 个子测试通过。工作树无未提交改动；本轮新增三个本地提交，分别记录正式 bootstrap 清单逐文件校验、空事件容器修复和本次验收补充。主机可用空间约 13 GiB；`.tooling` 约 17 GiB，暂不删除其中 SDK、缓存或测试素材。

### 2026-12-14 root 安装后的同版真机完整验收

经用户确认后，使用 root ADB 安装当前项目的隔离自动化包；测试执行仍降权为普通 shell UID 2000。安装前用 `aapt2 dump badging` 强制核对包名，实际目标为 `com.example.qqaihelper.automation` 和 `com.example.qqaihelper.automation.test`，没有再使用默认包名安装命令。

本轮使用同一版修复后 APK，包摘要如下：

| 产物 | 包名 | SHA-256 |
| --- | --- | --- |
| Debug automation | `com.example.qqaihelper.automation` | `1b581fc41f5bc146a330d314665214365d9a47c7fcb6290aaf0bf05460e93ab2` |
| Debug AndroidTest | `com.example.qqaihelper.automation.test` | `ce32cb9fe84c402832030d7beb2f17ef63f7f23f7b87aa5e1b2da4cded863b` |

测试素材写入自动化包私有 `files/qa-fixtures`，没有写入公共存储。四个素材均按固定 SHA-256 校验：QA Qwen ZIP `0a1d3074acf5b6437d046b5f03cd57aeac6cad4cb16f09a0068a57ab62a2960a`、Whisper base `60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe`、JFK M4A `b9d3c13c549310d86afddcec59310e227bcf9de460d3d473e8c3350761c6f054`、JFK WAV `59dfb9a4acb36fe2a2affc14bacbee2920ff435cb13cc314a08c13f66ba7860e`。

同一版 APK 的真机分组结果：

| 组别 | 通过 |
| --- | ---: |
| 常规后台组 | 217/217 |
| Python、文档、工具组 | 43/43 |
| 离线音频 | 1/1 |
| 本地模型 | 3/3 |
| 界面逐项组 | 27/27 |
| **合计** | **291/291** |

对分组日志进行唯一测试名交叉审计：291 个唯一测试，0 个重复，0 个失败；所有分组均以 `INSTRUMENTATION_CODE: -1` 正常结束。常规组中曾观察到 NoActive/后台冻结暂停，恢复后仍完整通过，未将暂停误记为产品失败。此前日程撤销后的空事件容器修复已包含在该版 APK 中，真机复测通过。

### 原包当前构建冷启动补充

在完整隔离验收后，以普通 shell 冷启动 `com.example.qqaihelper/.HomeActivity`，系统返回 `Status: ok`、`LaunchState: COLD`、`TotalTime: 843 ms`；3 秒后焦点仍在 `HomeActivity`，最近 2500 条 logcat 未发现该包的 `FATAL EXCEPTION` 或 `Process: com.example.qqaihelper` 崩溃记录。该次只验证启动，不清理或修改原包数据。
