package com.x.ui

import android.app.Activity
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Looper
import android.view.View
import androidx.compose.runtime.*
import com.x.feature.wechat.ApiAudioCodec
import com.x.feature.wechat.VideoToVoicePolicy
import com.x.feature.wechat.VideoToVoiceWork
import com.x.ui.components.*
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.window.WindowDialog

/** 视频转换、结果试听及手动提交的独立弹窗。 */
internal object VideoToVoiceOverlay {
    interface Handle {
        fun close()
        fun isShowing(): Boolean
    }

    private enum class Step { EDIT, CONVERTING, RESULT, SENDING, SENT, UNCONFIRMED }

    private class Session(val mount: OverlayMount, val work: VideoToVoiceWork) : Handle {
        var show by mutableStateOf(true)
        var step by mutableStateOf(Step.EDIT)
        var audio by mutableStateOf<ApiAudioCodec.Result?>(null)
        var message by mutableStateOf("")
        var stage by mutableStateOf("")
        var fraction by mutableStateOf<Float?>(null)
        var playing by mutableStateOf(false)
        val operation = AiUiOperation()
        private var player: MediaPlayer? = null
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { close(); finish(this@Session) }
        }

        fun stopPreview() {
            val previous = player
            player = null
            playing = false
            try { previous?.release() } catch (_: Throwable) { }
        }

        fun preview() {
            if (!show || operation.busy) return
            if (playing) { stopPreview(); return }
            val file = audio?.preview ?: return
            stopPreview()
            val next = MediaPlayer()
            player = next
            playing = true
            try {
                next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                next.setDataSource(file.absolutePath)
                next.setOnPreparedListener {
                    if (player === it && show) runCatching { it.start() }.onFailure {
                        stopPreview(); message = "试听失败，可重试或直接发送"
                    }
                }
                next.setOnCompletionListener { if (player === it) stopPreview() }
                next.setOnErrorListener { failed, _, _ ->
                    if (player === failed) { stopPreview(); message = "试听失败，可重试或直接发送" }
                    true
                }
                next.prepareAsync()
            } catch (_: Exception) { stopPreview(); message = "试听失败，可重试或直接发送" }
        }

        fun convert() {
            if (!show || operation.busy || step != Step.EDIT) return
            step = Step.CONVERTING
            message = ""
            stage = "正在准备完整视频"
            fraction = null
            operation.start("正在转换", { done -> work.convert({ text, progress ->
                if (show && step == Step.CONVERTING) { stage = text; fraction = progress }
            }, done) }) { response ->
                response.onSuccess { audio = it; step = Step.RESULT }
                        .onFailure { message = it.message ?: "视频转换失败"; step = Step.EDIT }
            }
        }

        fun send() {
            if (!show || operation.busy || step != Step.RESULT || audio == null) return
            stopPreview()
            step = Step.SENDING
            message = ""
            operation.start("正在提交", work::send) { response ->
                response.onSuccess { result ->
                    when {
                        result.queued -> {
                            step = Step.SENT
                            message = "已交给微信发送语音，请在原会话核对发送状态"
                        }
                        !VideoToVoicePolicy.mayRetry(result) -> {
                            step = Step.UNCONFIRMED
                            message = "提交未确认，请在原会话检查发送状态，避免重复发送。" +
                                    result.error?.message?.let { "\n$it" }.orEmpty()
                        }
                        else -> {
                            step = Step.RESULT
                            message = result.error?.message ?: "语音尚未提交，可重试"
                        }
                    }
                }.onFailure { message = it.message ?: "语音尚未提交，可重试"; step = Step.RESULT }
            }
        }

        override fun close() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                mount.activity.runOnUiThread { close() }
                return
            }
            show = false
            stopPreview()
            operation.cancel()
            work.close()
        }

        private var detached = false

        fun detachNow() {
            if (detached) return
            detached = true
            mount.container.removeOnAttachStateChangeListener(attachment)
            mount.detach()
        }

        override fun isShowing(): Boolean = current === this && show
    }

    private var current: Session? = null

    fun show(activity: Activity, work: VideoToVoiceWork): Handle {
        current?.let { existing ->
            if (existing.show) { work.close(); return existing }
            current = null
            existing.close()
            existing.detachNow()
        }
        check(!activity.isFinishing && !activity.isDestroyed) { "聊天页面已关闭，请重新打开" }
        val mount = requireNotNull(OverlayMount.create(activity)) { "无法打开视频转语音" }
        val session = Session(mount, work)
        current = session
        work.onInvalidated = session::close
        try {
            mount.container.addOnAttachStateChangeListener(session.attachment)
            mount.attach()
            mount.setThemedContent(activity) {
                DisposableEffect(session) { onDispose { session.close(); finish(session) } }
                LaunchedEffect(session) { session.convert() }
                Content(session)
            }
        } catch (failure: Throwable) {
            session.close()
            current = null
            session.detachNow()
            throw failure
        }
        return session
    }

    private fun finish(session: Session) {
        if (current !== session || session.show) return
        session.mount.postAfterDetach {
            if (current !== session || session.show) return@postAfterDetach
            current = null
            session.detachNow()
            com.x.diagnostics.AdaptationCheck.retryPending()
        }
    }

    @Composable
    private fun Content(session: Session) {
        val busy = session.operation.busy
        WindowDialog(show = session.show, title = "视频转语音",
                onDismissRequest = { if (session.step != Step.SENDING) session.close() },
                onDismissFinished = { finish(session) }) {
            XDialogForm(contentSpacing = 12.dp, actionsSpacing = 12.dp, actions = {
                if (session.message.isNotBlank()) AiSupportingText(session.message)
                when (session.step) {
                    Step.EDIT -> XDialogActions(if (session.message.isBlank()) "转换" else "重试转换",
                            onPrimary = session::convert, onClose = session::close, closeText = "关闭",
                            enabled = !busy, primaryEnabled = !busy)
                    Step.CONVERTING -> XDialogSingleAction("取消", onClick = session::close)
                    Step.RESULT -> XDialogActions("发送语音", onPrimary = session::send, onClose = session::close,
                            closeText = "关闭", secondaryText = if (session.playing) "停止试听" else "试听",
                            onSecondary = session::preview, enabled = !busy,
                            primaryEnabled = !busy && session.audio != null,
                            secondaryEnabled = !busy && session.audio != null)
                    Step.SENDING -> XDialogSingleAction("正在提交", enabled = false, onClick = {})
                    Step.SENT, Step.UNCONFIRMED -> XDialogSingleAction("完成", onClick = session::close)
                }
            }) {
                when (session.step) {
                    Step.EDIT -> {
                        XTextRow("提取视频音轨", "支持不超过 60 秒的完整视频", icon = XIcons.Video)
                        AiSupportingText("在本机转换为微信语音，不截断、不分段；转换后可试听，再手动发送至原会话。")
                    }
                    Step.CONVERTING -> XProgressCard(session.stage, description = "准备完整视频后在本机转换，不会自动发送。", progress = session.fraction)
                    else -> XTextRow("语音已转换", session.audio?.let {
                        "${"%.1f".format(it.duration / 1000.0)} 秒 · 仅发送至原会话"
                    }.orEmpty(), icon = XIcons.Audio)
                }
            }
        }
    }
}
