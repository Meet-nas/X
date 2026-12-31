package com.x.feature.wechat

import android.content.SharedPreferences
import com.x.config.XConfig
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import com.x.ai.AiCancellation
import com.x.api.SilkAudio
import com.x.core.HostMediaCache
import com.x.core.XLog
import com.x.feature.Feature
import com.x.feature.FeatureContext
import com.x.feature.FeatureRegistry
import com.x.feature.FeatureSpec
import com.x.host.SelfAccount
import com.x.ui.VideoToVoiceOverlay
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** 聊天视频长按转换为语音，试听后手动发送到原会话。 */
class VideoToVoiceFeature : Feature {
    override val spec: FeatureSpec = FeatureRegistry.find("video_to_voice")!!
    private var panel: WeakReference<VideoToVoiceOverlay.Handle>? = null

    override fun install(context: FeatureContext) {
        ChatMenuHost.register(context, ChatMenuAction(
                id = 0x7250,
                title = "转语音",
                key = spec.configKey,
                diagId = spec.id,
                iconKind = MenuIconKind.AUDIO,
                moveBefore = "收藏",
                accepts = { info -> info != null && VideoToVoicePolicy.accepts(info.type, info.talker, info.msgId) },
                run = { view, _, tapped ->
                    val info = ChatMenuHost.lastTappedInfo()?.takeIf { snapshot ->
                        tapped != null && snapshot.msgId == tapped.msgId && snapshot.talker == tapped.talker &&
                                snapshot.type == tapped.type && snapshot.imgPath == tapped.imgPath
                    }
                    val activity = UiSupport.activityOf(view)
                    if (activity == null) false
                    else if (info == null || !VideoToVoicePolicy.accepts(info.type, info.talker, info.msgId)) {
                        UiSupport.toast(activity, "原视频消息已变化，请重新长按视频")
                        true
                    } else {
                        if (panel?.get()?.isShowing() != true) {
                            runCatching {
                                val work = VideoToVoiceWork(context, info.copy())
                                try { panel = WeakReference(VideoToVoiceOverlay.show(activity, work)) }
                                catch (failure: Throwable) { work.close(); throw failure }
                            }.onFailure { UiSupport.toast(activity, it.message ?: "视频转语音暂不可用") }
                        }
                        true
                    }
                }
        ))
        ChatMenuHost.install(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == spec.configKey || key == XConfig.KEY_ENABLED) {
                Handler(Looper.getMainLooper()).post {
                    if (context.hooks.isActive) onConfigChanged(spec.id, FeatureSwitch.on(context.config, spec.configKey, false))
                }
            }
        }
        context.preferences?.registerOnSharedPreferenceChangeListener(listener)
        context.hooks.onRollback { context.preferences?.unregisterOnSharedPreferenceChangeListener(listener) }
        context.hooks.onRollback { panel?.get()?.close(); panel = null }
        try {
            context.hooks.shared("chat_host_cdn_capture") { shared ->
                ChatHostCdn.installCapture(context.loader, shared)
            }
        } catch (_: Throwable) {
        }
    }

    override fun onConfigChanged(featureId: String, enabled: Boolean) {
        if (featureId == spec.id && !enabled) {
            ChatMenuHost.removeAction(0x7250)
            panel?.get()?.close()
            panel = null
        }
    }
}

/** 一条视频、原始会话及转换资源的独立工作会话。 */
internal class VideoToVoiceWork(private val context: FeatureContext, private val info: ChatBinding.MessageInfo) {
    private val app = requireNotNull(context.appContext).applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val owner = SelfAccount.wxid(app)
    private val talker = info.talker.orEmpty()
    private val host = VoiceHostSend(context)
    private val directory = File(app.cacheDir, "x-video-to-voice/${UUID.randomUUID()}")
    private val closed = AtomicBoolean()

    init {
        check(owner.isNotBlank() && talker.isNotBlank()) { "账号或原会话不可用，请重新打开" }
        check(enabled()) { "视频转语音未开启" }
    }

    private var cacheLease: HostMediaCache.Lease? = null
    private val scope = VideoToVoiceTaskScope({ action -> check(main.post(action)) }, {
        runCatching { cacheLease?.release() }.onFailure {
            XLog.w("X/VideoToVoice", "视频转语音临时文件未完全清理")
        }
    })
    private var converted: ApiAudioCodec.Result? = null
    private var sendBlocked = false
    var onInvalidated: (() -> Unit)? = null
    private val stopAccount = SelfAccount.observe(app) {
        main.post { if (!closed.get()) { onInvalidated?.invoke(); close() } }
    }

    private fun enabled(): Boolean = !closed.get() && context.hooks.isActive &&
            FeatureSwitch.on(context.config, WeChatFeatures.VIDEO_TO_VOICE.configKey, false)

    private fun verify(ticket: VideoToVoiceTaskScope.Ticket) {
        ticket.check()
        check(enabled()) { "视频转语音已关闭" }
        check(owner == SelfAccount.wxid(app)) { "登录账号已变化，请重新打开" }
    }

    fun convert(progress: (String, Float?) -> Unit, callback: (Result<ApiAudioCodec.Result>) -> Unit): AiCancellation =
            scope.submit(block = { ticket ->
                verify(ticket)
                check(converted == null) { "视频已经转换，请使用当前结果" }
                if (cacheLease == null) cacheLease = HostMediaCache.acquire(directory)
                check(directory.isDirectory) { "转换临时目录已失效，请重新打开" }
                HostMediaCache.prune(app.cacheDir)
                val trace = ChatForwardTrace(ChatForwardTrace.Entry.VIDEO_TO_VOICE).apply {
                    describe(listOf(info.type))
                    count(1)
                    at(ChatForwardTrace.Stage.VIDEO)
                }
                ticket.post { progress("正在准备完整视频", null) }
                val video = ChatMediaAccess(context, directory, trace).video(info, { stage ->
                    ticket.post {
                        if (enabled() && owner == SelfAccount.wxid(app)) progress(stage, null)
                    }
                }) { verify(ticket) }
                require(video.isFile && video.length() > 0) { "完整视频已失效，请重新操作" }
                verifyVideoDuration(video)
                verify(ticket)
                val result = ApiAudioCodec.convert(video, directory, context.loader, { verify(ticket) }) { text, fraction ->
                    ticket.post { progress(text, fraction) }
                }
                verify(ticket)
                converted = result
                result
            }, callback = { deliver(it, callback) })

    private fun verifyVideoDuration(source: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            var found = false
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") != true) continue
                found = true
                VideoToVoicePolicy.videoDuration(if (format.containsKey(MediaFormat.KEY_DURATION))
                    format.getLong(MediaFormat.KEY_DURATION) else null)
            }
            check(found) { "文件不包含可读取的视频" }
        } finally { extractor.release() }
    }

    fun send(callback: (Result<VoiceSendOperation.Result>) -> Unit): AiCancellation = scope.submit(block = { ticket ->
        verify(ticket)
        check(!sendBlocked) { "语音已经提交或状态未确认，请在原会话核对，避免重复发送" }
        val result = requireNotNull(converted) { "请先完成视频转换" }
        require(result.duration in 1..60_000 && result.silk.isFile &&
                result.silk.canonicalFile.parentFile == directory.canonicalFile) { "转换结果已失效，请重新打开" }
        SilkAudio.frames(result.silk.readBytes())
        val work = VoiceHostSend.onHost {
            verify(ticket)
            check(host.account() == owner) { "宿主账号已变化，请重新打开" }
            host.prepare(owner, talker, result.silk.absolutePath, "video_", result.duration, true) {
                ticket.current() && enabled() && owner == SelfAccount.wxid(app)
            }
        }
        VoiceSendOperation.run(work).also { outcome ->
            sendBlocked = !VideoToVoicePolicy.mayRetry(outcome)
        }
    }, callback = { deliver(it, callback) })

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
