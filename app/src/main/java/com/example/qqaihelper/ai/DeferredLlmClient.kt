package com.example.qqaihelper.ai

/**
 * 每次实际请求时才解析配置。冷启动不依赖模型设置，长期存活的通知监听和
 * 分析组件也不会在用户切换站点或移除凭据后继续复用旧客户端。
 */
class DeferredLlmClient(private val factory: () -> LlmClient) : LlmClient {
    override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
        factory().complete(system, user, timeoutMs)

    override suspend fun completeConversation(
        system: String,
        messages: List<LlmMessage>,
        timeoutMs: Long,
        onContent: (String) -> Unit,
        onThinking: () -> Unit,
    ): String = factory().completeConversation(system, messages, timeoutMs, onContent, onThinking)

    override suspend fun completeAgent(
        system: String,
        messages: List<LlmMessage>,
        tools: List<com.example.qqaihelper.agent.ToolDescription>,
        timeoutMs: Long,
        onContent: (String) -> Unit,
        onThinking: () -> Unit,
    ): LlmMessage = factory().completeAgent(system, messages, tools, timeoutMs, onContent, onThinking)
}
