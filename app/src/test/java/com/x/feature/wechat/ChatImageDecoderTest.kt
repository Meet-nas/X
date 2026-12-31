package com.x.feature.wechat

import com.x.feature.wechat.ChatForwardTrace.Detail
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatImageDecoderTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var host: FileHost

    @Before fun resetHost() {
        host = FileHost()
    }

    @Test fun `普通可读图片原样返回且不调用宿主或创建目录`() {
        val source = source()
        val original = source.readBytes()
        val modified = source.lastModified()
        val directory = File(temporary.root, "unused")
        val decoder = ChatImageDecoder(directory, { assertSame(source, it); true }) { _, _ -> error("unexpected conversion") }
        assertSame(source, decoder.prepare(source) {})
        assertFalse(directory.exists())
        assertArrayEquals(original, source.readBytes())
        assertEquals(modified, source.lastModified())
    }

    @Test fun `系统可读文件不受仅针对格式转换的64MiB限额影响`() {
        val source = source(LIMIT.toLong() + 1L)
        assertSame(source, ChatImageDecoder(temporary.newFolder(), { true }) { _, _ ->
            error("unexpected conversion")
        }.prepare(source) {})
    }

    @Test fun `宿主文件服务按完整路径与标准场景写随机任务副本且不改源文件`() {
        val source = source()
        val original = source.readBytes()
        val modified = source.lastModified()
        val directory = temporary.newFolder()
        val observed = ArrayList<File>()
        val decoder = decoder(directory) { file ->
            observed += file
            file != source && file.readBytes().contentEquals(host.payload)
        }
        val first = decoder.prepare(source) {}
        val second = decoder.prepare(source) {}
        assertNotEquals(first, second)
        assertEquals(listOf(source, first, source, second), observed)
        assertEquals(directory, first.parentFile)
        assertTrue(first.name.startsWith("image-"))
        assertTrue(first.name.endsWith(".jpg"))
        assertArrayEquals(host.payload, first.readBytes())
        assertEquals(source.absolutePath, host.sourcePath)
        assertEquals(second.absolutePath, host.targetPath)
        assertEquals(0, host.scene)
        assertEquals(2, host.calls)
        assertArrayEquals(original, source.readBytes())
        assertEquals(modified, source.lastModified())
        assertNotEquals(source.length(), first.length())
    }

    @Test fun `文件转换服务要求public实例精确路径参数和int返回类型且接收者匹配`() {
        val source = source()
        for (receiver in listOf(WrongConvertParameter(), WrongConvertReturn(), PrivateConvert(), StaticConvert)) {
            val method = receiver.javaClass.declaredMethods.single { it.name == "convert" }
            failure(ChatMediaFailure.CHANNEL) {
                ChatHostImageDecoder.convert(method, receiver, source, temporary.newFile())
            }
        }
        val method = host.javaClass.getDeclaredMethod("convert", String::class.java, String::class.java, Int::class.javaPrimitiveType)
        for (receiver in listOf(null, Any())) {
            failure(ChatMediaFailure.CHANNEL) {
                ChatHostImageDecoder.convert(method, receiver, source, temporary.newFile())
            }
        }
    }

    @Test fun `转换异常使用固定详情且不暴露原文`() {
        val source = source()
        val directory = temporary.newFolder()
        host.failure = true
        failure(ChatMediaFailure.FORMAT, Detail.IMAGE_HOST_CONVERT_FAILED) {
            decoder(directory) { false }.prepare(source) {}
        }
        assertEquals(1, host.calls)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `宿主非零结果不当成功即便留下可读副本也清理`() {
        val source = source()
        for (result in listOf(-10, -1, 1)) {
            host.result = result
            val directory = temporary.newFolder()
            failure(ChatMediaFailure.FORMAT, Detail.IMAGE_HOST_CONVERT_FAILED) {
                decoder(directory) { it != source }.prepare(source) {}
            }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun `宿主成功但输出空或不可读仍拒绝且不删已有任务文件`() {
        val source = source()
        for ((payload, detail) in listOf(byteArrayOf() to Detail.IMAGE_OUTPUT_EMPTY,
                byteArrayOf(4, 5) to Detail.IMAGE_OUTPUT_BOUNDS)) {
            host.payload = payload
            val directory = temporary.newFolder()
            val existing = File(directory, "existing.jpg").apply { writeBytes(byteArrayOf(7)) }
            failure(ChatMediaFailure.FORMAT, detail) {
                decoder(directory) { false }.prepare(source) {}
            }
            assertEquals(listOf(existing), directory.listFiles().orEmpty().toList())
            assertArrayEquals(byteArrayOf(7), existing.readBytes())
        }
    }

    @Test fun `宿主成功但没有生成输出不冒作完整图片`() {
        val source = source()
        val directory = temporary.newFolder()
        failure(ChatMediaFailure.FORMAT, Detail.IMAGE_OUTPUT_EMPTY) {
            ChatImageDecoder(directory, { false }) { _, output -> assertTrue(output.delete()) }.prepare(source) {}
        }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `转换前取消不提交宿主且不生成副本`() {
        val source = source()
        val directory = temporary.newFolder()
        val canceled = CancellationException("canceled")
        var checks = 0
        val error = runCatching {
            decoder(directory) { false }.prepare(source) { if (++checks == 1) throw canceled }
        }.exceptionOrNull()
        assertSame(canceled, error)
        assertEquals(0, host.calls)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `宿主返回后发现取消删除本次副本但不改源或已有文件`() {
        val source = source()
        val directory = temporary.newFolder()
        val existing = File(directory, "keep.jpg").apply { writeBytes(byteArrayOf(8)) }
        val canceled = CancellationException("canceled")
        var returned = false
        val error = runCatching {
            ChatImageDecoder(directory, { false }) { _, output ->
                output.writeBytes(byteArrayOf(9))
                returned = true
            }.prepare(source) { if (returned) throw canceled }
        }.exceptionOrNull()
        assertSame(canceled, error)
        assertEquals(listOf(existing), directory.listFiles().orEmpty().toList())
        assertArrayEquals(byteArrayOf(1, 2, 3), source.readBytes())
    }

    @Test fun `结果验证后取消仍删除本次完整副本`() {
        val source = source()
        val directory = temporary.newFolder()
        val canceled = CancellationException("canceled")
        var validated = false
        val error = runCatching {
            decoder(directory) { if (it == source) false else { validated = true; true } }
                    .prepare(source) { if (validated) throw canceled }
        }.exceptionOrNull()
        assertSame(canceled, error)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `宿主转换期间源长度或mtime变化拒绝并清理输出`() {
        for (timestampOnly in listOf(false, true)) {
            val source = source()
            val directory = temporary.newFolder()
            failure(ChatMediaFailure.INCOMPLETE) {
                ChatImageDecoder(directory, { false }) { _, output ->
                    if (timestampOnly) assertTrue(source.setLastModified(source.lastModified() + 60_000L))
                    else source.appendBytes(byteArrayOf(4))
                    output.writeBytes(byteArrayOf(9))
                }.prepare(source) {}
            }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun `验证输出期间源文件变化拒绝并清理本次输出`() {
        val source = source()
        val directory = temporary.newFolder()
        failure(ChatMediaFailure.INCOMPLETE) {
            decoder(directory) { if (it == source) false else { source.appendBytes(byteArrayOf(4)); true } }
                    .prepare(source) {}
        }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `输出验证异常仍清理本次副本`() {
        val source = source()
        val directory = temporary.newFolder()
        val invalid = IllegalStateException("invalid bounds")
        val error = runCatching {
            decoder(directory) { if (it == source) false else throw invalid }.prepare(source) {}
        }.exceptionOrNull()
        assertSame(invalid, error)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `空输入及转换输入超限在分配前拒绝`() {
        for ((size, detail) in listOf(0L to Detail.IMAGE_INPUT_EMPTY, LIMIT.toLong() + 1L to Detail.IMAGE_INPUT_LIMIT)) {
            val source = source(size)
            val directory = temporary.newFolder()
            failure(ChatMediaFailure.FORMAT, detail) { decoder(directory) { false }.prepare(source) {} }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
        assertEquals(0, host.calls)
    }

    @Test fun `超过64MiB输出在bounds前拒绝且清理`() {
        val source = source()
        val directory = temporary.newFolder()
        var outputChecked = false
        failure(ChatMediaFailure.FORMAT, Detail.IMAGE_OUTPUT_LIMIT) {
            ChatImageDecoder(directory, { if (it != source) outputChecked = true; false }) { _, output ->
                RandomAccessFile(output, "rw").use { it.setLength(LIMIT.toLong() + 1L) }
            }.prepare(source) {}
        }
        assertFalse(outputChecked)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun `任务目录不可写或副本IO失败报告PATH且不改源文件`() {
        val source = source()
        val fileAsDirectory = temporary.newFile().apply { writeBytes(byteArrayOf(6)) }
        failure(ChatMediaFailure.PATH) { decoder(fileAsDirectory) { false }.prepare(source) {} }
        assertArrayEquals(byteArrayOf(6), fileAsDirectory.readBytes())
        val directory = temporary.newFolder()
        failure(ChatMediaFailure.PATH) {
            ChatImageDecoder(directory, { false }) { _, output ->
                output.writeBytes(byteArrayOf(8))
                throw java.io.IOException("private input")
            }.prepare(source) {}
        }
        assertTrue(directory.listFiles().orEmpty().isEmpty())
        assertArrayEquals(byteArrayOf(1, 2, 3), source.readBytes())
    }

    private fun source(size: Long = 3L): File = temporary.newFile().apply {
        if (size == 3L) writeBytes(byteArrayOf(1, 2, 3)) else RandomAccessFile(this, "rw").use { it.setLength(size) }
    }

    private fun decoder(directory: File, readable: (File) -> Boolean) =
            ChatImageDecoder(directory, readable) { source, output ->
                val method = host.javaClass.getDeclaredMethod("convert", String::class.java, String::class.java, Int::class.javaPrimitiveType)
                ChatHostImageDecoder.convert(method, host, source, output)
            }

    private fun failure(expected: ChatMediaFailure, detail: Detail? = null, block: () -> Unit): ChatMediaException {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("expected $expected", error is ChatMediaException)
        return (error as ChatMediaException).also {
            assertEquals(expected, it.failure)
            assertEquals(detail, it.detail)
            assertNull(it.cause)
            assertFalse(it.toString().contains("private input"))
        }
    }

    class FileHost {
        var calls = 0
        var scene = -1
        var sourcePath: String? = null
        var targetPath: String? = null
        var failure = false
        var result = 0
        var payload = byteArrayOf(9, 8, 7, 6, 5)
        fun convert(source: String, target: String, scene: Int): Int {
            calls++
            sourcePath = source
            targetPath = target
            this.scene = scene
            if (failure) error("private input")
            File(target).writeBytes(payload)
            return result
        }
    }

    class WrongConvertParameter { fun convert(source: String, target: String, scene: Long): Int = source.length + target.length + scene.toInt() }
    class WrongConvertReturn { fun convert(source: String, target: String, scene: Int): String = source + target + scene }
    class PrivateConvert { private fun convert(source: String, target: String, scene: Int): Int = source.length + target.length + scene }
    object StaticConvert { @JvmStatic fun convert(source: String, target: String, scene: Int): Int = source.length + target.length + scene }

    private companion object {
        const val LIMIT = 64 * 1024 * 1024
    }
}
