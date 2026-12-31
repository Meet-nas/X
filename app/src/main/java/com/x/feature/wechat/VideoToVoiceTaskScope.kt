package com.x.feature.wechat

import com.x.ai.AiCancellation
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** 视频转语音的单任务、回调隔离与工作结束后清理。 */
internal class VideoToVoiceTaskScope(
        private val dispatch: (() -> Unit) -> Unit,
        private val cleanup: () -> Unit,
        private val worker: ExecutorService = Executors.newSingleThreadExecutor {
            Thread(it, "X-VideoToVoice").apply { isDaemon = true }
        },
        private val closedMessage: String = "视频转语音已关闭，请重新打开",
        private val cancelledMessage: String = "视频转语音已取消"
) {
    private val lock = Any()
    private var revision = 0L
    private var closed = false
    private var running = false

    inner class Ticket internal constructor(private val revision: Long) {
        fun current(): Boolean = synchronized(lock) { !closed && this.revision == this@VideoToVoiceTaskScope.revision }
        fun check() { if (!current()) throw CancellationException(cancelledMessage) }
        fun post(action: () -> Unit) {
            dispatch { synchronized(lock) { if (current()) action() } }
        }
        fun cancel() {
            synchronized(lock) {
                if (this.revision == this@VideoToVoiceTaskScope.revision) this@VideoToVoiceTaskScope.revision++
            }
        }
    }

    fun <T> submit(block: (Ticket) -> T, callback: (Result<T>) -> Unit): AiCancellation = synchronized(lock) {
        check(!closed) { closedMessage }
        check(!running) { "上一项操作尚未结束，请稍后重试" }
        val ticket = Ticket(++revision)
        running = true
        try {
            worker.execute {
                val result = runCatching { ticket.check(); block(ticket) }
                synchronized(lock) { running = false }
                ticket.post { callback(result) }
            }
        } catch (failure: Throwable) {
            running = false
            ticket.cancel()
            throw failure
        }
        AiCancellation { ticket.cancel() }
    }

    fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        revision++
        try { worker.execute { cleanup() } }
        finally { worker.shutdown() }
    }
}
