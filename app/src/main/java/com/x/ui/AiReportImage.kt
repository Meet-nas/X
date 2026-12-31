package com.x.ui

import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.graphics.toArgb
import com.x.ai.AiSummaryDocument
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.ThemeController
import java.io.File
import java.util.UUID

internal data class AiReportColors(val background: Int, val card: Int, val text: Int, val secondary: Int, val accent: Int)
internal data class AiReportImageFile(val file: File, val width: Int, val height: Int,
                                    val columnHeights: List<Int> = emptyList(), val pixelBudget: Long = 0)

/** 按主题配置和系统夜间模式取总结图片配色。 */
internal fun reportColors(context: Context, theme: String?): AiReportColors {
    val mode = ThemeMode.from(theme)
    val controller = ThemeController(colorSchemeMode = when (mode) {
        ThemeMode.SYSTEM -> ColorSchemeMode.System
        ThemeMode.LIGHT -> ColorSchemeMode.Light
        ThemeMode.DARK -> ColorSchemeMode.Dark
    })
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
    }
    val colors = if (dark) controller.darkColors else controller.lightColors
    return AiReportColors(colors.surface.toArgb(), colors.surfaceContainer.toArgb(), colors.onSurface.toArgb(),
            colors.onSurfaceVariantSummary.toArgb(), colors.primary.toArgb())
}

/** 将结构化总结排成双栏长图并保存。 */
internal object AiReportImage {
    fun generate(context: Context, document: AiSummaryDocument, colors: AiReportColors, check: () -> Unit): AiReportImageFile {
        check()
        val poster = AiReportPoster.build(document, colors)
        val width = poster.width
        val height = poster.height
        val maxPixels = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 24)
        check(width.toLong() * height <= maxPixels) { "图片超出单张尺寸上限，请缩短总结时段" }
        val directory = File(context.cacheDir, "x-summary-images").apply { check(mkdirs() || isDirectory) { "图片缓存无法创建" } }
        val file = File(directory, "${UUID.randomUUID()}.png")
        var bitmap: Bitmap? = null
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            check()
            poster.draw(canvas)
            check()
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "图片编码失败" } }
            check()
            return AiReportImageFile(file, width, height, listOf(height), maxPixels)
        } catch (error: Throwable) {
            file.delete()
            if (error is OutOfMemoryError) throw IllegalStateException("图片内存不足，文字结果已保留", error)
            throw error
        } finally { bitmap?.recycle() }
    }

    fun saveToAlbum(context: Context, image: AiReportImageFile, check: () -> Unit) {
        saveImageToAlbum(context, image.file, "聊天总结-${System.currentTimeMillis()}.png", "image/png", check)
    }
}

/** 把本地图片写入系统相册的 Pictures/X 目录，调用方需在 SDK 29 以下走文件选择器。 */
internal fun saveImageToAlbum(context: Context, file: File, displayName: String, mimeType: String, check: () -> Unit = {}) {
    require(Build.VERSION.SDK_INT >= 29) { "请使用文件选择器保存图片" }
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, mimeType)
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/X")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    check()
    val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) { "图片无法保存" }
    try {
        requireNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
        check()
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1) { "图片保存未完成" }
    } catch (error: Throwable) { resolver.delete(uri, null, null); throw error }
}

internal fun imageMimeOf(file: File): String = when (file.extension.lowercase()) {
    "gif" -> "image/gif"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    else -> "image/png"
}

/** SDK 29 以下通过系统文件选择器依次保存多张图片，用户取消当前项即结束本轮保存。 */
internal class LegacyImageSaveQueue(private val context: Context, private val requestCode: Int) {
    private var files: List<File> = emptyList()
    private var index = 0
    private var savedCount = 0
    private var cleanup: () -> Unit = {}
    private var onDone: (Result<Int>) -> Unit = {}

    fun start(files: List<File>, cleanup: () -> Unit = {}, onDone: (Result<Int>) -> Unit) {
        if (this.files.isNotEmpty() || files.isEmpty()) return
        this.files = files
        this.cleanup = cleanup
        this.onDone = onDone
        next()
    }

    fun cancel() {
        HostResultBridge.cancel(requestCode)
        val clean = cleanup
        files = emptyList(); index = 0; savedCount = 0
        cleanup = {}; onDone = {}
        runCatching { clean() }
    }

    private fun next() {
        if (index >= files.size) { finish(Result.success(savedCount)); return }
        val file = files[index]
        val ext = file.extension.lowercase().ifBlank { "png" }
        val title = if (file.name.contains('.')) file.name else "图片-$index.$ext"
        val activity = context.reportActivity()
        if (activity == null || !HostResultBridge.prepare(activity, requestCode, ::onPicked)) {
            finish(Result.failure(IllegalStateException("文件保存通道未就绪")))
            return
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = imageMimeOf(file)
            putExtra(android.content.Intent.EXTRA_TITLE, title)
            addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, requestCode)
        } catch (_: Exception) {
            HostResultBridge.cancel(requestCode)
            finish(Result.failure(IllegalStateException("无法打开图片保存位置")))
        }
    }

    private fun onPicked(intent: android.content.Intent?) {
        val uri = intent?.data ?: run { finish(Result.success(savedCount)); return }
        if (index >= files.size) { finish(Result.success(savedCount)); return }
        val current = files[index]
        AiUiWork.run(block = {
            requireNotNull(context.contentResolver.openOutputStream(uri, "w")).use { output ->
                current.inputStream().use { it.copyTo(output) }
            }
        }) { result ->
            result.onSuccess { savedCount++; index++; next() }
                    .onFailure { finish(Result.failure(it)) }
        }
    }

    private fun finish(result: Result<Int>) {
        val callback = onDone
        val clean = cleanup
        files = emptyList(); index = 0; savedCount = 0
        cleanup = {}; onDone = {}
        runCatching { clean() }
        callback(result)
    }
}
