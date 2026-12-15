# 2026-12-15 AI 对话 Agent 框架核查

## 当前实现：原生工具调用已接入（下文保留改造前核查）

AI 对话现在经过 `ChatAgentLoop`，复用 `AgentTool`、`ToolCatalog` 和权限检查。已删除 `ConversationScheduleAssistant` 和对话专用的关键词分流。普通回复、JSON 正文或模型声称“已尝试”均不会触发执行。

1. 启用“工具 → AI 对话新增日程”时，发送 `tools` 和 `tool_choice: auto`。模型决定是否返回 `assistant.tool_calls`。SSE 按调用索引聚合；非流式响应同样支持仅调用无正文。首个调用片段也停止首输出计时。
2. `CHAT` 目录只注册 `create_schedule`。每次派发复核权限、严格校验参数；不开放日程整理事务、更新、删除、任意脚本或第三方工具。每次发送最多请求模型 5 次、执行 8 个调用；重复 ID 终止，等价参数复用结果。
3. `DecisionApplier` 在数据库事务内复查有效项并去重，按时间和置信度写入或转草稿。全天区间保存本地首日零点至末日最后一毫秒，截止前持续可见；列表展示日期范围，日期搜索按相交区间匹配。日程页原有撤销可用。
4. 回传完整 assistant 调用和逐项 `role: tool` 结果，关联原 `tool_call_id`，再请求最终回答。聊天库 v2 保留旧消息，新增按助手消息保存的调用批次。后续回答中断时显示实际回执；撤回聊天不等于撤销日程。
5. 在 Android 35 隔离模拟器上用真实模型复核：教评通知产生一次调用，下一请求的结果 ID 匹配且状态为 `created`，列表仅一条 12 月 14 日至 31 日的活动。随后新增次日 17:00 项目会；仅要求翻译的会议例句没有调用。强制停止并重启后共两条。

限制：需要模型服务支持原生工具调用。禁用工具时可普通聊天；若服务不支持或返回纯文本，没有本地意图识别兜底。日期理解仍由模型负责。本轮没有把日程页的预览/确认流程改为直接执行。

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
