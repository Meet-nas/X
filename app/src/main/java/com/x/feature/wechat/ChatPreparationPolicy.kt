package com.x.feature.wechat

/** 转圈准备的等待展示门槛与总期限。 */
internal class ChatPreparationPolicy(
        private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
        private val waitDelayMillis: Long = WAIT_DELAY_MS,
        private val timeoutMillis: Long = 120_000L
) {
    private val started = clock()
    private var ready = false
    private var finished = false
    private var shown = false

    init {
        require(waitDelayMillis >= 0L && timeoutMillis > waitDelayMillis)
    }

    @Synchronized fun shouldShow(): Boolean {
        if (ready || finished || shown || elapsed() < waitDelayMillis || timedOut()) return false
        shown = true
        return true
    }

    @Synchronized fun prepared() { ready = true }
    @Synchronized fun finish() { finished = true }
    @Synchronized fun timedOut(): Boolean = !finished && elapsed() >= timeoutMillis
    private fun elapsed(): Long = (clock() - started).coerceAtLeast(0L)

    companion object {
        const val WAIT_DELAY_MS = 450L
    }
}
