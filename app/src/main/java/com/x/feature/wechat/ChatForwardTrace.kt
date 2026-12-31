package com.x.feature.wechat

import android.util.Log
import com.x.core.XLog
import java.util.UUID

/** 匿名转圈任务的阶段与枚举诊断；正常轨迹记信息级，媒体异常与失败终态记警告级。 */
internal class ChatForwardTrace(
        val entry: Entry,
        private val sink: (Int, String) -> Unit = { priority, line ->
            if (priority >= Log.WARN) XLog.w(TAG, line) else XLog.i(TAG, line)
        },
        private val clock: () -> Long = System::nanoTime
) {
    enum class Entry { SINGLE, MULTI, VIDEO_TO_VOICE }
    enum class Stage {
        SELECT, READ, COMBINE, IMAGE, VIDEO, VIDEO_RECORD, VIDEO_PATH, VIDEO_FORMAT, VIDEO_RECHECK,
        COPY, COVER, HANDOFF, COMPLETE
    }
    enum class Reason {
        BEGIN, OK, BUSY, ORDER_UNAVAILABLE, ORDER_UNRELIABLE, SELECTION_CHANGED, SELECTION_CONTEXT,
        MESSAGE_READ, IDENTITY, DUPLICATE, COMBINATION, UNSUPPORTED, EMPTY_TEXT, MEDIA, TIMEOUT,
        CANCELED, CONTEXT_CHANGED, UI_GONE, IO_CHANGED, IO_FAILED, EDITOR_START, EDITOR_TIMEOUT,
        INTERNAL, WAIT_UNAVAILABLE
    }
    enum class Detail {
        IMAGE_EXTENDED_TYPE, IMAGE_XML_LIMIT, IMAGE_XML_DECLARATION, IMAGE_XML_NOT_XML,
        IMAGE_XML_PARSER, IMAGE_XML_PARSE, IMAGE_XML_MISSING_IMG, IMAGE_LIVE_NESTED,
        IMAGE_LIVE_MARKER, IMAGE_LIVE_NUMBER, IMAGE_LIVE_PAIR, IMAGE_LIVE_UNKNOWN_ATTRIBUTE,
        IMAGE_LIVE_TEXT, IMAGE_INPUT_EMPTY, IMAGE_INPUT_LIMIT, IMAGE_HOST_CONVERT_FAILED,
        IMAGE_OUTPUT_EMPTY, IMAGE_OUTPUT_LIMIT, IMAGE_OUTPUT_BOUNDS
    }

    private enum class ErrorType { FORWARD, VALIDATION, MEDIA, STATE, ARGUMENT, INTERRUPTED, CANCELED, REFLECTION, OTHER }

    private val sample = UUID.randomUUID().toString()
    private val started = clock()
    private var stage = Stage.SELECT
    private var terminal = false
    private var amount = 0
    private var types: Map<Int, Int> = emptyMap()
    private val stages = HashSet<Stage>()
    private val events = HashSet<Pair<Stage, Reason>>()
    private val mediaEvents = HashSet<String>()
    private val probes = HashSet<String>()

    @Synchronized fun at(stage: Stage) {
        if (terminal) return
        this.stage = stage
        if (stages.add(stage)) write(Reason.BEGIN)
    }

    @Synchronized fun describe(types: List<Int>) {
        if (!terminal) this.types = types.groupingBy { it }.eachCount().toSortedMap()
    }

    @Synchronized fun count(value: Int) {
        if (!terminal) amount = value.coerceAtLeast(0)
    }

    @Synchronized fun event(reason: Reason) {
        if (!terminal && events.size < MAX_EVENTS && events.add(stage to reason)) write(reason)
    }

    @Synchronized fun probe(key: String) {
        if (terminal || probes.size >= MAX_PROBES || !probes.add(key)) return
        write(Reason.MEDIA, " probe=$key")
    }

    @Synchronized fun failure(error: Throwable, fallback: Reason = Reason.INTERNAL) {
        if (terminal) return
        terminal = true
        val detail = detailOf(error)?.let { " detail=$it" }.orEmpty()
        write(reasonOf(error, fallback), " terminal=FAIL error=${errorType(error)}$detail", Log.WARN)
    }

    @Synchronized fun done() {
        if (terminal) return
        terminal = true
        stage = Stage.COMPLETE
        write(Reason.OK, " terminal=OK")
    }

    @Synchronized fun media(kind: String, type: Int, failure: ChatMediaFailure, cause: Throwable?, detail: Detail? = null) {
        if (terminal) return
        val safeKind = when (kind.uppercase(java.util.Locale.ROOT)) {
            "IMAGE" -> "IMAGE"
            "VIDEO" -> "VIDEO"
            "COPY" -> "COPY"
            "COVER" -> "COVER"
            else -> "UNKNOWN"
        }
        val key = "$stage/$safeKind/$type/$failure/$detail"
        if (mediaEvents.size >= MAX_EVENTS || !mediaEvents.add(key)) return
        val error = cause?.let { " error=${errorType(it)}" }.orEmpty()
        val diagnostic = detail?.let { " detail=$it" }.orEmpty()
        write(Reason.MEDIA, " media=$safeKind type=$type failure=$failure$error$diagnostic", Log.WARN)
    }

    private fun errorType(error: Throwable): ErrorType = when (error.cause ?: error) {
        is ChatForwardException -> ErrorType.FORWARD
        is ChatForwardValidationException -> ErrorType.VALIDATION
        is ChatMediaException -> ErrorType.MEDIA
        is InterruptedException -> ErrorType.INTERRUPTED
        is java.util.concurrent.CancellationException -> ErrorType.CANCELED
        is java.lang.reflect.InvocationTargetException -> ErrorType.REFLECTION
        is IllegalStateException -> ErrorType.STATE
        is IllegalArgumentException -> ErrorType.ARGUMENT
        else -> ErrorType.OTHER
    }

    private fun write(reason: Reason, details: String = "", priority: Int = Log.INFO) {
        val elapsed = ((clock() - started).coerceAtLeast(0L) / 1_000_000L)
        val counts = types.entries.joinToString(",", prefix = "[", postfix = "]") { "${it.key}:${it.value}" }
        try {
            sink(priority, "sample=$sample entry=$entry stage=$stage reason=$reason count=$amount types=$counts elapsedMs=$elapsed$details")
        } catch (_: Throwable) { }
    }

    companion object {
        private const val TAG = "X/ChatForward"
        private const val MAX_EVENTS = 8
        private const val MAX_PROBES = 8

        private fun detailOf(error: Throwable): Detail? {
            var current: Throwable? = error
            val seen = HashSet<Throwable>()
            repeat(16) {
                val value = current ?: return null
                if (!seen.add(value)) return null
                if (value is ChatForwardReasoned) value.detail?.let { return it }
                current = value.cause
            }
            return null
        }

        fun reasonOf(error: Throwable, fallback: Reason = Reason.INTERNAL): Reason {
            var current: Throwable? = error
            val seen = HashSet<Throwable>()
            repeat(16) {
                val value = current ?: return fallback
                if (!seen.add(value)) return fallback
                if (value is ChatForwardReasoned) return value.reason
                if (value is InterruptedException || value is java.util.concurrent.CancellationException) return Reason.CANCELED
                current = value.cause
            }
            return fallback
        }
    }
}

/** 带安全枚举原因的转圈异常契约。 */
internal interface ChatForwardReasoned {
    val reason: ChatForwardTrace.Reason
    val detail: ChatForwardTrace.Detail? get() = null
}

internal class ChatForwardException(
        override val reason: ChatForwardTrace.Reason,
        message: String,
        cause: Throwable? = null,
        override val detail: ChatForwardTrace.Detail? = null
) : IllegalStateException(message, cause), ChatForwardReasoned

internal class ChatForwardValidationException(
        override val reason: ChatForwardTrace.Reason,
        message: String
) : IllegalArgumentException(message), ChatForwardReasoned
