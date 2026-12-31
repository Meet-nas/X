package com.x.feature.wechat

import com.x.core.HostMediaCache
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VideoToVoiceTaskScopeTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `实际媒体持有贯穿worker与试听结果直至关闭后清理`() {
        val cache = temporary.newFolder("cache")
        val directory = File(cache, "x-video-to-voice/${UUID.randomUUID()}")
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        var lease: HostMediaCache.Lease? = null
        val scope = VideoToVoiceTaskScope({ it() }, {
            try { lease?.release() } finally { cleaned.countDown() }
        })
        try {
            scope.submit(block = {
                lease = HostMediaCache.acquire(directory)
                File(directory, "preview").writeBytes(ByteArray(5))
                directory.walkBottomUp().forEach { file -> assertTrue(file.setLastModified(1L)) }
                started.countDown()
                assertTrue(finish.await(3, TimeUnit.SECONDS))
                1
            }, callback = { assertEquals(1, it.getOrThrow()); delivered.countDown() })
            assertTrue(started.await(2, TimeUnit.SECONDS))
            HostMediaCache.clear(cache)
            assertTrue(directory.exists())
            finish.countDown()
            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            HostMediaCache.clear(cache)
            HostMediaCache.prune(cache)
            assertEquals(5L, File(directory, "preview").length())
            scope.close()
            assertTrue(cleaned.await(2, TimeUnit.SECONDS))
            assertFalse(directory.exists())
        } finally { finish.countDown(); scope.close(); cleaned.await(3, TimeUnit.SECONDS) }
    }
    @Test fun `关闭仅失效任务而且必须等工作结束后清理`() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        val cleanCount = AtomicInteger()
        val callbacks = AtomicInteger()
        val scope = VideoToVoiceTaskScope({ it() }, { cleanCount.incrementAndGet(); cleaned.countDown() })
        try {
            scope.submit(block = { ticket ->
                started.countDown()
                assertTrue(finish.await(3, TimeUnit.SECONDS))
                ticket.check()
            }, callback = { callbacks.incrementAndGet() })
            assertTrue(started.await(2, TimeUnit.SECONDS))
            scope.close()
            scope.close()
            assertFalse(cleaned.await(30, TimeUnit.MILLISECONDS))
            assertTrue(runCatching { scope.submit({ 1 }, {}) }.isFailure)
            finish.countDown()
            assertTrue(cleaned.await(2, TimeUnit.SECONDS))
            assertEquals(1, cleanCount.get())
            assertEquals(0, callbacks.get())
        } finally { finish.countDown(); scope.close() }
    }

    @Test fun `重复提交拒绝而不取消正在运行的任务`() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val result = AtomicInteger()
        val scope = VideoToVoiceTaskScope({ it() }, {})
        try {
            scope.submit(block = { ticket ->
                started.countDown()
                assertTrue(finish.await(3, TimeUnit.SECONDS))
                ticket.check()
                7
            }, callback = { response -> result.set(response.getOrThrow()); delivered.countDown() })
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(runCatching { scope.submit({ 99 }, {}) }.isFailure)
            finish.countDown()
            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            assertEquals(7, result.get())
        } finally { finish.countDown(); scope.close() }
    }

    @Test fun `下一项操作隔离前一项已排队的结果和进度`() {
        val pending = ConcurrentLinkedQueue<() -> Unit>()
        val posted = CountDownLatch(2)
        val nextPosted = CountDownLatch(1)
        val calls = mutableListOf<Int>()
        val scope = VideoToVoiceTaskScope({ action ->
            pending.add(action)
            if (posted.count > 0) posted.countDown() else nextPosted.countDown()
        }, {})
        try {
            scope.submit(block = { ticket -> ticket.post { calls.add(-1) }; 1 }, callback = { calls.add(it.getOrThrow()) })
            assertTrue(posted.await(2, TimeUnit.SECONDS))
            scope.submit(block = { 2 }, callback = { calls.add(it.getOrThrow()) })
            assertTrue(nextPosted.await(2, TimeUnit.SECONDS))
            while (true) (pending.poll() ?: break).invoke()
            assertEquals(listOf(2), calls)
        } finally { scope.close() }
    }

    @Test fun `工作结束但回调尚未派发时取消仍屏蔽进度和结果`() {
        val pending = ConcurrentLinkedQueue<() -> Unit>()
        val posted = CountDownLatch(2)
        val calls = AtomicInteger()
        val scope = VideoToVoiceTaskScope({ action -> pending.add(action); posted.countDown() }, {})
        try {
            val call = scope.submit(block = { ticket -> ticket.post { calls.incrementAndGet() }; 1 },
                    callback = { calls.incrementAndGet() })
            assertTrue(posted.await(2, TimeUnit.SECONDS))
            call.cancel()
            while (true) (pending.poll() ?: break).invoke()
            assertEquals(0, calls.get())
        } finally { scope.close() }
    }

    @Test fun `旧任务迟到的取消不会作废新的发送任务`() {
        val pending = ConcurrentLinkedQueue<() -> Unit>()
        val posted = CountDownLatch(1)
        val nextPosted = CountDownLatch(1)
        val calls = mutableListOf<Int>()
        val scope = VideoToVoiceTaskScope({ action ->
            pending.add(action)
            if (posted.count > 0) posted.countDown() else nextPosted.countDown()
        }, {})
        try {
            val previous = scope.submit(block = { 1 }, callback = { calls.add(it.getOrThrow()) })
            assertTrue(posted.await(2, TimeUnit.SECONDS))
            scope.submit(block = { 2 }, callback = { calls.add(it.getOrThrow()) })
            previous.cancel()
            assertTrue(nextPosted.await(2, TimeUnit.SECONDS))
            while (true) (pending.poll() ?: break).invoke()
            assertEquals(listOf(2), calls)
        } finally { scope.close() }
    }

    @Test fun `尚未启动即取消也会越过工作体并最终清理`() {
        val worker = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        val calls = AtomicInteger()
        worker.execute { release.await(3, TimeUnit.SECONDS) }
        val scope = VideoToVoiceTaskScope({ it() }, { cleaned.countDown() }, worker)
        try {
            val call = scope.submit(block = { calls.incrementAndGet() }, callback = { calls.incrementAndGet() })
            call.cancel()
            scope.close()
            release.countDown()
            assertTrue(cleaned.await(2, TimeUnit.SECONDS))
            assertEquals(0, calls.get())
        } finally { release.countDown(); scope.close() }
    }

    @Test fun `队列接管后关闭不打断工作体且清理仍排在其后`() {
        val submitted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        val hostCalls = AtomicInteger()
        val scope = VideoToVoiceTaskScope({ it() }, { cleaned.countDown() })
        try {
            scope.submit(block = {
                hostCalls.incrementAndGet()
                submitted.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
                "已交给微信"
            }, callback = { fail("关闭会话不得回写结果") })
            assertTrue(submitted.await(2, TimeUnit.SECONDS))
            scope.close()
            assertFalse(cleaned.await(30, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(cleaned.await(2, TimeUnit.SECONDS))
            assertEquals(1, hostCalls.get())
        } finally { release.countDown(); scope.close() }
    }
}
