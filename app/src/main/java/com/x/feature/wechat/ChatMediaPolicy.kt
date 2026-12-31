package com.x.feature.wechat

import com.x.feature.wechat.ChatForwardTrace.Detail
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory

/** 聊天媒体的完整性与实况配对判定。 */
internal object ChatMediaPolicy {
    fun plainImageType(type: Int): Boolean = type == 3

    fun imagePlanRejection(content: String, parser: () -> SAXParser = ::imageParser): Detail? =
            if (content.trimStart().startsWith("<")) imageXmlResult(content, requireImage = true, parser = parser).detail else null

    fun imageMetadataRejection(content: String, extra: String?, allowLive: Boolean = false,
            parser: () -> SAXParser = ::imageParser): Detail? {
        val main = imageXmlResult(content, requireImage = true, parser = parser)
        main.detail?.let { return it }
        if (main.liveSpec != null && !allowLive) return Detail.IMAGE_LIVE_NUMBER
        if (extra.isNullOrBlank() || !extra.trimStart().startsWith("<")) return null
        val extraResult = imageXmlResult(extra, requireImage = false, parser = parser)
        extraResult.detail?.let { return it }
        return if (extraResult.liveSpec != null && !allowLive) Detail.IMAGE_LIVE_NUMBER else null
    }

    fun imageRejectionMessage(detail: Detail): String = when (detail) {
        Detail.IMAGE_XML_LIMIT -> "图片XML超出安全大小限制，未转发任何消息"
        Detail.IMAGE_XML_DECLARATION -> "图片XML包含不支持的声明，未转发任何消息"
        Detail.IMAGE_XML_NOT_XML -> "图片元数据不是XML，未转发任何消息"
        Detail.IMAGE_XML_PARSER -> "无法建立图片XML解析器，未转发任何消息"
        Detail.IMAGE_XML_PARSE -> "图片XML解析失败，未转发任何消息"
        Detail.IMAGE_XML_MISSING_IMG -> "图片XML缺少img节点，未转发任何消息"
        Detail.IMAGE_EXTENDED_TYPE,
        Detail.IMAGE_LIVE_NESTED, Detail.IMAGE_LIVE_MARKER, Detail.IMAGE_LIVE_NUMBER,
        Detail.IMAGE_LIVE_PAIR, Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE, Detail.IMAGE_LIVE_TEXT ->
            "聊天实况或未知图片类型暂不能确认，不会降为静态图片"
        Detail.IMAGE_INPUT_EMPTY, Detail.IMAGE_INPUT_LIMIT, Detail.IMAGE_HOST_CONVERT_FAILED,
        Detail.IMAGE_OUTPUT_EMPTY, Detail.IMAGE_OUTPUT_LIMIT, Detail.IMAGE_OUTPUT_BOUNDS ->
            "完整图片格式无法读取或超出64MiB转换上限"
    }

    fun imageMenuCandidate(content: String): Boolean =
            imageXmlResult(content, requireImage = true).state != ImageXmlState.UNSAFE

    private enum class ImageXmlState { PLAIN, LIVE, UNSAFE, UNKNOWN }
    private data class ImageXmlResult(val state: ImageXmlState, val detail: Detail? = null,
            val liveSpec: LivePhotoSpec? = null)

    private class LiveFields {
        val numbers = HashMap<String, Long?>()
        val strings = HashMap<String, String>()
        fun put(key: String, raw: String) {
            if (key in LIVE_NUMBERS) numbers[key] = raw.toLongOrNull()?.takeIf { it >= 0L }
            else strings[key] = raw
        }
        fun number(key: String): Long = numbers[key] ?: 0L
        fun text(key: String): String = strings[key].orEmpty()
        fun hasInvalidNumber(): Boolean = numbers.values.any { it == null }
    }

    private fun evaluateLive(fields: LiveFields): Pair<LivePhotoSpec?, Detail?> {
        if (fields.hasInvalidNumber()) return null to Detail.IMAGE_LIVE_NUMBER
        val size = fields.number("size")
        val hdSize = fields.number("hdsize")
        val duration = fields.number("duration")
        val still = fields.number("stillimagetimems")
        val md5 = fields.text("md5")
        val fileId = fields.text("fileid")
        val hdMd5 = fields.text("hdmd5")
        val hdFileId = fields.text("hdfileid")
        val allZero = size == 0L && hdSize == 0L && duration == 0L && still == 0L &&
                md5.isEmpty() && fileId.isEmpty() && hdMd5.isEmpty() && hdFileId.isEmpty()
        return when {
            allZero -> null to null
            size > 0L -> LivePhotoSpec(size, md5, fileId, duration, hdSize, hdMd5, hdFileId, still) to null
            else -> null to Detail.IMAGE_LIVE_NUMBER
        }
    }

    private fun attrName(attributes: Attributes, index: Int): String =
            attributes.getLocalName(index).ifEmpty { attributes.getQName(index).substringAfter(':') }.lowercase()

    private fun imageParser(): SAXParser =
            SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()

    private fun imageXmlResult(content: String, requireImage: Boolean,
            parser: () -> SAXParser = ::imageParser): ImageXmlResult {
        if (content.length > 1_048_576) return ImageXmlResult(ImageXmlState.UNSAFE, Detail.IMAGE_XML_LIMIT)
        if (content.contains("<!DOCTYPE", true) || content.contains("<!ENTITY", true)) {
            return ImageXmlResult(ImageXmlState.UNSAFE, Detail.IMAGE_XML_DECLARATION)
        }
        if (!content.trimStart().startsWith("<")) return ImageXmlResult(ImageXmlState.UNKNOWN, Detail.IMAGE_XML_NOT_XML)
        val reader = runCatching { parser() }.getOrElse {
            return ImageXmlResult(ImageXmlState.UNKNOWN, Detail.IMAGE_XML_PARSER)
        }
        var image = false
        var collector: LiveFields? = null
        var liveStackSize = 0
        var liveSeen = false
        var liveSpec: LivePhotoSpec? = null
        var fieldText = StringBuilder()
        var rejection: Detail? = null
        fun reject(detail: Detail) { if (rejection == null) rejection = detail }
        val stack = ArrayList<String>()
        return runCatching {
            reader.parse(InputSource(StringReader(content)), object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                    val name = localName.orEmpty().ifEmpty { qName.orEmpty().substringAfter(':') }.lowercase()
                    if (name == "img") image = true
                    val directLive = name == "live" && stack.lastOrNull() == "img"
                    when {
                        directLive && collector == null && !liveSeen -> {
                            val fields = LiveFields()
                            collector = fields
                            liveStackSize = stack.size + 1
                            for (index in 0 until attributes.length) {
                                val key = attrName(attributes, index)
                                if (key !in LIVE_NUMBERS && key !in LIVE_STRINGS) {
                                    reject(Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE)
                                } else fields.put(key, attributes.getValue(index).trim())
                            }
                        }
                        collector != null -> {
                            if (stack.size != liveStackSize || name !in LIVE_KEYS || attributes.length > 0) {
                                reject(Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE)
                            } else fieldText = StringBuilder()
                        }
                        name == "img" -> {
                            for (index in 0 until attributes.length) {
                                val key = attrName(attributes, index)
                                if (key.contains("live") || key.contains("motionphoto")) {
                                    reject(Detail.IMAGE_LIVE_MARKER)
                                }
                            }
                        }
                    }
                    stack.add(name)
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (collector != null && stack.size == liveStackSize + 1) {
                        fieldText.append(ch, start, length)
                    } else if (collector != null && stack.size == liveStackSize && stack.lastOrNull() == "live" &&
                            (start until start + length).any { !ch[it].isWhitespace() }) {
                        reject(Detail.IMAGE_LIVE_TEXT)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val name = localName.orEmpty().ifEmpty { qName.orEmpty().substringAfter(':') }.lowercase()
                    val current = collector
                    if (current != null) {
                        if (name == "live" && stack.lastOrNull() == "live" && stack.size == liveStackSize) {
                            val (spec, detail) = evaluateLive(current)
                            detail?.let(::reject)
                            if (liveSpec == null && spec != null) liveSpec = spec
                            liveSeen = true
                            collector = null
                        } else if (stack.size == liveStackSize + 1 && name in LIVE_KEYS) {
                            val value = fieldText.toString().trim()
                            val raw = if (value.isEmpty() && name in LIVE_STRINGS) current.text(name) else value
                            current.put(name, raw)
                        }
                    }
                    if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                }
            })
            when {
                rejection != null -> ImageXmlResult(ImageXmlState.UNSAFE, rejection)
                liveSpec != null -> ImageXmlResult(ImageXmlState.LIVE, null, liveSpec)
                !requireImage || image -> ImageXmlResult(ImageXmlState.PLAIN)
                else -> ImageXmlResult(ImageXmlState.UNKNOWN, Detail.IMAGE_XML_MISSING_IMG)
            }
        }.getOrElse {
            if (rejection != null) ImageXmlResult(ImageXmlState.UNSAFE, rejection)
            else ImageXmlResult(ImageXmlState.UNKNOWN, Detail.IMAGE_XML_PARSE)
        }
    }

    fun recordLong(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Short -> value.toLong()
        is Byte -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    }

    fun materializedImageComplete(size: Long, total: Long, downloaded: Long): Boolean =
            size > 0L && total > 0L && (size >= total || downloaded >= total)

    fun videoRecordComplete(total: Long, downloaded: Long, uploaded: Long): Boolean =
            total > 0L && (downloaded >= total || uploaded >= total)

    fun sameImageMessage(expectedId: Long, actualId: Long, expectedTalker: String, actualTalker: String): Boolean =
            expectedId > 0L && expectedId == actualId &&
                    (expectedTalker.isBlank() || actualTalker.isBlank() || expectedTalker == actualTalker)

    /** 原记录按 msglocalid 或 msgSvrId 命中当前消息，且会话不冲突。 */
    fun imageRecordMatches(
            expectedMsgId: Long,
            expectedSvrId: Long,
            expectedTalker: String,
            stateLocalId: Long,
            stateMsgId: Long,
            stateSvrId: Long,
            stateTalker: String
    ): Boolean {
        if (stateLocalId <= 0L) return false
        if (expectedTalker.isNotBlank() && stateTalker.isNotBlank() && expectedTalker != stateTalker) return false
        return sameImageMessage(expectedMsgId, stateMsgId, expectedTalker, stateTalker) ||
                (expectedSvrId > 0L && expectedSvrId == stateSvrId)
    }

    fun sameMessage(expectedId: Long, actualId: Long, expectedName: String, actualName: String): Boolean =
            expectedId > 0L && expectedId == actualId && expectedName.isNotBlank() && expectedName == actualName

    data class VideoCacheSpec(val url: String, val aesKey: String, val md5: String, val fileParam: String = "")

    /** 读取宿主普通视频下载所需参数；属性、嵌套节点与转义文本均可识别。 */
    fun videoCacheSpec(reserved4: String?, content: String?, fallbackMd5: String? = null): VideoCacheSpec? {
        val sources = listOfNotNull(reserved4, content).filter { it.isNotBlank() }
        if (sources.isEmpty()) return null
        fun text(source: String, name: String): String {
            val xml = MessageXml.unescapeXml(source)
            val tag = MessageXml.xmlTag(xml, name).trim()
            return tag.ifEmpty { MessageXml.xmlAttr(xml, name).trim() }
        }
        fun first(names: List<String>): String {
            for (source in sources) {
                for (name in names) {
                    val value = text(source, name)
                    if (value.isNotBlank()) return value
                }
            }
            return ""
        }
        val url = first(listOf("cdnvideourl", "tpvideourl", "cdnrawvideourl")).trim()
        if (url.isEmpty() || (url.contains("://") &&
                        !url.startsWith("http://", true) && !url.startsWith("https://", true))) return null
        val aesKey = first(listOf("aeskey")).trim()
        if (aesKey.isEmpty()) return null
        val md5 = first(listOf("md5", "newmd5", "videomd5")).ifEmpty { fallbackMd5.orEmpty().trim() }
        val fileParam = first(listOf("fileparam"))
        return VideoCacheSpec(url.trim(), aesKey, md5, fileParam)
    }

    /** 实况照片图片与动态片段元数据。 */
    data class LivePhotoSpec(
            val size: Long,
            val md5: String,
            val fileId: String,
            val durationMs: Long,
            val hdSize: Long,
            val hdMd5: String,
            val hdFileId: String,
            val stillImageTimeMs: Long
    )

    /** 读取宿主聊天实况照片的成对元数据；属性与宿主序列化的子节点形式均可识别。 */
    fun livePhotoSpec(content: String, extra: String?): LivePhotoSpec? {
        val main = if (content.contains("<live")) imageXmlResult(content, requireImage = false).liveSpec else null
        return main ?: extra?.takeIf { it.contains("<live") }
                ?.let { imageXmlResult(it, requireImage = false).liveSpec }
    }

    private val LIVE_NUMBERS = setOf("size", "hdsize", "duration", "stillimagetimems")
    private val LIVE_STRINGS = setOf("md5", "fileid", "hdmd5", "hdfileid")
    private val LIVE_KEYS = LIVE_NUMBERS + LIVE_STRINGS
}
