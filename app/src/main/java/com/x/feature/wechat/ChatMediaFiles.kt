package com.x.feature.wechat

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.CancellationException

/** 宿主完整媒体路径的 VFS 物化与普通文件回退读取。 */
internal class ChatMediaFiles(private val directory: File, private val input: () -> Method?) {
    fun read(path: String?, name: String, check: () -> Unit): File {
        check()
        if (path.isNullOrBlank()) throw ChatMediaException(ChatMediaFailure.PATH, "宿主尚未提供完整媒体路径")
        val method = input()
        var vfsError: Throwable? = null
        if (method != null) {
            if (!Modifier.isStatic(method.modifiers) || method.parameterTypes.toList() != listOf(String::class.java) ||
                    method.returnType != InputStream::class.java) {
                throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主VFS读取通道结构已变化")
            }
            val target = File(directory, name)
            try {
                copyVfs(method, path, target, check)
                return target
            } catch (error: Throwable) {
                target.delete()
                if (error is CancellationException || error is InterruptedException) throw error
                vfsError = error
            }
        }
        val direct = File(path)
        if (direct.isFile && direct.canRead() && direct.length() > 0L) return direct
        if (method == null) throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主VFS读取通道尚未适配")
        throw ChatMediaException(ChatMediaFailure.PATH, "完整媒体路径无法读取", vfsError)
    }

    private fun copyVfs(method: Method, path: String, target: File, check: () -> Unit) {
        val stream = try {
            method.isAccessible = true
            method.invoke(null, path) as? InputStream ?: throw IOException("empty stream")
        } catch (error: Throwable) {
            throw IOException("vfs open failed", error)
        }
        try {
            stream.use { source ->
                check()
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cache directory")
                if (target.exists() && !target.delete()) throw IOException("stale target")
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        check()
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        size += count
                        if (size > MAX_COPY_BYTES) throw IOException("media size limit")
                        output.write(buffer, 0, count)
                    }
                }
            }
            check()
            if (target.length() <= 0L) throw IOException("empty media")
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    private companion object {
        const val MAX_COPY_BYTES = 2L * 1024L * 1024L * 1024L
    }
}

internal enum class ChatMediaFailure { TYPE, RECORD, IDENTITY, INCOMPLETE, PATH, CHANNEL, FORMAT, TIMEOUT }

internal class ChatMediaException(
        val failure: ChatMediaFailure,
        message: String,
        cause: Throwable? = null,
        override val detail: ChatForwardTrace.Detail? = null
) : IllegalStateException(message, cause), ChatForwardReasoned {
    override val reason: ChatForwardTrace.Reason
        get() = if (failure == ChatMediaFailure.TIMEOUT) ChatForwardTrace.Reason.TIMEOUT else ChatForwardTrace.Reason.MEDIA
}
