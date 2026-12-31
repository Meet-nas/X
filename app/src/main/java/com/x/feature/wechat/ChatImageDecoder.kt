package com.x.feature.wechat

import com.x.feature.wechat.ChatForwardTrace.Detail
import java.io.File
import java.io.IOException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 普通聊天完整图片的宿主格式转换与任务副本校验。 */
internal class ChatImageDecoder(
        private val directory: File,
        private val readable: (File) -> Boolean,
        private val convert: (File, File) -> Unit
) {
    fun prepare(source: File, check: () -> Unit): File {
        check()
        val length = source.length()
        val modified = source.lastModified()
        fun unchanged() {
            if (!source.isFile || source.length() != length || source.lastModified() != modified) {
                throw ChatMediaException(ChatMediaFailure.INCOMPLETE, "图片源文件在读取期间发生变化")
            }
        }
        if (readable(source)) {
            check()
            unchanged()
            return source
        }
        check()
        unchanged()
        if (length <= 0L) format(Detail.IMAGE_INPUT_EMPTY)
        if (length > MAX_BYTES) format(Detail.IMAGE_INPUT_LIMIT)
        var target: File? = null
        var complete = false
        try {
            check()
            unchanged()
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
            val output = File.createTempFile("image-", ".jpg", directory)
            target = output
            check()
            unchanged()
            convert(source, output)
            check()
            unchanged()
            val outputLength = output.length()
            if (!output.isFile || outputLength <= 0L) format(Detail.IMAGE_OUTPUT_EMPTY)
            if (outputLength > MAX_BYTES) format(Detail.IMAGE_OUTPUT_LIMIT)
            val valid = readable(output)
            check()
            unchanged()
            if (!valid) format(Detail.IMAGE_OUTPUT_BOUNDS)
            complete = true
            return output
        } catch (error: Throwable) {
            if (error is ChatMediaException || error is java.util.concurrent.CancellationException ||
                    error is InterruptedException) throw error
            unchanged()
            if (error is IOException) throw ChatMediaException(ChatMediaFailure.PATH, "完整图片任务副本读写失败")
            throw error
        } finally {
            if (!complete) target?.delete()
        }
    }

    private fun format(detail: Detail): Nothing = throw ChatMediaException(ChatMediaFailure.FORMAT,
            "完整图片格式无法读取或超出64MiB转换上限", detail = detail)

    private companion object {
        const val MAX_BYTES = 64 * 1024 * 1024
    }
}

/** 宿主普通图片完整文件转换服务。 */
internal object ChatHostImageDecoder {
    fun convert(method: Method, receiver: Any?, source: File, target: File) {
        if (!Modifier.isPublic(method.modifiers) || Modifier.isStatic(method.modifiers) ||
                method.returnType != Int::class.javaPrimitiveType ||
                !method.parameterTypes.contentEquals(arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType)) ||
                !method.declaringClass.isInstance(receiver)) channel()
        val result = try {
            method.invoke(receiver, source.absolutePath, target.absolutePath, 0) as Int
        } catch (_: Throwable) {
            throw ChatMediaException(ChatMediaFailure.FORMAT, "宿主普通图片转换失败",
                    detail = Detail.IMAGE_HOST_CONVERT_FAILED)
        }
        if (result != 0) throw ChatMediaException(ChatMediaFailure.FORMAT, "宿主未完成普通图片转换",
                detail = Detail.IMAGE_HOST_CONVERT_FAILED)
    }

    private fun channel(): Nothing = throw ChatMediaException(ChatMediaFailure.CHANNEL,
            "宿主普通图片转换接口尚未适配")
}
