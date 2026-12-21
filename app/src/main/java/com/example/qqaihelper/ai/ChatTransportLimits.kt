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

    /** The envelope already contains the system prompt and tool schemas. Keep a contiguous
     * suffix of whole user turns so an assistant call cannot be separated from its results. */
    internal fun encode(payload: JSONObject, messages: List<LlmMessage>, capabilities: ProviderCapabilities = ProviderCapabilities()): String {
        val rows = payload.getJSONArray("messages")
        val files = messages.flatMap { it.attachments }
        if (files.size > 8 || files.sumOf { it.bytes.size.toLong() } > 8L * 1024 * 1024) requestTooLarge()
        val limit = if (files.isEmpty()) requestBytes else multimodalRequestBytes
        var remaining = limit - payload.toString().utf8Size()
        val kept = ArrayDeque<JSONObject>()
        var start = messages.size
        for (index in messages.indices.reversed()) {
            val message = messages[index]
            // One comma per additional row, including the first row after the system prompt.
            if (message.content.utf8Size() >= remaining) break
            val row = message.toChatJson(capabilities)
            remaining -= row.toString().utf8Size() + 1
            if (remaining < 0) break
            kept.addFirst(row)
            if (message.role == "user" || index == 0) start = index
        }
        if (start == messages.size) requestTooLarge()
        kept.takeLast(messages.size - start).forEach { rows.put(it) }
        return payload.toString().also { if (it.utf8Size() > limit) requestTooLarge() }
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
