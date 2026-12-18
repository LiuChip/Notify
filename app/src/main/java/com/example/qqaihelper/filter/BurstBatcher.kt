package com.example.qqaihelper.filter

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

@OptIn(ExperimentalCoroutinesApi::class)
internal class BurstBatcher<K, T>(
    scope: CoroutineScope,
    private val emit: suspend (K, List<T>) -> Unit
) {
    private val incoming = Channel<Pair<K, T>>(CAPACITY)
    val job = scope.launch {
        val pending = mutableMapOf<K, MutableList<T>>()
        while (true) {
            val (key, value) = incoming.receive()
            suspend fun collect(key: K, value: T) {
                val entries = pending.getOrPut(key) { mutableListOf() }
                entries.add(value)
                if (entries.size == BATCH_SIZE) {
                    pending.remove(key)
                    emit(key, entries)
                }
            }
            collect(key, value)
            val deadline = System.nanoTime() + FLUSH_MS * 1_000_000
            while (true) {
                val remainingMs = (deadline - System.nanoTime()) / 1_000_000
                if (remainingMs <= 0) break
                val next = select<Pair<K, T>?> {
                    onTimeout(remainingMs) { null }
                    incoming.onReceive { it }
                } ?: break
                collect(next.first, next.second)
            }
            for ((pendingKey, entries) in pending) emit(pendingKey, entries)
            pending.clear()
        }
    }.also { it.invokeOnCompletion { incoming.cancel() } }

    suspend fun enqueue(key: K, value: T) = incoming.send(key to value)

    private companion object {
        const val BATCH_SIZE = 10
        const val CAPACITY = 320
        const val FLUSH_MS = 1_000L
    }
}
