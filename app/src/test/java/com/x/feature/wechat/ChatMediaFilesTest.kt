package com.x.feature.wechat

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatMediaFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `VFS不可用时回退完整普通文件`() {
        val source = temporary.newFile("source.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        var requestedVfs = false
        val files = ChatMediaFiles(temporary.newFolder()) { requestedVfs = true; null }
        assertEquals(source, files.read(source.absolutePath, "copy.bin") {})
        assertTrue(requestedVfs)
    }

    @Test fun `磁盘存在存根文件时优先用VFS物化真实内容`() {
        Vfs.closed = false
        val stub = temporary.newFile("stub.ref").apply { writeBytes(ByteArray(36) { 1 }) }
        val directory = temporary.newFolder()
        val files = ChatMediaFiles(directory) { Vfs::class.java.getDeclaredMethod("open", String::class.java) }
        val result = files.read(stub.absolutePath, "copy.bin") {}
        assertEquals(File(directory, "copy.bin"), result)
        assertArrayEquals(byteArrayOf(7, 8, 9), result.readBytes())
        assertEquals(36, stub.length().toInt())
    }

    @Test fun `VFS读取失败时回退可读普通文件`() {
        val source = temporary.newFile("plain.bin").apply { writeBytes(byteArrayOf(4, 5)) }
        val files = ChatMediaFiles(temporary.newFolder()) { Vfs::class.java.getDeclaredMethod("unreadable", String::class.java) }
        assertEquals(source, files.read(source.absolutePath, "copy.bin") {})
    }

    @Test fun `只读取给定宿主VFS路径并物化本次任务副本`() {
        Vfs.closed = false
        val directory = temporary.newFolder()
        val files = ChatMediaFiles(directory) { Vfs::class.java.getDeclaredMethod("open", String::class.java) }
        val result = files.read("wcf://message/full", "source.bin") {}
        assertEquals(File(directory, "source.bin"), result)
        assertArrayEquals(byteArrayOf(7, 8, 9), result.readBytes())
        assertEquals("wcf://message/full", Vfs.path)
        assertTrue(Vfs.closed)
    }

    @Test fun `取消VFS物化关闭输入并删除部分副本`() {
        Vfs.closed = false
        val directory = temporary.newFolder()
        val files = ChatMediaFiles(directory) { Vfs::class.java.getDeclaredMethod("open", String::class.java) }
        var checks = 0
        val error = runCatching {
            files.read("wcf://message/full", "partial.bin") {
                checks++
                if (checks >= 4) throw CancellationException("canceled")
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertTrue(Vfs.closed)
        assertFalse(File(directory, "partial.bin").exists())
    }

    @Test fun `通道缺失和路径不可读分别报告且不枚举其他目录`() {
        val directory = temporary.newFolder()
        val missing = runCatching { ChatMediaFiles(directory) { null }.read("wcf://message/full", "missing.bin") {} }.exceptionOrNull()
        assertEquals(ChatMediaFailure.CHANNEL, (missing as ChatMediaException).failure)
        val unreadable = runCatching {
            ChatMediaFiles(directory) { Vfs::class.java.getDeclaredMethod("unreadable", String::class.java) }
                    .read("wcf://message/full", "missing.bin") {}
        }.exceptionOrNull()
        assertEquals(ChatMediaFailure.PATH, (unreadable as ChatMediaException).failure)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `媒体细分原因通过异常契约传递且不改变失败类别`() {
        val cause = IllegalArgumentException("private source")
        val detail = ChatForwardTrace.Detail.IMAGE_XML_PARSE
        val error = ChatMediaException(ChatMediaFailure.TYPE, "图片元数据无法解析", cause, detail)
        assertEquals(ChatMediaFailure.TYPE, error.failure)
        assertSame(cause, error.cause)
        val reasoned: ChatForwardReasoned = error
        assertEquals(ChatForwardTrace.Reason.MEDIA, reasoned.reason)
        assertEquals(detail, reasoned.detail)
        assertEquals(ChatForwardTrace.Reason.MEDIA, ChatForwardTrace.reasonOf(error))
        assertEquals(ChatForwardTrace.Reason.MEDIA, ChatForwardTrace.reasonOf(IllegalStateException(error)))
        assertNull(ChatMediaException(ChatMediaFailure.FORMAT, "完整图片格式无法读取").detail)
        assertEquals(ChatForwardTrace.Reason.TIMEOUT,
                ChatForwardTrace.reasonOf(ChatMediaException(ChatMediaFailure.TIMEOUT, "准备超时")))
    }

    object Vfs {
        var path = ""
        var closed = false
        @JvmStatic fun open(value: String): InputStream {
            path = value
            return object : ByteArrayInputStream(byteArrayOf(7, 8, 9)) {
                override fun close() { closed = true; super.close() }
            }
        }
        @JvmStatic fun unreadable(value: String): InputStream = throw IllegalArgumentException(value)
    }
}
