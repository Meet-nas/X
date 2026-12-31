package com.x.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID

/** 宿主媒体用途目录的跨进程持有、保留与闲置回收。 */
object HostMediaCache {
    private const val VIDEO = "x-video-to-voice"
    private const val CHAT = "x-chat-moments-forward"
    internal const val RETAIN_MILLIS = 24L * 60 * 60 * 1000
    private val managed = listOf(VIDEO, CHAT)
    private class LockHandle(val file: RandomAccessFile, var users: Int = 0)
    private class HeldLock(val release: () -> Unit)
    private val lockHandles = HashMap<String, LockHandle>()

    private data class Location(val cache: File, val directory: File, val relative: String)
    private data class State(val active: Boolean, val until: Long)

    class Lease private constructor(
            private val location: Location,
            private val handle: RandomAccessFile,
            private val lock: HeldLock
    ) {
        private var released = false

        @Synchronized fun retain(millis: Long) {
            require(millis >= 0)
            check(!released) { "媒体缓存持有已释放" }
            val state = readState(handle) ?: error("媒体缓存持有记录损坏")
            writeState(handle, State(true, maxOf(state.until, deadline(millis))))
        }

        @Synchronized fun release(retainMillis: Long = 0L) {
            require(retainMillis >= 0)
            if (released) return
            try {
                if (retainMillis > 0) retain(retainMillis)
                val previous = readState(handle) ?: error("媒体缓存持有记录损坏")
                val until = previous.until
                writeState(handle, State(false, until))
                if (until <= System.currentTimeMillis()) deleteTree(location.directory)
            } finally {
                released = true
                try { lock.release() } finally { handle.close() }
            }
        }

        companion object {
            internal fun open(directory: File): Lease {
                val location = locate(directory)
                val handle = openHandle(location)
                try {
                    val lock = tryLock(location) ?: error("媒体缓存目录正在使用")
                    try {
                        require(plain(location.directory)) { "媒体缓存路径越界" }
                        val previous = readState(handle)
                        check(handle.length() == 0L || previous != null) { "媒体缓存持有记录损坏" }
                        val until = if (previous?.active == true) maxOf(previous.until, deadline(RETAIN_MILLIS))
                                else previous?.until ?: 0L
                        writeState(handle, State(true, until))
                        check(location.directory.isDirectory || location.directory.mkdirs() || location.directory.isDirectory) {
                            "无法创建媒体缓存目录"
                        }
                        return Lease(location, handle, lock)
                    } catch (failure: Throwable) {
                        lock.release()
                        throw failure
                    }
                } catch (failure: Throwable) {
                    handle.close()
                    throw failure
                }
            }
        }
    }

    fun acquire(directory: File): Lease = Lease.open(directory)

    fun prune(cacheDir: File) = prune(cacheDir, System.currentTimeMillis())

    internal fun prune(cacheDir: File, now: Long) = collect(cacheDir, manual = false, now = now)

    fun clear(cacheDir: File) = clear(cacheDir, System.currentTimeMillis())

    internal fun clear(cacheDir: File, now: Long) = collect(cacheDir, manual = true, now = now)

    private fun collect(cacheDir: File, manual: Boolean, now: Long) {
        candidates(cacheDir).forEach { directory ->
            try {
                val location = locate(directory)
                openHandle(location).use { handle ->
                    val lock = tryLock(location) ?: return@use
                    try {
                        if (!plain(directory) || !directory.isDirectory) return@use
                        val state = readState(handle)
                        if (state == null) {
                            if (handle.length() != 0L) return@use
                            val modified = newestModification(directory)
                            if (modified <= 0 || modified > now || now - modified < RETAIN_MILLIS) return@use
                        } else {
                            if (state.active) {
                                writeState(handle, State(false, maxOf(state.until, add(now, RETAIN_MILLIS))))
                                return@use
                            }
                            if (state.until > now) return@use
                            if (!manual && now - newestModification(directory) < RETAIN_MILLIS && state.until == 0L) return@use
                        }
                        deleteTree(directory)
                    } finally { lock.release() }
                }
            } catch (_: Throwable) { }
        }
    }

    private fun candidates(cacheDir: File): List<File> = managed.flatMap { name ->
        val root = File(cacheDir.canonicalFile, name)
        if (!plain(root)) return@flatMap emptyList()
        root.listFiles().orEmpty().flatMap { child ->
            when {
                !plain(child) || !child.isDirectory -> emptyList()
                uuid(child.name) -> listOf(child)
                name == CHAT && partition(child.name) -> child.listFiles().orEmpty().filter {
                    plain(it) && it.isDirectory && uuid(it.name)
                }
                else -> emptyList()
            }
        }
    }

    private fun locate(directory: File): Location {
        val path = directory.absoluteFile.toPath().normalize().toFile()
        require(uuid(path.name)) { "媒体缓存任务目录必须使用 UUID" }
        val parent = requireNotNull(path.parentFile)
        val root = if (partition(parent.name)) requireNotNull(parent.parentFile) else parent
        require(root.name in managed && (root == parent || root.name == CHAT)) { "不支持的媒体缓存用途目录" }
        val cache = requireNotNull(root.parentFile).canonicalFile
        val relative = if (root == parent) "${root.name}/${path.name}" else "${root.name}/${parent.name}/${path.name}"
        val canonicalPath = File(cache, relative)
        require(plain(canonicalPath)) { "媒体缓存路径越界" }
        return Location(cache, canonicalPath, relative)
    }

    private fun openHandle(location: Location): RandomAccessFile {
        val base = File(requireNotNull(location.cache.parentFile), ".x-host-media-locks-${location.cache.name}")
        check(plain(base) && (base.isDirectory || base.mkdirs() || base.isDirectory)) { "无法创建媒体缓存锁目录" }
        val key = MessageDigest.getInstance("SHA-256").digest(location.relative.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val file = File(base, "$key.state")
        check(plain(file)) { "媒体缓存锁路径越界" }
        return RandomAccessFile(file, "rw")
    }

    private fun tryLock(location: Location): HeldLock? {
        val base = File(requireNotNull(location.cache.parentFile), ".x-host-media-locks-${location.cache.name}")
        val file = File(base, "leases.lock")
        check(plain(file)) { "媒体缓存锁路径越界" }
        val digest = MessageDigest.getInstance("SHA-256").digest(location.relative.toByteArray(Charsets.UTF_8))
        var offset = 0L
        for (index in 0..6) offset = (offset shl 8) or (digest[index].toLong() and 0xff)
        return synchronized(lockHandles) {
            val handle = lockHandles.getOrPut(file.absolutePath) { LockHandle(RandomAccessFile(file, "rw")) }
            fun closeIdle() {
                if (handle.users == 0) {
                    lockHandles.remove(file.absolutePath)
                    handle.file.close()
                }
            }
            val lock = try { handle.file.channel.tryLock(offset, 1L, false) }
            catch (_: java.nio.channels.OverlappingFileLockException) { null }
            catch (failure: Throwable) { closeIdle(); throw failure }
            if (lock == null) {
                closeIdle()
                null
            } else {
                handle.users++
                HeldLock {
                    synchronized(lockHandles) {
                        try { lock.release() }
                        finally { handle.users--; closeIdle() }
                    }
                }
            }
        }
    }

    private fun readState(handle: RandomAccessFile): State? {
        if (handle.length() != 24L) return null
        handle.seek(0)
        if (handle.readLong() != 0x584d454449413031L) return null
        val active = handle.readLong()
        val until = handle.readLong()
        if (active !in 0L..1L || until < 0L) return null
        return State(active == 1L, until)
    }

    private fun writeState(handle: RandomAccessFile, state: State) {
        handle.seek(0)
        handle.writeLong(0x584d454449413031L)
        handle.writeLong(if (state.active) 1L else 0L)
        handle.writeLong(state.until)
        handle.setLength(24L)
        handle.fd.sync()
    }

    private fun uuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    private fun partition(value: String): Boolean = value.startsWith("p_") && value.matches(Regex("p_[A-Za-z0-9_-]+"))
    private fun plain(file: File): Boolean {
        val path = file.absoluteFile.toPath().normalize()
        if (file.canonicalFile != path.toFile()) return false
        var existing = path
        while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.parent ?: return false
        }
        return !Files.isSymbolicLink(existing) && existing.toRealPath() == existing
    }
    private fun deadline(millis: Long): Long = add(System.currentTimeMillis(), millis)
    private fun add(value: Long, millis: Long): Long = if (millis > Long.MAX_VALUE - value) Long.MAX_VALUE else value + millis

    private fun newestModification(file: File): Long {
        if (!plain(file)) return Long.MAX_VALUE
        return maxOf(file.lastModified(), file.listFiles().orEmpty().maxOfOrNull(::newestModification) ?: 0L)
    }

    private fun deleteTree(file: File): Boolean {
        if (!plain(file)) return false
        if (file.isDirectory && file.listFiles()?.map(::deleteTree)?.all { it } != true) return false
        return !file.exists() || file.delete()
    }
}
