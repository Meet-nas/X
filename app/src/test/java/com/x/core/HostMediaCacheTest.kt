package com.x.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit

class HostMediaCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun cache(): File = temporary.newFolder("cache")
    private fun task(cache: File, root: String = "x-video-to-voice", partition: String = ""): File =
            File(cache, "$root/${if (partition.isEmpty()) "" else "$partition/"}${UUID.randomUUID()}")
    private fun content(directory: File, bytes: Int = 7) {
        directory.mkdirs()
        File(directory, "media").writeBytes(ByteArray(bytes))
    }
    private fun old(directory: File, at: Long) {
        directory.walkBottomUp().forEach { assertTrue(it.setLastModified(at)) }
    }
    private fun state(cache: File): File = File(cache.parentFile, ".x-host-media-locks-${cache.name}")
            .listFiles()!!.single { it.extension == "state" }

    @Test fun `独立进程持有可抵御多次清理且杀进程后仍保守一天`() {
        val cache = cache()
        val directory = task(cache)
        val ready = File(temporary.root, "ready")
        val executable = File(System.getProperty("java.home"), "bin/java.exe").takeIf { it.exists() }
                ?: File(System.getProperty("java.home"), "bin/java")
        val classpath = listOf(HostMediaCache::class.java, HostMediaCacheProcessProbe::class.java, Unit::class.java)
                .map { type ->
                    val source = requireNotNull(type.protectionDomain?.codeSource)
                    File(source.location.toURI()).absolutePath
                }
                .distinct().joinToString(File.pathSeparator)
        val process = ProcessBuilder(executable.absolutePath, "-cp", classpath,
                HostMediaCacheProcessProbe::class.java.name, directory.absolutePath, ready.absolutePath)
                .redirectErrorStream(true).redirectOutput(File(temporary.root, "child.log")).start()
        try {
            val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!ready.exists() && process.isAlive && System.nanoTime() < limit) Thread.sleep(10)
            assertTrue("媒体缓存独立进程未就绪", ready.exists())
            repeat(3) {
                assertThrows(IllegalStateException::class.java) { HostMediaCache.acquire(directory) }
                HostMediaCache.clear(cache)
                HostMediaCache.prune(cache)
            }
            assertEquals(9L, File(directory, "media").length())
            process.destroyForcibly()
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            val restart = System.currentTimeMillis()
            HostMediaCache.clear(cache, restart)
            HostMediaCache.clear(cache, restart + HostMediaCache.RETAIN_MILLIS - 1)
            assertTrue(directory.exists())
            HostMediaCache.prune(cache, restart + HostMediaCache.RETAIN_MILLIS + 1)
            assertFalse(directory.exists())
        } finally {
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
    }

    @Test fun `acquire创建目录并让其他句柄清理与重复持有互斥`() {
        val cache = cache()
        val directory = task(cache)
        val lease = HostMediaCache.acquire(directory)
        try {
            assertTrue(directory.isDirectory)
            content(directory)
            old(directory, 1L)
            assertThrows(IllegalStateException::class.java) { HostMediaCache.acquire(directory) }
            repeat(3) { HostMediaCache.clear(cache); HostMediaCache.prune(cache) }
            assertTrue(directory.isDirectory)
        } finally { lease.release() }
        assertFalse(directory.exists())
        lease.release(HostMediaCache.RETAIN_MILLIS)
        assertFalse(directory.exists())
    }

    @Test fun `不同任务独立释放不撤销另一个任务的文件锁`() {
        val cache = cache()
        val first = task(cache)
        val second = task(cache, "x-chat-moments-forward", "p_test")
        val lease = HostMediaCache.acquire(first)
        try {
            val other = HostMediaCache.acquire(second)
            other.release()
            content(first)
            old(first, 1L)
            HostMediaCache.clear(cache)
            assertTrue(first.exists())
            assertFalse(second.exists())
        } finally { lease.release() }
    }

    @Test fun `retain取最大持久期限且release零与手清不会缩短`() {
        val cache = cache()
        val directory = task(cache)
        val lease = HostMediaCache.acquire(directory)
        content(directory)
        lease.retain(HostMediaCache.RETAIN_MILLIS)
        val record = state(cache)
        val deadline = RandomAccessFile(record, "r").use { it.seek(16); it.readLong() }
        lease.retain(1L)
        lease.release()
        assertEquals(deadline, RandomAccessFile(record, "r").use { it.seek(16); it.readLong() })
        old(directory, 1L)
        HostMediaCache.clear(cache, deadline - 1)
        HostMediaCache.prune(cache, deadline - 1)
        assertTrue(directory.exists())
        HostMediaCache.prune(cache, deadline + 1)
        assertFalse(directory.exists())
        assertTrue(record.exists())
        assertTrue(File(record.parentFile, "leases.lock").exists())
    }

    @Test fun `release可直接持久化交接保留期限并在重新持有后保持`() {
        val cache = cache()
        val directory = task(cache, "x-chat-moments-forward")
        HostMediaCache.acquire(directory).release(HostMediaCache.RETAIN_MILLIS)
        HostMediaCache.acquire(directory).release()
        HostMediaCache.clear(cache)
        assertTrue(directory.exists())
    }

    @Test fun `进程异常解锁的active残留首次观察后仍保守一天`() {
        val cache = cache()
        val directory = task(cache)
        HostMediaCache.acquire(directory).release(HostMediaCache.RETAIN_MILLIS)
        content(directory)
        old(directory, 1L)
        RandomAccessFile(state(cache), "rw").use {
            it.seek(8); it.writeLong(1L); it.writeLong(0L); it.fd.sync()
        }
        val restart = System.currentTimeMillis() + HostMediaCache.RETAIN_MILLIS * 3
        HostMediaCache.prune(cache, restart)
        HostMediaCache.clear(cache, restart + HostMediaCache.RETAIN_MILLIS - 1)
        assertTrue(directory.exists())
        HostMediaCache.prune(cache, restart + HostMediaCache.RETAIN_MILLIS + 1)
        assertFalse(directory.exists())
    }

    @Test fun `旧目录按最新后代mtime过期而非仅顶层mtime`() {
        val cache = cache()
        val stale = task(cache, "x-chat-moments-forward", "p_legacy")
        val recent = task(cache)
        content(stale)
        content(recent)
        old(stale, 1L)
        assertTrue(recent.setLastModified(1L))
        HostMediaCache.clear(cache)
        assertFalse(stale.exists())
        assertTrue(recent.exists())
        assertTrue(requireNotNull(stale.parentFile).isDirectory)
    }

    @Test fun `清理只含两用途托管目录且不碰SNS原件或未知分区`() {
        val cache = cache()
        val first = task(cache)
        val second = task(cache, "x-chat-moments-forward", "p_old")
        content(first, 3)
        content(second, 5)
        val sns = File(cache, "x_sns_forward/legacy")
        val original = File(cache, "host-originals/video")
        val unknown = File(cache, "x-chat-moments-forward/unknown/nested")
        content(sns, 11)
        content(original, 13)
        content(unknown, 17)
        old(cache, 1L)
        HostMediaCache.clear(cache)
        assertFalse(first.exists())
        assertFalse(second.exists())
        assertTrue(sns.exists())
        assertTrue(original.exists())
        assertTrue(unknown.exists())
        assertThrows(IllegalArgumentException::class.java) { HostMediaCache.acquire(original) }
        assertThrows(IllegalArgumentException::class.java) {
            HostMediaCache.acquire(File(cache, "host-originals/${UUID.randomUUID()}"))
        }
    }

    @Test fun `任务内越界符号链接不跟随删除且不触碰宿主文件`() {
        val cache = cache()
        val original = temporary.newFolder("original")
        File(original, "host").writeBytes(ByteArray(19))
        val directory = task(cache)
        content(directory, 3)
        val link = File(directory, "external").toPath()
        try { Files.createSymbolicLink(link, original.toPath()) }
        catch (_: java.nio.file.FileSystemException) { return }
        catch (_: UnsupportedOperationException) { return }
        try {
            assertEquals(3L, File(directory, "media").length())
            assertTrue(directory.setLastModified(1L))
            assertTrue(File(directory, "media").setLastModified(1L))
            HostMediaCache.clear(cache)
            assertTrue(File(original, "host").exists())
            val partition = File(cache, "x-chat-moments-forward/p_escape")
            requireNotNull(partition.parentFile).mkdirs()
            Files.createSymbolicLink(partition.toPath(), original.toPath())
            try {
                assertThrows(IllegalArgumentException::class.java) {
                    HostMediaCache.acquire(File(partition, UUID.randomUUID().toString()))
                }
            } finally { Files.deleteIfExists(partition.toPath()) }
        } finally { Files.deleteIfExists(link) }
    }
}

object HostMediaCacheProcessProbe {
    @JvmStatic fun main(args: Array<String>) {
        val directory = File(args[0])
        val lease = HostMediaCache.acquire(directory)
        try {
            File(directory, "media").writeBytes(ByteArray(9))
            File(args[1]).writeText("ready")
            Thread.sleep(60_000)
        } finally { lease.release() }
    }
}
