package com.x.feature.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvertPolicyTest {
    @Test
    fun imageMagicDistinguishesGifPngJpegWebpAndUnknown() {
        assertEquals(ConvertPolicy.StickerKind.GIF, ConvertPolicy.imageKind("GIF89a?????".toByteArray()))
        assertEquals(ConvertPolicy.StickerKind.GIF, ConvertPolicy.imageKind("GIF87a".toByteArray()))
        assertEquals(ConvertPolicy.StickerKind.PNG, ConvertPolicy.imageKind(byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)))
        assertEquals(ConvertPolicy.StickerKind.JPEG, ConvertPolicy.imageKind(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        val webp = byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
                0x24, 0, 0, 0, 'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte())
        assertEquals(ConvertPolicy.StickerKind.WEBP, ConvertPolicy.imageKind(webp))
        assertEquals(ConvertPolicy.StickerKind.UNKNOWN, ConvertPolicy.imageKind(byteArrayOf(1, 2, 3)))
        assertEquals(ConvertPolicy.StickerKind.UNKNOWN, ConvertPolicy.imageKind(ByteArray(0)))
    }

    @Test
    fun labelsAndBadgesSeparateAnimatedFromStatic() {
        assertEquals("动图", ConvertPolicy.kindLabel(ConvertPolicy.StickerKind.GIF))
        assertEquals("静态表情", ConvertPolicy.kindLabel(ConvertPolicy.StickerKind.WEBP))
        assertEquals("静态表情", ConvertPolicy.kindLabel(ConvertPolicy.StickerKind.PNG))
        assertEquals("GIF", ConvertPolicy.formatLabel(ConvertPolicy.StickerKind.GIF))
        assertEquals("WebP", ConvertPolicy.formatLabel(ConvertPolicy.StickerKind.WEBP))
    }

    @Test
    fun sourceByteLimitsAreBounded() {
        assertTrue(ConvertPolicy.MAX_IMAGE_SOURCE_BYTES in 1..20L * 1024 * 1024)
        assertTrue(ConvertPolicy.MAX_AUDIO_SOURCE_BYTES in 1..100L * 1024 * 1024)
    }

    @Test
    fun fitWithinShrinksWithoutUpscalingAndKeepsAspect() {
        assertEquals(1024 to 512, ConvertPolicy.fitWithin(4000, 2000))
        assertEquals(1024 to 512, ConvertPolicy.fitWithin(4096, 2048))
        assertEquals(512 to 1024, ConvertPolicy.fitWithin(1000, 2000))
        assertEquals(800 to 600, ConvertPolicy.fitWithin(800, 600))
        assertEquals(1024 to 1, ConvertPolicy.fitWithin(100_000, 10))
        assertEquals(1 to 1024, ConvertPolicy.fitWithin(10, 100_000))
        assertTrue(runCatching { ConvertPolicy.fitWithin(0, 10) }.isFailure)
    }

    @Test
    fun durationAndCdnThresholdsMatchSpecification() {
        assertEquals(30_000, ConvertPolicy.displayDurationMs(30_000))
        assertEquals(60_000, ConvertPolicy.displayDurationMs(60_000))
        assertEquals(60_000, ConvertPolicy.displayDurationMs(180_000))
        assertFalse(ConvertPolicy.useCdn(60_000, ConvertPolicy.CDN_MIN_SILK_BYTES - 1))
        assertTrue(ConvertPolicy.useCdn(60_001, 1000))
        assertTrue(ConvertPolicy.useCdn(30_000, ConvertPolicy.CDN_MIN_SILK_BYTES))
        assertFalse(ConvertPolicy.useCdn(30_000, ConvertPolicy.CDN_MIN_SILK_BYTES - 1))
    }

    @Test
    fun previewSliceIsEvenAndCappedAtSixtySeconds() {
        assertEquals(1_920_000, ConvertPolicy.previewPcmByteCount(10_000_000))
        assertEquals(1000, ConvertPolicy.previewPcmByteCount(1001))
        assertEquals(0, ConvertPolicy.previewPcmByteCount(1))
        assertEquals("试听前 60 秒，发送为完整音频", ConvertPolicy.previewHint(60_001))
        assertNull(ConvertPolicy.previewHint(60_000))
    }

    @Test
    fun durationFormattingUsesWholeSeconds() {
        assertEquals("00:00", ConvertPolicy.formatDuration(0))
        assertEquals("00:59", ConvertPolicy.formatDuration(59_999))
        assertEquals("01:00", ConvertPolicy.formatDuration(60_000))
        assertEquals("03:05", ConvertPolicy.formatDuration(185_400))
    }

    @Test
    fun resendAllowedAfterConfirmedQueueOrCleanFailureOnly() {
        val queued = VoiceSendOperation.Result(VoiceSendOperation.Stage.QUEUED)
        assertTrue(ConvertPolicy.maySendAgain(queued))
        val readyFailure = VoiceSendOperation.Result(VoiceSendOperation.Stage.READY, VoiceSendOperation.Recovery.NONE, IllegalStateException("x"))
        assertTrue(ConvertPolicy.maySendAgain(readyFailure))
        val removed = VoiceSendOperation.Result(VoiceSendOperation.Stage.COPY, VoiceSendOperation.Recovery.REMOVED, IllegalStateException("x"))
        assertTrue(ConvertPolicy.maySendAgain(removed))
        val unconfirmed = VoiceSendOperation.Result(VoiceSendOperation.Stage.RECORD, VoiceSendOperation.Recovery.MARKED_FAILED, IllegalStateException("x"))
        assertFalse(ConvertPolicy.maySendAgain(unconfirmed))
        val retained = VoiceSendOperation.Result(VoiceSendOperation.Stage.SUBMIT, VoiceSendOperation.Recovery.RETAINED, IllegalStateException("x"))
        assertFalse(ConvertPolicy.maySendAgain(retained))
    }
}
