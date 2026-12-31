package com.x.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.x.feature.wechat.AudioToVoiceSession
import com.x.feature.wechat.ConvertPolicy
import com.x.feature.wechat.ConvertRuntime
import com.x.feature.wechat.EmojiType47Sender
import com.x.ui.components.XArrowRow
import com.x.ui.components.XDialogActions
import com.x.ui.components.XDialogHint
import com.x.ui.components.XDialogSingleAction
import com.x.ui.components.XProgressCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val IMAGE_PICK_CODE = 0x58435401
private const val AUDIO_PICK_CODE = 0x58435402
private const val IMAGE_SAVE_CODE = 0x58435403

/** 结果与转换子步骤页同步给弹窗固定底栏的动作与提示状态。 */
internal class ResultFooterState {
    var message by mutableStateOf("")
    var enabled by mutableStateOf(true)
    var primaryText by mutableStateOf("发送")
    var primaryEnabled by mutableStateOf(false)
    var onPrimary: () -> Unit by mutableStateOf({})
    var closeText by mutableStateOf("返回")
    var onClose: () -> Unit by mutableStateOf({})
    var secondaryText by mutableStateOf<String?>(null)
    var secondaryEnabled by mutableStateOf(false)
    var onSecondary: (() -> Unit)? by mutableStateOf(null)
    var singleActionText by mutableStateOf<String?>(null)
    var singleActionEnabled by mutableStateOf(true)
    var onSingleAction: () -> Unit by mutableStateOf({})

    fun reset() {
        message = ""
        enabled = true
        primaryText = "发送"
        primaryEnabled = false
        onPrimary = {}
        closeText = "返回"
        onClose = {}
        secondaryText = null
        secondaryEnabled = false
        onSecondary = null
        singleActionText = null
        singleActionEnabled = true
        onSingleAction = {}
    }
}

/** 固定底栏统一先渲染提示文字，再渲染单按钮或返回/次要动作/主操作组合。 */
@Composable
internal fun ResultFooterBar(state: ResultFooterState, onCloseOverride: (() -> Unit)? = null) {
    if (state.message.isNotBlank()) AiSupportingText(state.message)
    val single = state.singleActionText
    if (single != null) {
        XDialogSingleAction(single, enabled = state.singleActionEnabled, onClick = state.onSingleAction)
    } else {
        XDialogActions(
                primaryText = state.primaryText,
                onPrimary = state.onPrimary,
                onClose = onCloseOverride ?: state.onClose,
                closeText = state.closeText,
                secondaryText = state.secondaryText,
                onSecondary = state.onSecondary,
                enabled = state.enabled,
                primaryEnabled = state.primaryEnabled,
                secondaryEnabled = state.secondaryEnabled
        )
    }
}

private fun openConvertPicker(context: Context, requestCode: Int, mime: String, extraMimes: Array<String>, onPicked: (Uri) -> Unit): String? {
    val activity = context.reportActivity() ?: return "当前页面不可用"
    if (!HostResultBridge.prepare(activity, requestCode) { result ->
            result?.data?.let(onPicked)
        }) return "文件选择通道未就绪"
    return try {
        @Suppress("DEPRECATION")
        activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_MIME_TYPES, extraMimes)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, requestCode)
        null
    } catch (_: Exception) {
        HostResultBridge.cancel(requestCode)
        "无法打开系统文件选择器"
    }
}

private fun convertDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()

private fun decodeConvertThumbnail(context: Context, uri: Uri): ImageBitmap? = runCatching {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 720) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options)?.asImageBitmap() }
}.getOrNull()

/** 图片转表情的子步骤页。 */
@Composable
internal fun ImageToEmojiConvertContent(
        talker: String,
        footer: ResultFooterState,
        onBusyChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val operation = remember { AiUiOperation() }
    val alive = remember { AtomicBoolean(true) }
    val legacyQueue = remember { LegacyImageSaveQueue(context, IMAGE_SAVE_CODE) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var kind by remember { mutableStateOf<ConvertPolicy.StickerKind?>(null) }
    var fileName by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var legacyBusy by remember { mutableStateOf(false) }
    var previewOpen by remember { mutableStateOf(false) }
    val busy = operation.busy || legacyBusy
    val bitmap by produceState<ImageBitmap?>(null, pickedUri) {
        val uri = pickedUri ?: return@produceState
        value = withContext(Dispatchers.IO) { decodeConvertThumbnail(context, uri) }
    }

    fun pickImage() {
        val error = openConvertPicker(context, IMAGE_PICK_CODE, "image/*",
                arrayOf("image/jpeg", "image/png", "image/webp", "image/gif")) { uri ->
            message = ""
            val head = ByteArray(16)
            val read = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.read(head) } ?: 0
            }.getOrDefault(0)
            val detected = ConvertPolicy.imageKind(if (read > 0) head.copyOf(read) else ByteArray(0))
            if (detected == ConvertPolicy.StickerKind.UNKNOWN) {
                pickedUri = null; kind = null
                message = "仅支持 JPG、PNG、WebP 或 GIF 图片"
            } else {
                kind = detected
                pickedUri = uri
                fileName = convertDisplayName(context, uri).orEmpty()
            }
        }
        if (error != null) message = error
    }

    fun sendEmoji() {
        val uri = pickedUri ?: return
        val ctx = ConvertRuntime.emojiContext() ?: run { message = "图片转表情通道未就绪，请稍后重试"; return }
        message = ""
        operation.run("正在发送表情", block = {
            EmojiType47Sender.send(ctx, talker, uri) { alive.get() }
            true
        }) { result ->
            result.onSuccess { message = "已发送到当前会话" }
                    .onFailure { message = it.message ?: "表情发送失败，未退回普通图片" }
        }
    }

    fun saveSticker() {
        val uri = pickedUri ?: return
        if (busy) return
        message = ""
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT < 29) {
            operation.run("正在准备图片", block = {
                val dir = File(app.cacheDir, "x-emoji-save/${UUID.randomUUID()}")
                try {
                    val (file, isGif) = EmojiType47Sender.prepareOutgoingImage(app, uri, dir) { check(alive.get()) }
                    val ext = if (isGif) "gif" else "png"
                    val named = File(dir, "sticker.$ext")
                    file.copyTo(named, overwrite = true)
                    named to dir
                } catch (error: Throwable) {
                    dir.deleteRecursively()
                    throw error
                }
            }) { prepared ->
                val pair = prepared.getOrNull()
                if (pair == null) {
                    message = prepared.exceptionOrNull()?.message ?: "图片保存失败"
                } else {
                    legacyBusy = true
                    legacyQueue.start(listOf(pair.first), cleanup = {
                        pair.second.deleteRecursively()
                    }) { result ->
                        legacyBusy = false
                        message = result.fold({ count -> if (count == 0) "已取消保存" else "图片已保存到所选位置" },
                                { it.message ?: "图片保存失败，可重试" })
                    }
                }
            }
            return
        }
        operation.run("正在保存图片", block = {
            val dir = File(app.cacheDir, "x-emoji-save/${UUID.randomUUID()}")
            try {
                val (file, isGif) = EmojiType47Sender.prepareOutgoingImage(app, uri, dir) { check(alive.get()) }
                val ext = if (isGif) "gif" else "png"
                saveImageToAlbum(app, file, "表情-${System.currentTimeMillis()}.$ext",
                        if (isGif) "image/gif" else "image/png") { check(alive.get()) }
                true
            } finally {
                dir.deleteRecursively()
            }
        }) { response ->
            response.onSuccess { message = "图片已保存到相册 Pictures/X" }
                    .onFailure { if (it !is java.util.concurrent.CancellationException) message = it.message ?: "图片保存失败，可重试" }
        }
    }

    LaunchedEffect(busy) { onBusyChange(busy) }
    DisposableEffect(Unit) {
        onDispose {
            alive.set(false)
            legacyQueue.cancel()
            operation.cancel()
            HostResultBridge.cancel(IMAGE_PICK_CODE)
            footer.reset()
            onBusyChange(false)
        }
    }

    val currentKind = kind
    XDialogHint("JPG/PNG/WebP 转 PNG 静态表情，GIF 原图发为动图", Modifier.padding(horizontal = 16.dp))
    XArrowRow("选择图片", summary = fileName.takeIf { it.isNotBlank() },
            value = if (pickedUri == null) "点击选择" else currentKind?.let {
                "${ConvertPolicy.formatLabel(it)} · ${ConvertPolicy.kindLabel(it)}"
            },
            icon = XIcons.Image, enabled = !busy, onClick = ::pickImage)
    if (currentKind != null && pickedUri != null) {
        bitmap?.let { image ->
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Image(bitmap = image, contentDescription = "所选图片预览", contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).clickable { previewOpen = true })
            }
        }
        XDialogHint(when (currentKind) {
            ConvertPolicy.StickerKind.GIF -> "GIF 动图将原文件直发，最长边不缩放；点图片可放大预览"
            ConvertPolicy.StickerKind.WEBP -> "WebP 按静态首帧处理，标注为静态表情；点图片可放大预览"
            else -> "静态图片转 PNG 保透明，最长边缩到 1024px 内；点图片可放大预览"
        }, modifier = Modifier.padding(horizontal = 16.dp))
    }
    if (busy) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        XProgressCard(operation.label.ifBlank { "正在保存图片" })
    }
    SideEffect {
        footer.message = message
        footer.enabled = !busy
        footer.primaryText = "发送表情"
        footer.primaryEnabled = !busy && pickedUri != null
        footer.onPrimary = ::sendEmoji
        footer.secondaryText = "保存"
        footer.secondaryEnabled = !busy && pickedUri != null
        footer.onSecondary = ::saveSticker
        footer.singleActionText = null
    }
    if (previewOpen) bitmap?.let { image ->
        ConvertImagePreviewDialog(image, onClose = { previewOpen = false })
    }
}

/** 转换图片的放大预览浮层。 */
@Composable
private fun ConvertImagePreviewDialog(image: ImageBitmap, onClose: () -> Unit) {
    var scale by remember(image) { mutableFloatStateOf(1f) }
    var offset by remember(image) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val transform = rememberTransformableState { centroid, zoom, pan, _ ->
        val next = (scale * zoom).coerceIn(1f, 8f)
        val factor = next / scale
        val anchor = centroid - Offset(viewport.width / 2f, viewport.height / 2f)
        offset = if (next == 1f) Offset.Zero else offset * factor + anchor * (1f - factor) + pan
        scale = next
    }
    WindowDialog(show = true, title = "图片预览", onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().height(360.dp).onSizeChanged { viewport = it }
                    .graphicsLayer { clip = true }.transformable(transform)) {
                Image(image, "图片放大预览", Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                }, contentScale = ContentScale.Fit)
            }
            XDialogSingleAction("关闭", onClick = onClose)
        }
    }
}

/** 音频转微信语音的子步骤页。 */
@Composable
internal fun AudioToVoiceConvertContent(
        talker: String,
        footer: ResultFooterState,
        onBusyChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val operation = remember { AiUiOperation() }
    var session by remember { mutableStateOf<AudioToVoiceSession?>(null) }
    var prepared by remember { mutableStateOf<AudioToVoiceSession.Prepared?>(null) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var pickedName by remember { mutableStateOf<String?>(null) }
    var stage by remember { mutableStateOf("") }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf("") }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    val busy = operation.busy

    fun stopPreview() {
        player?.let { media -> try { media.release() } catch (_: Exception) {} }
        player = null
        playing = false
    }

    fun preview() {
        if (playing) { stopPreview(); return }
        val file = session?.previewFile() ?: return
        stopPreview()
        val next = MediaPlayer()
        player = next
        try {
            next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            next.setDataSource(file.absolutePath)
            next.setOnPreparedListener { if (player === it) { it.start(); playing = true } }
            next.setOnCompletionListener { if (player === it) stopPreview() }
            next.setOnErrorListener { _, _, _ -> stopPreview(); message = "试听失败，可直接发送"; true }
            next.prepareAsync()
        } catch (_: Exception) { stopPreview(); message = "试听失败" }
    }

    fun selectAudio(uri: Uri) {
        stopPreview()
        operation.cancel()
        session?.close()
        session = null
        prepared = null
        val ctx = ConvertRuntime.voiceContext() ?: run {
            message = "音频转语音通道未就绪，请稍后重试"
            return
        }
        val next = runCatching { AudioToVoiceSession(ctx) }.getOrElse {
            message = it.message ?: "音频转语音当前不可用"
            return
        }
        session = next
        pickedUri = uri
        pickedName = convertDisplayName(context, uri)
        next.onInvalidated = {
            operation.cancel()
            stopPreview()
            prepared = null
            message = "开关或登录状态已变化，请重新选择音频"
        }
        stage = "正在准备音频"
        progress = 0f
        message = ""
        operation.start("正在转换音频", { done ->
            next.prepare(uri, { text, fraction ->
                stage = text
                fraction?.let { progress = it }
            }, done)
        }) { result ->
            result.onSuccess { info -> prepared = info; message = "" }
                    .onFailure {
                        if (it is java.util.concurrent.CancellationException) message = "已取消转换"
                        else { prepared = null; message = it.message ?: "音频转换失败" }
                    }
        }
    }

    fun sendVoice() {
        val current = session ?: return
        stopPreview()
        message = ""
        operation.start("正在发送语音", { done -> current.send(talker, done) }) { result ->
            result.onSuccess { outcome ->
                message = if (outcome.queued) "已发送到当前会话，可继续发送"
                        else "发送未完成：${outcome.error?.message ?: "请在当前会话核对"}"
            }.onFailure { message = it.message ?: "发送失败，请到当前会话核对" }
        }
    }

    LaunchedEffect(busy) { onBusyChange(busy) }
    DisposableEffect(Unit) {
        onDispose {
            stopPreview()
            operation.cancel()
            session?.close()
            session = null
            HostResultBridge.cancel(AUDIO_PICK_CODE)
            footer.reset()
            onBusyChange(false)
        }
    }

    XDialogHint("支持 MP3、WAV、M4A 等音频，整段转为微信语音发出", Modifier.padding(horizontal = 16.dp))
    XArrowRow("选择音频", summary = pickedName, value = if (pickedUri == null) "点击选择" else "重新选择",
            icon = XIcons.Audio, enabled = !busy) {
        val error = openConvertPicker(context, AUDIO_PICK_CODE, "audio/*", arrayOf("audio/*")) { uri -> selectAudio(uri) }
        if (error != null) message = error
    }
    val info = prepared
    if (info != null) {
        XDialogHint("真实时长 ${ConvertPolicy.formatDuration(info.durationMs)}（${info.durationMs / 1000} 秒）· 显示 ${info.displayDurationMs} 秒" +
                (if (info.useCdn) " · CDN 整段发送" else "") + info.previewHint?.let { " · $it" }.orEmpty(),
                modifier = Modifier.padding(horizontal = 16.dp))
    }
    if (busy) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        XProgressCard(stage.ifBlank { operation.label },
                description = if (operation.label == "正在转换音频") "整段转换音频，超过 60 秒仍可完整发送。" else "正在提交到当前会话。",
                progress = if (operation.label == "正在转换音频") progress else null)
    }
    SideEffect {
        footer.message = message
        footer.enabled = !busy
        footer.primaryText = "发送语音"
        footer.primaryEnabled = !busy && info != null && session?.sendBlocked != true
        footer.onPrimary = ::sendVoice
        footer.secondaryText = if (playing) "停止试听" else "试听"
        footer.secondaryEnabled = !busy && info != null
        footer.onSecondary = ::preview
        footer.singleActionText = null
    }
}
