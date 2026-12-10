# messageAIHelper 本地交接 — 2026-12-10

这是一份停工交接，不是发布或验收报告。旧会话将删除；不依赖会话历史恢复。交接进度已保存为本地 Git 检查点，未推送。旧目标在第 241/256 轮暂停（未完成）；45 分钟心跳保持暂停。

## 从哪里恢复

- 主开发工作树：`/Users/liuchip/Workspace/messageAIHelper/.agents/worktrees/ai-schedule-rework`，从本地 `ai-schedule-rework` 分支顶端接续，不要误用外层 `master`，也不要从远端重建本地进度。交接前基线为 `2094690449d148bc08bdb42f10a5fe089801e49b`；本地缓存 `origin/ai-schedule-rework` 为 `d78fc455bcaf45e8aae82ab3584435e4ec96c23f`（不是在线查询）。
- 以下未合入主线的检查点也保存在本地：`batch3-context-budget-tests`（源码与测试 `0e4cfec`，试验材料 `09daf32`）、`batch3-organizer-process-death`（`26e9692`）、`batch6-controls-fix`（源码与测试 `e54a3c2`，试验材料 `a9fae6a`）。先比较与主线差异再决定是否移植，不直接合并实验快照。Git 检查点不包含本地 SDK、Gradle 缓存或构建产物，也未清除它们。
- 规范：[DESIGN.md](</Users/liuchip/.hermes/projects/messageaihelper/DESIGN.md>)；[47 项实施与验收计划](<superpowers/plans/2026-11-29-ai-schedule-rework.md>)、[设计补充](<superpowers/plans/2026-11-29-ai-schedule-rework-design-notes.md>)。任务是否可交付以相应证据和验收条件为准，不按勾选数量算百分比。

## 工具、构建和本机材料位置

- Java 17：`/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home`（可用 `/usr/libexec/java_home -v 17` 重新解析）。
- Android SDK/ADB：主工作树 `.tooling/android-sdk/`；ADB 为 `.tooling/android-sdk/platform-tools/adb`，NDK 为 `.tooling/android-sdk/ndk/28.2.13676358`，Build Tools 当前有 36.0.0 与 37.0.0。SDK 本体未提交。
- Gradle 构建入口：仓库根目录 `gradlew`；默认本地命令见下方恢复步骤。最近保留的 APK 输出在 `app/build/outputs/apk/debug/app-debug.apk` 和 `app/build/outputs/apk/androidTest/debug/`，均为可重建产物，未提交。
- Termux 构建/校验脚本：`tools/termux/build_bootstrap.sh`、`tools/termux/repack_experimental.sh`、`tools/termux/verify_bootstrap.sh`、`tools/termux/test_packaging.py`；说明在 `tools/termux/BUILD.md`。实验缓存和日志集中在 `.tooling/termux-*`，包括 `.tooling/repack-inputs.JG3hbU/reconstructed/payload`、`.tooling/apk-runtime-audit.eCBFgbnl`；未提交，可能因清理而消失，提交的可复核说明和哈希在 Batch 5 evidence 中。
- 设计源仍是 `/Users/liuchip/.hermes/projects/messageaihelper/DESIGN.md`，不是仓库内副本；仓库计划和证据位于 `docs/superpowers/plans/2026-11-29-ai-schedule-rework.md` 与 `docs/superpowers/plans/evidence/`。原设计源未改写。
- 其它工作树已复核为无项目改动；`native-alignment-check` 等树只剩本机缓存目录（如 `.gradle-task26`、`localllm`），不要当作源码进度。未合入实验分支的源码检查点见上文。

## 保存完整性复核（2026-12-10）

- `ai-schedule-rework`、`batch3-context-budget-tests`、`batch3-organizer-process-death`、`batch6-controls-fix` 均无未提交改动；主分支检查点 `0959283`，三个 topic 分支分别为 `09daf32`、`26e9692`、`a9fae6a`。主分支相对本地缓存 `origin/ai-schedule-rework` 为 ahead 319；本次没有 fetch、push 或改写远端。
- 已提交内容包含当前 `app/src`、Batch 4/5 证据、Termux 说明/许可证材料和本交接文档；构建缓存、SDK、APK 和 `.tooling` 日志没有伪装成源码提交。`tools/termux/.gitignore` 忽略 `__pycache__/` 与 `*.py[cod]`。
- 这是本地保存点，不是批次验收。Batch 0–2 的历史验收/推送不变；Batch 3–7 仍按批次表记录为未完全验收。继续时先读本文件、计划、证据和 `git worktree list`，再按实际缺口验证。

## 批次状态

| 批次 | 已有进度与证据 | 尚未完成 |
|---|---|---|
| 0 | 历史已验收并推到 fork；[交付记录](<superpowers/plans/evidence/batch-0/delivery.md>) | 不重做已记录验收。 |
| 1 | 历史已验收并推送；[交付记录](<superpowers/plans/evidence/batch-1/delivery.md>)、[审查修复](<superpowers/plans/evidence/batch-1/review-fixes.md>)；历史 131 JVM / 96 模拟器用例。 | 按交付记录追踪通知、权限等硬件后续，不将模拟器当实机。 |
| 2 | 历史已验收并推送；[交付记录](<superpowers/plans/evidence/batch-2/delivery.md>)；历史 165 JVM / 117 模拟器用例。 | 按记录跟进 SAF 等硬件补验。 |
| 3 | 整理器、确认/取消/回滚等已有实现和模拟器证据；历史 33 个整理相关模拟器用例，实验性 ARM64 集成还验证过 40 条打包 Python 路径（模型为脚本替身）。见[检查点](<superpowers/plans/evidence/batch-3/organizer-checkpoint.md>)和[复核缺口](<superpowers/plans/evidence/batch-3/latest-review-gaps.md>)。 | 用最终可复现运行时重跑，核对进程死亡和端到端门槛，完成独立规格及质量复核；未验收。 |
| 4 | 通知串行化、过滤和画像有局部验证；Draft B 以 pending 打开预填编辑器，保存时原子写条目及事件并标已应用，取消或校验失败不写。见[回归](<superpowers/plans/evidence/batch-4/regression.md>)和[设备复核](<superpowers/plans/evidence/batch-4/device-acceptance-review.md>)。 | 在当前集成树复查独立审查、通知/权限撤销、规则过滤和设备门槛；未验收。 |
| 5 | 实验 Termux Python 3.14.10-2 ARM64 及 `.deb` 已构建；历史打包运行时 272 模拟器用例通过（含上面的 40 条）。DOCX 预览、内置样本和健康检查已有局部验证。见[交付证据](<superpowers/plans/evidence/batch-5/delivery.md>)、[审计缺口](<superpowers/plans/evidence/batch-5/audit-gaps.md>)、[构建说明](<../tools/termux/BUILD.md>)。 | 正式可复现 bootstrap、离线 11 库、最终包/许可证/资源隐私审计、完整 connected suite、实机 SAF DOCX→预览→分析/取消、故障→stale→重启用、双审；未验收。 |
| 6 | Task40 第三方默认关闭、首次明确同意、私有临时目录文件/HTTPS ZIP 导入，限大小且不跟随重定向，只保存 pending 不执行。本地 JVM/lint/assemble 通过。Task41 失败记账及 v4→v5、手动修复/旧新源码审阅、重学 Agent 提案已部分实现；最新源码对照后 JVM/lint/assemble 通过。 | Task40 实机和独立复核无最终结论；Task41 生产 runner 接线、重新学习 UI、删除 UI（逻辑移除还是物理擦除尚未定）、端到端和双审；Task42 未完成，批次未验收。 |
| 7 | 图片目的地确认、识别后的文本编辑/确认已有局部验证，见[图片验收记录](<superpowers/plans/evidence/batch-7/image-input-acceptance.md>)。PDF 分块每块新取完整有效日程/画像；所有块成功才原子应用，失败不提前写。 | 真机相机/相册和真实服务、视觉用户工具、录音/本地 Whisper、Excel、云端/本地提供方迁移、全路最终验收及 README/构建/测试/发布文档；未验收。 |

## 恢复顺序和验证边界

1. `git status --short --branch`、`git diff --check`、`git diff --cached --name-only`、`git worktree list`。根据计划和下列证据为当前工作切出明确范围，保存未跟踪文件，不把现有脏树当作一批已经验收的提交。若新会话获得发布授权，按独立验证后的范围制作安全的交付分支，逐批推送并用 `git ls-remote` 核对；不要顺带发布本地领先的所有提交。
2. Java 17（macOS：`export JAVA_HOME="$(/usr/libexec/java_home -v 17)"`）。本地回归用 `bash gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain`；`assembleDebugAndroidTest` 仅编译测试 APK，不等于 `connectedDebugAndroidTest`。健康检查/调度历史定向用例 4/2 通过，不是完整设备验收。最后核对时无设备；不要把 fake provider 或历史结果充作当前实机证据。
3. 先复核批 3/4 的可离线项目，再完成批 5 正式 payload 并解除运行时依赖。实验 APK 证据 SHA-256：`37df2ee1e06f8aa388929b97e10f9b4396a1621841857c7a9a1543e341834382`；精确 APK 解包 `verify_bootstrap.sh` 和 16 KiB 对齐检查通过，29 个原生库核对到 Gradle strip 输出，9 个被 strip 改动。历史缓存路径 `.tooling/repack-inputs.JG3hbU/reconstructed/payload`，是否仍存在先检查；保留有证据价值的缓存，默认 APK 和实验 APK 不混用。
4. 健康状态：三个有效执行失败→stale，成功输出哈希不符→立即 stale，匹配→清零；缺失或非法证据→UNKNOWN、不写计数。保留 script/sample、拒绝符号链接。第三方 pending 不得执行；手动修复或重学仅生成替换候选，审阅旧新版本后才能显式批准。日期缺失用当前时间 +180 天，标 `due_inferred`、保留 `due_raw`。最终分析不得省略完整有效日程和已确认画像；图片的识别步骤不发送两者。
5. 补齐任务 41–47 实现和验证，设备/服务待落实时标未测；独立审查先前多次未返回结论，不可报通过。最后才更新用户、构建、测试和发布文档。下一会话可使用 `executing-plans`、`test-driven-development`、`requesting-code-review`、`verification-before-completion`。

此次不因清理而删除源码、工作树、构建链或唯一验证材料。仅确认没有运行中的本会话 Bash 作业，未启动新构建/设备。
