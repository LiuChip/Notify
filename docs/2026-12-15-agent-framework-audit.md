# 2026-12-15 AI 对话 Agent 框架核查

## 当前实现：AI 对话原生工具调用

`ConversationViewModel` 用 `ChatAgentLoop` 串起 `AgentTool`、`ToolCatalog.chat`、`ChatToolPolicy` 和本地执行器。没有关键词意图分流。只派发模型的结构化 `assistant.tool_calls`，普通文字、正文里的 JSON 或模型声称“已执行”都不写入。模型服务必须支持原生工具调用。

### 使用入口与权限

“工具 → AI 对话新增日程”保留原设置。其余六组能力默认关闭，在“工具 → AI 对话工具权限”分别开启。第三方工具还要由用户在安全设置开启第三方导入；工作区入口在“AI 对话 → ＋ → 对话工作区”。开启全部权限后，CHAT 目录共有 16 个工具：

| 能力 | 原生函数 | 执行规则 |
| --- | --- | --- |
| 新增 | `create_schedule` | 明确安排直接写入；冲突或不确定时转草稿。已过开始日但未结束的活动保留原来的起止日期。 |
| 查询 | `query_schedule` | 关键词和日期区间，包含历史与已完成；最多返回 20 条的 ID、标题、类型、时间和完成状态。 |
| 变更 | `update_schedule`、`delete_schedule` | 先查 ID，再显示本地预览并逐次确认。事务内重查条目和所属事件，期间被编辑则拒绝；删除是软删除，提交后同步提醒。单条全天事件同步起止日；不直接修改重复规则。 |
| 工作区 | `list_files`、`read_file`、`write_file` | 不接受手机路径。每个会话独立存放文件副本，32 个文件、16 MiB 总量、单个导入 8 MiB；文字读写最多 8 KiB。写入需确认。用户可手动导出，删除会话时回收该工作区。 |
| 工具包 | `list_tools`、`get_tool_info`、`create_tool`、`update_tool`、`import_tool`、`run_tool` | 文档转换脚本契约。新建生成 manifest + Python 的 ZIP，走既有导入校验；已授权工作区且有空间时另存 ZIP 供导出。更新须先手动停用前一版本。新建、导入、更新均只进入待审核，模型不能自批。运行与导入需要工作区权限。 |
| Python | `run_python`、`install_dependency` | 固定入口由 APK 内 CPython 执行，解释受限 Python 计算子集：赋值、循环、条件、推导式、数学函数、JSON 读取和打印。用 `input_file` 传工作区文字作为 `data`。`install_dependency` 为审核后的第三方工具执行 pip 安装，不能放开 `run_python`。内置 pypdf、openpyxl、et_xmlfile、defusedxml 仍可离线验证。 |
| 终端 | `execute_shell` | 只读命令 `ls`、`cat`、`wc`、`head`、`tail`、`date`、`echo` 和 `python3 --version`，按功能另查工作区或 Python 权限。另支持 `pip install`、`pip3 install`、`python3 -m pip install`，须同时打开终端与 Python 权限，走相同的专用安装器。固定参数启动 Android Toybox 或内置 CPython，不把模型字符串交给 shell 解析。不是完整交互式 Termux，没有 Bash、pkg、管道、重定向或 root。 |

**安全边界**：查询与读取的结果会发给当前模型。程序运行、工具包提交、文件写入及日程修改/删除需本地确认，超时 120 秒视为拒绝。受限计算不直接 `eval` / `exec` 模型源码；仅运行固定入口，限制数据、运算量、时间和输出。**经人工审核的第三方文档脚本不同**：沿用现有执行器，以应用自身权限运行，不是系统级沙箱。只批准可信源码。模型不能读取任意路径或指定解释器路径。工作区限制不是对已批准第三方脚本的操作系统隔离。

### 运行时 pip 安装

1. 手动方式：“工具 → Python 依赖管理”，输入 `humanize==4.12.3` 或 `pip install humanize==4.12.3`，点“安装”并二次确认。这里能查看额外安装的库及其版本，也可确认后清空全部额外依赖，不删除工具或内置文档库。
2. AI 方式：“工具 → AI 对话工具权限”打开“Python 计算与 pip 安装”。创建和运行工具另开“创建、导入和运行工具包”“本对话文件工作区”及安全设置中的第三方导入。示例：“用 humanize 创建一个读取 .numqa 文件中整数并添加千分位逗号的工具，生成 demo.numqa，内容 1234567。”模型可先调用 `install_dependency({"package":"humanize==4.12.3"})`，确认安装后再用 `create_tool` 提交源码，用户审核并启用后 `run_tool` 才能导入新库。安装不需要开启终端权限。拒绝后同一轮不能改走终端重试。
3. 使用 **PyPI 发行名**，不是一定与之相同的导入名。例如 `python-dateutil==2.9.0.post0` 提供 `dateutil`。每次最多 8 个空格分隔的包，可用 `==`、`!=`、`>=`、`<=`、`>`、`<`、`~=` 和逗号组合（如 `humanize>=4,<5`）。不支持 extras、任意选项、外部链接、VCS、本地文件、源码构建或需要原生扩展的包。即便提供纯 Python wheel，也可能依赖 Android 不具备的系统功能。安装成功表示已安装及核对元数据，不代表已执行第三方代码。

**执行细节**：新构建的 ARM64 payload 含上游 CPython `ensurepip` 随附的 pip 26.0.1 wheel（含许可），构建时和运行前核验 SHA-256，只有专用子进程加载它。`pip download` 仅走 PyPI 官方 HTTPS 索引与文件站，解析传递依赖；检查 wheel 内容、路径、冲突和大小，再以 `pip install --no-index --no-deps --target` 安装已解析的完整集合。保留标准 TLS 校验，不使用持久 pip 缓存，不创建命令行入口，不运行 `.pth`。每次子进程最多 90 秒、网络流量预算 32 MiB，环境限 32 个额外发行包、6000 个文件、48 MiB 展开数据，需至少 192 MiB 可用空间。

**共享与回滚**：应用私有目录保存版本和 wheel 的 SHA-256，已满足的请求不联网。新增或变更时重新下载并核对其余锁定包，冲突时可显式一起指定要变更的包。串行化安装、清空与第三方脚本运行，使用暂存目录和原子重命名；发布前复核授权，失败或取消不覆盖旧环境，进程意外退出后下次访问恢复。依赖不随会话或 ZIP 迁移。所有获准第三方工具共享这一环境，版本变化可能影响既有工具。内置文档、日程、计算器和安装器的搜索路径不包含它。**这不是 UID 隔离**，仅安装信任的包并审核脚本源码。

### 执行与验收

- 每次请求根据开关生成 schema，派发、用户确认后及启动受控子进程时重新检查。CHAT 不提供整理流程的提交和回滚接口。每次发送最多请求 5 次、执行 8 个调用；重复调用 ID 终止。只复用本轮相同的新增日程结果，写后再次读取会重新执行。
- SSE 分段与非流式调用都支持。首个输出（包括思考或调用片段）结束首输出计时。本轮按原 `tool_call_id` 回传逐项 `role: tool` 结果。每次取得回执即保存，后续回答中断仍能看到实际结果。纯新增日程保留原生批次回放；其他工具的原始参数和输出不写入工具历史，只保留状态及简短回执。用户消息、附件和最终回答本身仍保存在聊天记录中。撤回对话不等于撤销操作。
- 在 Android 35 ARM64 **隔离模拟器**上，用 ADB 点击、滑动、无障碍输入和真实模型验证：计算 `1² + … + 100²` 返回 `338350`；写入 `sample.fruit` 后终端读取两行；模型创建大写转换器，手动审核后执行得到 `APPLE`、`ORANGE`；从工作区重新导入 ZIP 进入待审核。删除对话后对应工作区消失。
- 同一轮验收还检查了“12 月 14 日本科生教评开启，12 月 31 日结束。”只产生一条持续活动。确认修改后结束日变为 12 月 30 日；拒绝删除、强制停止并重启后列表仍有一条；再次请求并确认删除后列表为空。验收还发现长脚本会挤掉审批复选框，现已修正并复核。

- pip 专项：Android 35 ARM64 模拟器上通过 ADB 与无障碍输入，真实模型提出安装 `humanize==4.12.3`，确认后创建转换器及测试文件；查看源码到底部、批准并调用，返回 `1,234,567`。拒绝另一次安装后未更改已装版本。另验证手动安装、重启持久化、取消安装保留旧包及清空依赖。用 `pip install python-dateutil==2.9.0.post0` 自动带入 `six==1.17.0`，断网后安装新包失败，原有两项保留。

### 构建含解释器的验收包

本轮使用仓库已有的 ARM64 CPython 3.14.4 QA 打包流程，不是完整 Termux 发行版。将 NDK 中 `aarch64-linux-android26-clang` 和 `llvm-readelf` 所在目录加入 PATH，提供脚本固定摘要的上游 Android ARM64 归档。旧 payload 不含 pip，需用以下第一条命令创建新的 payload 目录。**不传 `termuxPayloadDir` 的普通构建不包含 CPython**，不能用作运行时验收。

```sh
python3 tools/task33-cpython-spike/build_qa_payload.py "$CPYTHON_ARCHIVE" "$PAYLOAD"
bash tools/termux/verify_bootstrap.sh "$PAYLOAD"
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PacceptanceTarget=automation -PtermuxPayloadDir="$PAYLOAD"
bash gradlew :app:lintDebug :app:assembleRelease -PtermuxPayloadDir="$PAYLOAD"
python3 -B -m unittest discover -s app/src/test/python -p test_chat_python.py
python3 -B -m unittest discover -s app/src/test/python -p test_install_wheels.py
```

设备测试仅在专用模拟器的 `.automation` 包运行，参数 `-e packagedPython true`；另加 `-e livePip true` 且未安装动态包时，才会联网执行 `ChatRuntimeAcceptanceTest` 的真实 pip 验收；相关测试类为 `ChatRuntimeAcceptanceTest`、`PackagedPythonIntegrationTest`、`ScheduleChatUiAcceptanceTest`。测试会改动测试库，勿用于用户数据。

---

## 改造前核查（历史记录，不代表当前状态）



当前 AI 对话已经具备 Agent 风格的交互外壳和持久会话，但**尚不具备标准的模型 Tool Calling 执行链路**。更准确地说，它是支持流式输出、过程提示和历史管理的 LLM 聊天界面，不应宣传成可在对话里自主调用应用工具的 Agent。

本次仅修复了“收到日程内容时模型容易以不能操作日历为由拒绝整理”的系统提示词缺口。系统提示可以改善模型生成的整理建议，不能替代真正的工具调用，也不会让对话直接写入日程。

## 已具备能力

- `ConversationStore` 本地持久保存会话、用户/助手消息、附件内容与通用过程事件。
- `ConversationViewModel` 维护最近 24 条上下文，支持流式回答、取消生成、编辑后重新生成和撤回后续消息。
- UI 可展示思考/回答状态、已读取附件等可折叠事件，并以 Markdown 渲染助手正文。
- 对话固定系统提示词已经加入日程/待办整理职责、缺失信息标记、不得臆造，以及不得虚称日历写入等要求。

## 与 Eta Agent Runtime 的主要差距

参照 Mangi-11/Eta 的 `docs/AGENT_RUNTIME.md`（以 2026-12-15 查看时的公开版本为准）：Eta 将一轮执行建模为 provider response、assistant history、完整 tool batch、本地执行、连续 tool results 和下一轮/最终答复；工具 schema 与权限在运行时处理，新增 transcript 也会持久化。Eta README 说明聊天和系统助手入口共用 Agent Loop。


另检查了用户指定的 `sensenova-6.8-flash-lite` 官方 API 指南：该指南明确指出，完成委托式任务需要 Agent Runtime 和工具；单独直接调用 API 不会自动获得应用控制能力。指南举例展示了普通 Chat Completions 与流式文本/思考输出，但没有说明 `tools/tool_calls` 字段支持。因此，不能仅因为端点兼容 Chat Completions 就假定该模型/provider 支持原生 Tool Calling；实现前必须通过 endpoint capability test 验证，或者由本地 Agent Runtime 明确采用受限的受控工具协议。本次未使用 API Key，也未发起模型请求。

本项目代码检查结果：

1. **Provider 工具协议缺失**：`LlmMessage` 只有 `role/content`；`LlmClient.completeConversation` 只返回最终字符串；`OpenAiCompatibleClient` 请求只包含 `messages`，未发送 `tools`，SSE 解码也没有聚合 `tool_calls`。
2. **对话没有 Agent Loop**：`ConversationViewModel.generateTurn` 对一次输入只调用一次 `completeConversation`，没有解析模型工具调用、调用本地工具、回传工具结果并继续询问模型的循环。
3. **过程时间线不是实际工具轨迹**：持久化 `events` 为字符串列表，目前记录的是上下文读取、思考开始、回答开始/结束等摘要；没有可恢复的工具名、参数、调用 ID、执行结果、错误和用户审批状态。
4. **已有日程 Agent 与聊天脱节**：`agent/AgentLoop.kt`、`ToolCatalog` 和提案执行器属于日程页的专用预览流程；它们未由 AI 对话调用，而且使用应用自定义 JSON 约定，不是对话 provider 返回的标准 tool-call 对象。日程提案仍有单独预览/确认边界。
5. **没有对话侧工具权限目录**：工具管理页面的启停/删除尚未形成可按每次 run 裁剪的模型可见工具目录及执行时权限重检。

因此，本项目的 Agent 对话**目前不符合具备工具调用能力的完整 Agent Runtime 标准**。只修改系统提示词无法补齐上述差距。

## 建议的最小后续实现顺序

1. 增加协议无关的数据模型：assistant 文本/思考、带 ID 的工具调用、工具结果、失败和完成原因；保持 transcript 可持久化。
2. 为 provider 接口增加能力协商和 Tool Calling 请求/流解析适配；不支持工具调用的模型必须明确降级为普通聊天，不能伪装已执行工具。
3. 实现有界、可取消的 Agent Loop：解析完整调用批次、按允许目录分发、将每个结果以正确关联 ID 写回上下文，再继续模型回合；遇到无效调用、超限或 provider 错误时把结构化错误交回或明确结束。
4. 把应用工具以 schema 暴露给模型，但由本地执行器强制权限、参数语义、预算和资源边界；每次执行重新检查开关。修改/删除日程必须先生成预览并由用户确认，不能仅凭模型回答直接提交。
5. 将真实工具调用、文件读取和结果以结构化事件写入本地 transcript；UI 用可折叠卡片展示调用、参数摘要、执行状态与结果，敏感载荷默认脱敏。
6. 用假 provider 覆盖多工具、连续调用、失败后恢复、取消、截断参数、重复 ID、未授权工具、重启恢复，以及工具关闭后 fail-closed 等回归场景；再对用户配置的实际模型验收其协议兼容性。

本次核查未擅自把上述大范围 runtime 改造塞进一个系统提示词修复中；它是独立于当前已完成 prompt bug 修复的后续架构任务。


## 2026-12-15 follow-up: bounded schedule action in chat

The reported schedule-write failure was addressed with a deliberately narrow, local action. When chat input has a positive schedule signal (and is not an example, question, cancellation, or modification), `ConversationScheduleAssistant` invokes the currently selected LLM through `AnalysisCoordinator`, parses the existing strict `Decision` JSON contract, applies it through `DecisionApplier`, and returns a success result only when an item ID was committed. `ConversationViewModel` persists the action result in the assistant turn and process-event list; it does not make a second free-form model call for that turn, avoiding a contradictory/hallucinated completion after the write. Analysis failures and `ignore` decisions are surfaced as “not added,” not as success.

The action is intentionally fail-closed for incomplete input: a time without a date and a meeting date without a start time request clarification; past timestamps are rejected; a yearless month/day that would be moved more than 180 days into a later year asks the user for the year rather than silently rolling forward. Normal chat continues through `completeConversation`. The Schedule page's top-right “New” action now opens a blank `SCHEDULE` item editor, persists it, and returns to a list-visible item; an empty event container is no longer the create target.

Verification for this follow-up: 571 app JVM tests and 2 local-LLM JVM tests passed; `:app:lintDebug` and `:app:assembleRelease` passed. Two emulator UI acceptance tests passed using a local `MockWebServer` (one verifies the chat-to-database-to-schedule-list path; one creates a schedule from the top-right button and verifies it in the list). The signed release APK was installed over the existing app package on the connected phone; the phone was locked, so no physical-screen interaction, real-provider call, or live credential test was performed. No endpoint or user API key was added to the repository.

This improves the user-facing schedule action but does **not** change the framework audit conclusion: the provider protocol still has no `tools` schema / `tool_calls` parser, generic bounded Agent Loop, structured tool-call/result transcript, or per-tool permission recheck. The direct action supports only a narrow new-item path; chat-driven updates, deletions, multi-item batches, and arbitrary tools still require the separate Agent Runtime work described above.
