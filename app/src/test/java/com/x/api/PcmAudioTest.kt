package com.x.api

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmAudioTest {
    @Test fun stereoDownmixAndResamplingAreIndependentOfChunkBoundaries() {
        val input = ByteBuffer.allocate(48000 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(48000) { input.putShort(10000); input.putShort(20000) }
        val whole = PcmAudio(48000, 2).apply { append(input.array()) }.finish()
        val chunks = PcmAudio(48000, 2)
        input.array().asList().chunked(997).forEach { chunks.append(it.toByteArray()) }
        assertArrayEquals(whole, chunks.finish())
        assertEquals(16000 * 2, whole.size)
        assertEquals(1000, PcmAudio.duration(whole))
        assertEquals(15000, ByteBuffer.wrap(whole).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
    }

    @Test fun floatInputClampsAndWavPreservesActualPcm() {
        val bytes = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putFloat(2f).putFloat(-2f).putFloat(Float.NaN).array()
        val pcm = PcmAudio(16000, 1, true).apply { append(bytes) }.finish()
        assertEquals(32767, ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        val wav = PcmAudio.wav(pcm)
        assertEquals("RIFF", String(wav, 0, 4))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test fun incompleteSamplesAndOverlongAudioAreRejected() {
        assertTrue(runCatching { PcmAudio(16000, 1).apply { append(byteArrayOf(1)) }.finish() }.isFailure)
        assertTrue(runCatching { PcmAudio(16000, 1).append(ByteArray(16000 * 60 * 2 + 2)) }.isFailure)
    }

    @Test fun exactlySixtySecondsArePreservedAndExtraSampleIsRejected() {
        val input = ByteArray(16000 * 60 * 2)
        val audio = PcmAudio(16000, 1).apply { append(input) }
        assertArrayEquals(input, audio.finish())
        assertEquals(60_000, PcmAudio.duration(audio.finish()))
        val failure = runCatching { audio.append(byteArrayOf(0, 0)) }.exceptionOrNull()
        assertEquals("音轨超过 60 秒，暂不支持转换", failure?.message)
    }

    @Test fun upsamplingPreservesFinalSampleAndFinishIsRepeatable() {
        val audio = PcmAudio(8000, 1).apply { append(byteArrayOf(0x34, 0x12)) }
        val expected = byteArrayOf(0x34, 0x12, 0x34, 0x12)
        assertArrayEquals(expected, audio.finish())
        assertArrayEquals(expected, audio.finish())
    }

    @Test fun resamplingPreservesExactlySixtySecondsAtDifferentInputRates() {
        for (rate in listOf(8000, 11025, 44100, 48000, 192000)) {
            val audio = PcmAudio(rate, 1)
            val second = ByteArray(rate * 2)
            repeat(60) { audio.append(second) }
            assertEquals("rate=$rate", 16000 * 60 * 2, audio.finish().size)
            assertEquals("rate=$rate", 60_000, PcmAudio.duration(audio.finish()))
            assertEquals("rate=$rate", "音轨超过 60 秒，暂不支持转换",
                    runCatching { audio.append(byteArrayOf(0, 0)) }.exceptionOrNull()?.message)
        }
    }

    @Test fun silkFrameValidationRejectsTruncationAndRecognizesWechatHeader() {
        val good = byteArrayOf(2) + "#!SILK_V3".toByteArray() + byteArrayOf(3, 0, 7, 8, 9, 2, 0, 1, 2)
        assertEquals(2, SilkAudio.frames(good))
        assertTrue(runCatching { SilkAudio.frames(good.dropLast(1).toByteArray()) }.isFailure)
        assertTrue(runCatching { SilkAudio.frames("#!SILK_V3".toByteArray()) }.isFailure)
    }
}
