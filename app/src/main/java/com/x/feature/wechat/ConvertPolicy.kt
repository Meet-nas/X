package com.x.feature.wechat

import java.util.Locale

/** 转换面板的图片规格、音频时长/CDN 阈值与重发约束。 */
internal object ConvertPolicy {
    enum class StickerKind { GIF, WEBP, PNG, JPEG, UNKNOWN }

    const val MAX_STICKER_SIDE = 1024
    const val MAX_IMAGE_SOURCE_BYTES = 20L * 1024L * 1024L
    const val MAX_AUDIO_SOURCE_BYTES = 100L * 1024L * 1024L
    const val MAX_AUDIO_DURATION_MS = 900_000
    const val DISPLAY_MAX_DURATION_MS = 60_000
    const val PREVIEW_MAX_DURATION_MS = 60_000
    const val CDN_MIN_SILK_BYTES = 460_000L
    const val PCM_BYTES_PER_MS = 32L

    private val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun imageKind(head: ByteArray): StickerKind {
        if (head.size >= 3 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() &&
                head[2] == 'F'.code.toByte()) return StickerKind.GIF
        if (head.size >= pngMagic.size && pngMagic.indices.all { head[it] == pngMagic[it] }) return StickerKind.PNG
        if (head.size >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) {
            return StickerKind.JPEG
        }
        if (head.size >= 12 && head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() &&
                head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte() &&
                head[8] == 'W'.code.toByte() && head[9] == 'E'.code.toByte() &&
                head[10] == 'B'.code.toByte() && head[11] == 'P'.code.toByte()) return StickerKind.WEBP
        return StickerKind.UNKNOWN
    }

    /** 等比缩到 maxSide 内；不放大，返回值为正整数。 */
    fun fitWithin(width: Int, height: Int, maxSide: Int = MAX_STICKER_SIDE): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxSide > 0) { "图片尺寸无效" }
        if (maxOf(width, height) <= maxSide) return width to height
        return if (width >= height) {
            maxSide to maxOf(1, (height.toLong() * maxSide + width / 2) / width).toInt()
        } else {
            maxOf(1, (width.toLong() * maxSide + height / 2) / height).toInt() to maxSide
        }
    }

    /** 面板标注：GIF 为动图，其余可识别静态图统一发静态表情。 */
    fun kindLabel(kind: StickerKind): String = when (kind) {
        StickerKind.GIF -> "动图"
        StickerKind.WEBP, StickerKind.PNG, StickerKind.JPEG -> "静态表情"
        StickerKind.UNKNOWN -> "不支持的格式"
    }

    fun formatLabel(kind: StickerKind): String = when (kind) {
        StickerKind.GIF -> "GIF"
        StickerKind.WEBP -> "WebP"
        StickerKind.PNG -> "PNG"
        StickerKind.JPEG -> "JPG"
        StickerKind.UNKNOWN -> "未知格式"
    }

    fun displayDurationMs(actualMs: Int): Int {
        require(actualMs >= 0) { "音轨时长无效" }
        return minOf(DISPLAY_MAX_DURATION_MS, actualMs)
    }

    fun useCdn(actualDurationMs: Int, silkBytes: Long): Boolean =
            actualDurationMs > DISPLAY_MAX_DURATION_MS || silkBytes >= CDN_MIN_SILK_BYTES

    /** 试听 PCM 切片字节数，按 16bit 采样对齐为偶数。 */
    fun previewPcmByteCount(pcmBytes: Int, previewMaxMs: Int = PREVIEW_MAX_DURATION_MS): Int {
        require(pcmBytes >= 0 && previewMaxMs > 0) { "试听时长上限无效" }
        return minOf(pcmBytes.toLong(), previewMaxMs * PCM_BYTES_PER_MS).toInt() and -2
    }

    fun previewHint(actualDurationMs: Int): String? =
            if (actualDurationMs > DISPLAY_MAX_DURATION_MS) "试听前 60 秒，发送为完整音频" else null

    fun formatDuration(durationMs: Int): String {
        val seconds = maxOf(0, durationMs) / 1000
        return String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
    }

    /** 已确认入队或干净失败可继续发送；未确认落库状态禁止重发。 */
    fun maySendAgain(result: VoiceSendOperation.Result): Boolean =
            result.queued || VideoToVoicePolicy.mayRetry(result)
}
