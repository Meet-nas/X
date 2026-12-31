package com.x.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class MediaCacheAdminTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun media(cache: File, path: String, bytes: Int): File = File(cache, path).also {
        requireNotNull(it.parentFile).mkdirs()
        it.writeBytes(ByteArray(bytes))
    }

    private fun old(file: File) {
        requireNotNull(file.parentFile).walkBottomUp().forEach { assertTrue(it.setLastModified(1L)) }
    }

    @Test fun `清理媒体目录与闲置托管目录且不碰AI目录`() {
        val cache = temporary.newFolder("cache")
        val apiMedia = media(cache, "x-api-media/download", 5)
        val voice = media(cache, "X_favorite_voice/voice.silk", 7)
        val task = File(cache, "x-video-to-voice/${UUID.randomUUID()}")
        media(cache, "${task.relativeTo(cache).invariantSeparatorsPath}/media", 11)
        old(File(task, "media"))
        media(cache, "x-summary-images/summary", 13)
        media(cache, "x-summary-send/pending", 17)
        media(cache, "x-ai-replies/reply", 19)
        val sns = media(cache, "x_sns_forward/sns", 23)
        val original = media(cache, "host-originals/video", 29)

        MediaCacheAdmin.clear(cache)

        assertFalse(apiMedia.exists())
        assertFalse(voice.exists())
        assertFalse(task.exists())
        assertTrue(File(cache, "x-summary-images/summary").isFile)
        assertTrue(File(cache, "x-summary-send/pending").isFile)
        assertTrue(File(cache, "x-ai-replies/reply").isFile)
        assertTrue(sns.exists())
        assertTrue(original.exists())
    }

    @Test fun `在用与保留期内的托管任务清理时跳过`() {
        val cache = temporary.newFolder("cache")
        val active = File(cache, "x-video-to-voice/${UUID.randomUUID()}")
        val held = HostMediaCache.acquire(active)
        try {
            media(cache, "${active.relativeTo(cache).invariantSeparatorsPath}/preview", 3)
            val retained = File(cache, "x-chat-moments-forward/p_test/${UUID.randomUUID()}")
            HostMediaCache.acquire(retained).also { lease ->
                media(cache, "${retained.relativeTo(cache).invariantSeparatorsPath}/image", 5)
                lease.release(HostMediaCache.RETAIN_MILLIS)
            }
            media(cache, "x-api-media/api", 13)

            MediaCacheAdmin.clear(cache)

            assertTrue(active.isDirectory)
            assertTrue(retained.isDirectory)
            assertFalse(File(cache, "x-api-media").exists())
        } finally { held.release() }
    }
}
