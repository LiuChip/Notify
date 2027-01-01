package com.example.qqaihelper.ai

import com.example.qqaihelper.ai.LlmException.TimeoutStage
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import okio.utf8Size
import org.json.JSONObject

/** Limits for one chat request. The caller supplies the independent first-output deadline. */
data class ChatTransportLimits(
    val connectMs: Long = 15_000,
    val idleMs: Long = 120_000,
    val totalMs: Long = 600_000,
    val requestBytes: Long = 2 * 1024 * 1024,
    val responseBytes: Long = 1024 * 1024,
    val streamBytes: Long = 8 * 1024 * 1024,
    // Allow base64 overhead on the default transport, while honoring explicit smaller limits.
    val multimodalRequestBytes: Long = if (requestBytes == 2L * 1024 * 1024) 14L * 1024 * 1024 else requestBytes,
) {
    init {
        require(connectMs in 1..Int.MAX_VALUE.toLong() && idleMs > 0 && totalMs > 0)
        require(requestBytes > 0 && multimodalRequestBytes > 0 && responseBytes in 1..streamBytes && streamBytes < Long.MAX_VALUE)
    }

    /** Interactive conversations require every turn. Other workloads may retain a contiguous
     * suffix of whole turns, without separating an assistant call from its results. */
    internal fun encode(
        payload: JSONObject, messages: List<LlmMessage>, capabilities: ProviderCapabilities = ProviderCapabilities(),
        requireFullHistory: Boolean = false,
    ): String {
        val rows = payload.getJSONArray("messages")
        val files = messages.flatMap { it.attachments }
        if (files.size > 8 || files.sumOf { it.bytes.size.toLong() } > 8L * 1024 * 1024) requestTooLarge()
        val limit = if (files.isEmpty()) requestBytes else multimodalRequestBytes
        val context = capabilities.contextTokens?.toLong()
        val output = outputBudget(capabilities, context)
        if (output != null) {
            val key = if (capabilities.dialect == ChatDialect.REASONING) "max_completion_tokens" else "max_tokens"
            payload.put(key, output)
        }
        // Include the system prompt, tool definitions, output request and JSON framing.
        val envelope = payload.toString().utf8Size()
        var remaining = limit - envelope
        var tokensLeft = (context ?: Long.MAX_VALUE) - (output ?: 0L) - envelope
        val kept = ArrayDeque<JSONObject>()
        var start = messages.size
        for (index in messages.indices.reversed()) {
            val message = messages[index]
            // One comma per additional row, including the first row after the system prompt.
            if (message.content.utf8Size() >= remaining) break
            val row = message.toChatJson(capabilities)
            val wireBytes = row.toString().utf8Size() + 1L
            remaining -= wireBytes
            if (remaining < 0) break
            if (context != null) {
                tokensLeft -= estimatedInputTokens(message, wireBytes)
                if (tokensLeft < 0) break
            }
            kept.addFirst(row)
            if (message.role == "user" || index == 0) start = index
        }
        if (requireFullHistory && start != 0) {
            throw LlmException("完整对话超出模型上下文或请求大小限制。", kind = LlmException.Kind.LIMIT, contextOverflow = true)
        }
        if (start == messages.size) {
            if (tokensLeft < 0) {
                throw LlmException("当前请求和预留输出超过模型上下文限制，请缩短输入或减少附件。", kind = LlmException.Kind.LIMIT)
            }
            requestTooLarge()
        }
        kept.takeLast(messages.size - start).forEach { rows.put(it) }
        return payload.toString().also { if (it.utf8Size() > limit) requestTooLarge() }
    }

    /** Reserve generation space without letting a large advertised maximum consume the entire context. */
    private fun outputBudget(capabilities: ProviderCapabilities, context: Long?): Long? {
        val maximum = capabilities.outputTokens?.toLong()
        if (context == null) return maximum
        return if (maximum == null) (context / 4L).coerceIn(1L, 4096L)
        else minOf(maximum, (context / 2L).coerceAtLeast(1L))
    }

    /** Conservative estimate only, never a usage report. Count one token per UTF-8 byte for
     * text, tool arguments and results. Replace base64 transport bytes with a media allowance
     * since providers decode these parts before inference. The independent byte cap still applies. */
    private fun estimatedInputTokens(message: LlmMessage, wireBytes: Long): Long {
        var tokens = wireBytes
        for (attachment in message.attachments) {
            val bytes = attachment.bytes.size.toLong()
            tokens -= 4L * ((bytes + 2L) / 3L)
            tokens += if (attachment.mimeType.startsWith("image/")) {
                2048L + (bytes + 511L) / 512L
            } else {
                bytes.coerceAtLeast(1024L)
            }
        }
        return tokens
    }

    private fun requestTooLarge(): Nothing =
        throw LlmException("模型请求超过大小限制", kind = LlmException.Kind.LIMIT)

    /** The bounded channel coalesces rapid deltas. Heartbeats never count as model progress. */
    internal suspend fun <T : Any> awaitResponse(firstMs: Long, execute: suspend (() -> Unit) -> T): T =
        withTimeoutOrNull(totalMs) {
            val progress = Channel<Unit>(Channel.CONFLATED)
            val request = async {
                try {
                    execute { progress.trySend(Unit) }
                } finally {
                    progress.close()
                }
            }
            var first = true
            while (true) {
                val signal = withTimeoutOrNull(if (first) firstMs else idleMs) { progress.receiveCatching() }
                    ?: throw if (first) timeout(TimeoutStage.FIRST_OUTPUT) else timeout(TimeoutStage.IDLE)
                if (signal.isClosed) break
                first = false
            }
            request.await()
        } ?: throw timeout(TimeoutStage.TOTAL)

    /** Bound decoded bytes even when a provider omits Content-Length or compresses a stream. */
    internal fun source(body: ResponseBody, streaming: Boolean): BufferedSource {
        val limit = if (streaming) streamBytes else responseBytes
        if (body.contentLength() > limit) tooLarge()
        return object : ForwardingSource(body.source()) {
            var remaining = limit
            override fun read(sink: Buffer, byteCount: Long): Long {
                val read = super.read(sink, minOf(byteCount, remaining + 1))
                if (read > remaining) tooLarge()
                if (read > 0) remaining -= read
                return read
            }
        }.buffer()
    }

    internal fun tooLarge(): Nothing = throw LlmException("模型响应超过大小限制", kind = LlmException.Kind.LIMIT)

    internal fun timeout(stage: TimeoutStage) = LlmException(
        when (stage) {
            TimeoutStage.CONNECTION -> "模型连接超时"
            TimeoutStage.FIRST_OUTPUT -> "等待模型首个输出超时"
            TimeoutStage.IDLE -> "模型输出中断，等待后续内容超时"
            TimeoutStage.TOTAL -> "模型请求总时间超限"
        }, kind = LlmException.Kind.TIMEOUT, timeoutStage = stage,
    )
}
