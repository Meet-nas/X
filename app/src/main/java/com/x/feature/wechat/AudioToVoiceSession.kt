package com.x.feature.wechat

import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.x.ai.AiCancellation
import com.x.api.SilkAudio
import com.x.core.HostMediaCache
import com.x.core.XLog
import com.x.feature.FeatureContext
import com.x.host.SelfAccount
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** 音频转语音的单文件会话：整段转 SILK，前 60 秒生成试听，按阈值选择普通或 CDN 整段发送。 */
internal class AudioToVoiceSession(private val context: FeatureContext) {
    data class Prepared(
            val durationMs: Int,
            val silkBytes: Long,
            val useCdn: Boolean,
            val silk: File,
            val preview: File
    ) {
        val displayDurationMs: Int get() = ConvertPolicy.displayDurationMs(durationMs)
        val previewHint: String? get() = ConvertPolicy.previewHint(durationMs)
    }

    private val app = requireNotNull(context.appContext).applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val owner = SelfAccount.wxid(app)
    private val host = VoiceHostSend(context)
    private val directory = File(app.cacheDir, "x-video-to-voice/${UUID.randomUUID()}")
    private val closed = AtomicBoolean()

    init {
        check(owner.isNotBlank()) { "当前账号不可用，请稍后重试" }
        check(ConvertRuntime.voiceEnabled(context)) { "音频转语音已关闭，请先在详情页开启" }
    }

    private var cacheLease: HostMediaCache.Lease? = null
    private val scope = VideoToVoiceTaskScope({ action -> check(main.post(action)) }, {
        runCatching { cacheLease?.release() }.onFailure {
            XLog.w("X/AudioToVoice", "音频转语音临时文件未完全清理")
        }
    }, closedMessage = "音频转语音已关闭，请重新打开", cancelledMessage = "音频转语音已取消")
    private var prepared: Prepared? = null
    @Volatile var sendBlocked: Boolean = false
        private set
    var onInvalidated: (() -> Unit)? = null
    private val stopAccount = SelfAccount.observe(app) {
        main.post { if (!closed.get()) { onInvalidated?.invoke(); close() } }
    }

    private fun enabled(): Boolean = !closed.get() && ConvertRuntime.voiceEnabled(context)

    private fun verify(ticket: VideoToVoiceTaskScope.Ticket) {
        ticket.check()
        check(enabled()) { "音频转语音已关闭" }
        check(owner == SelfAccount.wxid(app)) { "登录账号已变化，请重新打开" }
    }

    fun prepare(uri: Uri, progress: (String, Float?) -> Unit, callback: (Result<Prepared>) -> Unit): AiCancellation =
            scope.submit(block = { ticket ->
                verify(ticket)
                if (cacheLease == null) cacheLease = HostMediaCache.acquire(directory)
                check(directory.isDirectory || directory.mkdirs()) { "转换临时目录不可用" }
                HostMediaCache.prune(app.cacheDir)
                val source = File(directory, "source.audio")
                ticket.post { progress("正在读取音频", null) }
                copyConvertSource(app.contentResolver, uri, source, ConvertPolicy.MAX_AUDIO_SOURCE_BYTES,
                        "音频超过 100MB，暂不支持转换") { verify(ticket) }
                verify(ticket)
                val result = ApiAudioCodec.convertWithOptions(source, directory, context.loader, { verify(ticket) },
                        ConvertPolicy.MAX_AUDIO_DURATION_MS, ConvertPolicy.PREVIEW_MAX_DURATION_MS) { text, fraction ->
                    ticket.post { progress(text, fraction) }
                }
                verify(ticket)
                val silkBytes = result.silk.length()
                val next = Prepared(result.duration, silkBytes, ConvertPolicy.useCdn(result.duration, silkBytes),
                        result.silk, result.preview)
                prepared = next
                next
            }, callback = { deliver(it, callback) })

    fun send(talker: String, callback: (Result<VoiceSendOperation.Result>) -> Unit): AiCancellation =
            scope.submit(block = { ticket ->
                verify(ticket)
                check(!sendBlocked) { "上次发送状态未确认，请到目标会话核对，避免重复发送" }
                require(talker.isNotBlank()) { "请先选择接收会话" }
                val result = requireNotNull(prepared) { "请先选择音频并完成转换" }
                require(result.silk.isFile &&
                        result.silk.canonicalFile.parentFile == directory.canonicalFile) { "转换结果已失效，请重新选择音频" }
                SilkAudio.frames(result.silk.readBytes())
                val work = VoiceHostSend.onHost {
                    verify(ticket)
                    check(host.account() == owner) { "宿主账号已变化，请重新打开" }
                    host.prepare(owner, talker, result.silk.absolutePath, "audio_", result.displayDurationMs,
                            true, useCdn = result.useCdn) {
                        ticket.current() && enabled() && owner == SelfAccount.wxid(app)
                    }
                }
                VoiceSendOperation.run(work).also { outcome ->
                    sendBlocked = !ConvertPolicy.maySendAgain(outcome)
                }
            }, callback = { deliver(it, callback) })

    fun previewFile(): File? = prepared?.preview?.takeIf { it.isFile }

    private fun <T> deliver(result: Result<T>, callback: (Result<T>) -> Unit) {
        if (!enabled() || owner != SelfAccount.wxid(app)) {
            onInvalidated?.invoke()
            close()
            return
        }
        callback(result)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        stopAccount()
        onInvalidated = null
        scope.close()
    }
}
