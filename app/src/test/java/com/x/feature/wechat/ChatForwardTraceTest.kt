package com.x.feature.wechat

import android.util.Log
import com.x.feature.wechat.ChatForwardTrace.Detail
import com.x.feature.wechat.ChatForwardTrace.Entry
import com.x.feature.wechat.ChatForwardTrace.Reason
import com.x.feature.wechat.ChatForwardTrace.Stage
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import org.junit.Assert.*
import org.junit.Test

class ChatForwardTraceTest {
    @Test fun `所有阶段共享随机匿名样本并记录类型计数条数与耗时`() {
        val lines = mutableListOf<String>()
        var now = 5_000_000L
        val trace = ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) }) { now }
        trace.at(Stage.SELECT)
        trace.describe(listOf(43, 1, 1, 3))
        trace.count(4)
        assertEquals(1, lines.size)
        now += 8_000_000L
        trace.at(Stage.READ)
        trace.at(Stage.COMBINE)
        trace.at(Stage.HANDOFF)
        trace.done()
        assertEquals(1, lines.map(::sample).distinct().size)
        assertTrue(lines.all { it.contains("entry=MULTI") })
        assertTrue(lines.last().contains("count=4 types=[1:2,3:1,43:1] elapsedMs=8"))
        assertTrue(lines.last().contains("stage=COMPLETE reason=OK"))
        val another = mutableListOf<String>()
        ChatForwardTrace(Entry.MULTI, { _, line -> another.add(line) }).at(Stage.SELECT)
        assertNotEquals(sample(lines.first()), sample(another.single()))
        assertTrue(sample(lines.first()).matches(Regex("[a-f0-9-]{36}")))
    }

    @Test fun `失败成功以及终态后媒体事件均只会产生一个终态`() {
        for (success in listOf(false, true)) {
            val lines = mutableListOf<String>()
            val trace = ChatForwardTrace(Entry.SINGLE, { _, line -> lines.add(line) })
            trace.at(Stage.READ)
            if (success) trace.done() else trace.failure(ChatForwardException(Reason.MESSAGE_READ, "private"))
            val size = lines.size
            trace.failure(IllegalStateException("private"))
            trace.done()
            trace.at(Stage.VIDEO)
            trace.event(Reason.BUSY)
            trace.media("video", 43, ChatMediaFailure.FORMAT, null)
            assertEquals(size, lines.size)
            assertEquals(1, lines.count { it.contains("terminal=") })
        }
    }

    @Test fun `并发结束也不重复终态`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) })
        val start = CountDownLatch(1)
        val threads = (0 until 16).map { index ->
            Thread {
                start.await()
                if (index % 2 == 0) trace.done() else trace.failure(IllegalStateException("private"))
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("terminal="))
    }

    @Test fun `枚举原因透过反射包装传递且绝不按异常文案分类`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) })
        trace.failure(InvocationTargetException(ChatForwardException(Reason.DUPLICATE, "TIMEOUT /private/body")))
        assertTrue(lines.single().contains("reason=DUPLICATE"))
        val unknown = mutableListOf<String>()
        ChatForwardTrace(Entry.SINGLE, { _, line -> unknown.add(line) }).failure(IllegalStateException("ORDER_UNAVAILABLE TIMEOUT"), Reason.MESSAGE_READ)
        assertTrue(unknown.single().contains("reason=MESSAGE_READ"))
        assertEquals(Reason.COMBINATION, ChatForwardTrace.reasonOf(ChatForwardValidationException(Reason.COMBINATION, "private")))
    }

    @Test fun `媒体格式与完整性故障在同样本同阶段且不输出原始异常路径正文身份`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.SINGLE, { _, line -> lines.add(line) })
        trace.at(Stage.VIDEO)
        val secret = "正文 /storage/private/video.mp4 wxid_private friend@chatroom msgId=987654321"
        trace.media("video", 43, ChatMediaFailure.FORMAT, IllegalStateException(secret))
        trace.media("video", 43, ChatMediaFailure.INCOMPLETE, IllegalArgumentException(secret))
        trace.media(secret, 43, ChatMediaFailure.PATH, null)
        trace.failure(ChatMediaException(ChatMediaFailure.INCOMPLETE, secret))
        assertEquals(1, lines.map(::sample).distinct().size)
        assertTrue(lines.all { it.contains("stage=VIDEO") })
        assertTrue(lines.any { it.contains("media=VIDEO type=43 failure=FORMAT error=STATE") })
        assertTrue(lines.any { it.contains("failure=INCOMPLETE") })
        assertTrue(lines.any { it.contains("media=UNKNOWN") })
        val output = lines.joinToString("\n")
        for (private in listOf("正文", "storage", "private", "wxid_", "chatroom", "987654321", "at com.")) {
            assertFalse(output, output.contains(private))
        }
    }

    @Test fun `图片等待探针只输出固定枚举且去重有上限`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.SINGLE, { _, line -> lines.add(line) })
        trace.at(Stage.IMAGE)
        repeat(250) { trace.probe("IMAGE_CALLBACK args=0") }
        assertEquals(2, lines.size)
        assertEquals(1, lines.count { it.contains("probe=IMAGE_CALLBACK args=0") })
        repeat(20) { trace.probe("PROBE_$it") }
        assertTrue(lines.size <= 2 + 8)
        trace.done()
        assertTrue(lines.last().contains("terminal=OK"))
    }

    @Test fun `阶段和非终态事件去重并约束总量而轮询不刷屏`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) })
        repeat(250) {
            trace.at(Stage.IMAGE)
            trace.event(Reason.BUSY)
            trace.media("image", 3, ChatMediaFailure.INCOMPLETE, null)
        }
        assertEquals(3, lines.size)
        Reason.values().forEach(trace::event)
        repeat(250) { trace.media("image", it, ChatMediaFailure.FORMAT, null) }
        assertTrue(lines.size <= 17)
        trace.done()
        assertTrue(lines.last().contains("terminal=OK"))
    }

    @Test fun `媒体超时与线程取消由异常类型而非文案识别`() {
        assertEquals(Reason.TIMEOUT, ChatForwardTrace.reasonOf(ChatMediaException(ChatMediaFailure.TIMEOUT, "private")))
        assertEquals(Reason.MEDIA, ChatForwardTrace.reasonOf(ChatMediaException(ChatMediaFailure.FORMAT, "TIMEOUT")))
        assertEquals(Reason.CANCELED, ChatForwardTrace.reasonOf(InterruptedException("private")))
        assertEquals(Reason.CANCELED, ChatForwardTrace.reasonOf(java.util.concurrent.CancellationException("private")))
        assertEquals(Reason.INTERNAL, ChatForwardTrace.reasonOf(IllegalStateException("CANCELED")))
    }

    @Test fun `转语音同样支持匿名样本入口`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.VIDEO_TO_VOICE, { _, line -> lines.add(line) })
        trace.at(Stage.VIDEO)
        trace.media("video", 43, ChatMediaFailure.FORMAT, null)
        assertEquals(1, lines.map(::sample).distinct().size)
        assertTrue(lines.all { it.contains("entry=VIDEO_TO_VOICE") })
    }

    @Test fun `视频记录路径格式和复核检查点可在同一样本区分完整性失败`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.VIDEO_TO_VOICE, { _, line -> lines.add(line) })
        trace.at(Stage.VIDEO_RECORD)
        trace.media("video", 43, ChatMediaFailure.INCOMPLETE, null)
        trace.at(Stage.VIDEO_PATH)
        trace.media("video", 43, ChatMediaFailure.INCOMPLETE, null)
        trace.at(Stage.VIDEO_FORMAT)
        trace.media("video", 43, ChatMediaFailure.FORMAT, null)
        trace.at(Stage.VIDEO_RECHECK)
        trace.failure(ChatForwardException(Reason.IO_CHANGED, "private path"))
        assertEquals(1, lines.map(::sample).distinct().size)
        assertTrue(lines.any { it.contains("stage=VIDEO_RECORD reason=MEDIA") && it.contains("failure=INCOMPLETE") })
        assertTrue(lines.any { it.contains("stage=VIDEO_PATH reason=MEDIA") && it.contains("failure=INCOMPLETE") })
        assertTrue(lines.any { it.contains("stage=VIDEO_FORMAT reason=MEDIA") && it.contains("failure=FORMAT") })
        assertTrue(lines.last().contains("stage=VIDEO_RECHECK reason=IO_CHANGED"))
    }

    @Test fun `诊断sink异常不能中断业务且终态仍去重`() {
        var calls = 0
        val trace = ChatForwardTrace(Entry.SINGLE, { _, _ -> calls++; error("private") })
        trace.at(Stage.SELECT)
        trace.done()
        trace.failure(IllegalStateException("private"))
        assertEquals(2, calls)
    }

    @Test fun `正常阶段探针事件与成功完成记信息级而媒体异常与失败终态记警告级`() {
        val priorities = mutableListOf<Int>()
        val trace = ChatForwardTrace(Entry.SINGLE, { priority, _ -> priorities.add(priority) })
        trace.at(Stage.SELECT)
        trace.probe("IMG_SUBMIT_OK")
        trace.event(Reason.OK)
        trace.done()
        trace.media("image", 3, ChatMediaFailure.FORMAT, null)
        trace.failure(ChatForwardException(Reason.MEDIA, "private"))
        assertEquals(listOf(Log.INFO, Log.INFO, Log.INFO, Log.INFO), priorities)
        val failed = ChatForwardTrace(Entry.SINGLE, { priority, _ -> priorities.add(priority) })
        failed.media("image", 3, ChatMediaFailure.FORMAT, null)
        failed.failure(ChatForwardException(Reason.MEDIA, "private"))
        assertEquals(listOf(Log.INFO, Log.INFO, Log.INFO, Log.INFO, Log.WARN, Log.WARN), priorities)
    }

    @Test fun `图片拒绝详情只在原失败终态追加固定枚举且不泄露私有信息`() {
        val secret = "正文 /storage/private/image wxid_private msgId=987654321 unknownKey=private"
        for (detail in Detail.values()) {
            val lines = mutableListOf<String>()
            val trace = ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) })
            trace.at(Stage.COMBINE)
            trace.failure(ChatForwardException(Reason.UNSUPPORTED, secret, detail = detail))
            trace.failure(ChatForwardException(Reason.INTERNAL, secret, detail = Detail.IMAGE_XML_PARSE))
            assertEquals(2, lines.size)
            assertEquals(1, lines.count { it.contains("terminal=") })
            assertEquals(1, lines.count { it.contains(" detail=") })
            assertTrue(lines.last().contains("stage=COMBINE reason=UNSUPPORTED"))
            assertTrue(lines.last().endsWith(" detail=$detail"))
            for (private in listOf("正文", "storage", "private", "wxid_", "987654321", "unknownKey")) {
                assertFalse(lines.joinToString("\n"), lines.any { it.contains(private) })
            }
        }
    }

    @Test fun `图片拒绝详情透过反射及无详情外层传递但保留原外层原因`() {
        val lines = mutableListOf<String>()
        val failure = ChatForwardException(Reason.MESSAGE_READ, "private",
                InvocationTargetException(ChatForwardException(Reason.UNSUPPORTED, "private",
                        detail = Detail.IMAGE_XML_MISSING_IMG)))
        ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) }).failure(failure)
        assertTrue(lines.single().contains("reason=MESSAGE_READ"))
        assertTrue(lines.single().endsWith(" detail=IMAGE_XML_MISSING_IMG"))
    }

    @Test fun `无类型详情时不按文案猜测且异常环与深链有界`() {
        val first = IllegalStateException("IMAGE_XML_PARSE private")
        val second = IllegalArgumentException("private", first)
        first.initCause(second)
        val typed = ChatForwardException(Reason.UNSUPPORTED, "private", detail = Detail.IMAGE_LIVE_PAIR)
        val deep = (0 until 20).fold(typed as Throwable) { cause, _ -> IllegalStateException("private", cause) }
        for (failure in listOf(first, deep, ChatForwardException(Reason.UNSUPPORTED, "IMAGE_XML_PARSE private"))) {
            val lines = mutableListOf<String>()
            ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) }).failure(failure)
            assertEquals(1, lines.size)
            assertFalse(lines.single().contains(" detail="))
            assertFalse(lines.single().contains("private"))
        }
    }

    @Test fun `解析器建立解析与缺少图片节点的实际策略结果在组合终态保留枚举`() {
        val results = listOf(
                ChatMediaPolicy.imagePlanRejection("<msg><img/></msg>") {
                    throw javax.xml.parsers.ParserConfigurationException("/storage/private wxid_private")
                } to Detail.IMAGE_XML_PARSER,
                ChatMediaPolicy.imagePlanRejection("<msg><img/>") to Detail.IMAGE_XML_PARSE,
                ChatMediaPolicy.imagePlanRejection("<msg/>") to Detail.IMAGE_XML_MISSING_IMG)
        for ((actual, expected) in results) {
            assertEquals(expected, actual)
            val lines = mutableListOf<String>()
            val trace = ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) })
            trace.at(Stage.COMBINE)
            trace.failure(InvocationTargetException(ChatForwardException(Reason.UNSUPPORTED,
                    ChatMediaPolicy.imageRejectionMessage(requireNotNull(actual)), detail = actual)))
            assertTrue(lines.last().contains("stage=COMBINE reason=UNSUPPORTED"))
            assertTrue(lines.last().endsWith(" detail=$expected"))
            assertFalse(lines.joinToString().contains("private"))
            assertFalse(lines.joinToString().contains("storage"))
        }
    }

    @Test fun `媒体详情按固定枚举去重且异常包装后的终态保留同一详情`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(Entry.SINGLE, { _, line -> lines.add(line) })
        trace.at(Stage.IMAGE)
        val secret = "正文 /storage/private wxid_private unknownKey=private"
        val error = ChatMediaException(ChatMediaFailure.TYPE, secret, detail = Detail.IMAGE_XML_PARSE)
        repeat(250) {
            trace.media("image", 3, ChatMediaFailure.TYPE, error, detail = Detail.IMAGE_XML_PARSE)
        }
        trace.media("image", 3, ChatMediaFailure.TYPE, null, detail = Detail.IMAGE_XML_MISSING_IMG)
        trace.media("image", 3, ChatMediaFailure.TYPE, null)
        trace.failure(InvocationTargetException(error))
        assertEquals(5, lines.size)
        assertEquals(3, lines.count { it.contains(" media=IMAGE") })
        assertEquals(1, lines.count { it.contains("terminal=") })
        assertTrue(lines[1].endsWith(" error=MEDIA detail=IMAGE_XML_PARSE"))
        assertTrue(lines[2].endsWith(" detail=IMAGE_XML_MISSING_IMG"))
        assertFalse(lines[3].contains(" detail="))
        assertTrue(lines.last().contains("stage=IMAGE reason=MEDIA"))
        assertTrue(lines.last().endsWith(" detail=IMAGE_XML_PARSE"))
        for (private in listOf("正文", "storage", "private", "wxid_", "unknownKey")) {
            assertFalse(lines.joinToString(), lines.any { it.contains(private) })
        }
        assertEquals(Reason.TIMEOUT,
                ChatForwardTrace.reasonOf(ChatMediaException(ChatMediaFailure.TIMEOUT, secret, detail = Detail.IMAGE_XML_PARSE)))
    }

    @Test fun `终态与媒体事件的异常类别只输出固定枚举不输出任意类名`() {
        class PrivateMetadataException : RuntimeException("/storage/private wxid_private")
        val cases = listOf(
                ChatForwardException(Reason.UNSUPPORTED, "private") to "FORWARD",
                ChatForwardValidationException(Reason.IDENTITY, "private") to "VALIDATION",
                ChatMediaException(ChatMediaFailure.FORMAT, "private") to "MEDIA",
                IllegalStateException("private") to "STATE",
                IllegalArgumentException("private") to "ARGUMENT",
                InterruptedException("private") to "INTERRUPTED",
                java.util.concurrent.CancellationException("private") to "CANCELED",
                InvocationTargetException(null) to "REFLECTION",
                PrivateMetadataException() to "OTHER")
        for ((error, type) in cases) {
            val lines = mutableListOf<String>()
            val trace = ChatForwardTrace(Entry.SINGLE, { _, line -> lines.add(line) })
            trace.media("image", 3, ChatMediaFailure.FORMAT, error)
            trace.failure(error)
            assertEquals(2, lines.size)
            assertTrue(lines.all { it.endsWith(" error=$type") })
            assertFalse(lines.joinToString().contains(error.javaClass.simpleName))
            assertFalse(lines.joinToString().contains("private"))
        }
        val lines = mutableListOf<String>()
        ChatForwardTrace(Entry.MULTI, { _, line -> lines.add(line) }).failure(InvocationTargetException(IllegalStateException("private")))
        assertTrue(lines.single().endsWith(" error=STATE"))
    }

    @Test fun `普通图片格式详情在媒体与终态保持一致且不泄露宿主异常`() {
        val details = listOf(Detail.IMAGE_INPUT_EMPTY, Detail.IMAGE_INPUT_LIMIT,
                Detail.IMAGE_HOST_CONVERT_FAILED,
                Detail.IMAGE_OUTPUT_EMPTY, Detail.IMAGE_OUTPUT_LIMIT, Detail.IMAGE_OUTPUT_BOUNDS)
        val secret = "正文 /storage/private/image wxid_private msgId=987654321"
        for (detail in details) {
            val lines = mutableListOf<String>()
            val trace = ChatForwardTrace(Entry.SINGLE, { _, line -> lines.add(line) })
            trace.at(Stage.IMAGE)
            val error = ChatMediaException(ChatMediaFailure.FORMAT, secret, detail = detail)
            trace.media("image", 3, ChatMediaFailure.FORMAT, error, detail = error.detail)
            trace.failure(InvocationTargetException(error))
            assertEquals(3, lines.size)
            assertEquals(1, lines.map(::sample).distinct().size)
            assertTrue(lines[1].contains("failure=FORMAT"))
            assertTrue(lines.last().contains("reason=MEDIA"))
            assertTrue(lines.drop(1).all { it.endsWith(" detail=$detail") })
            for (private in listOf("正文", "storage", "private", "wxid_", "987654321")) {
                assertFalse(lines.joinToString(), lines.any { it.contains(private) })
            }
        }
    }

    private fun sample(line: String) = line.substringAfter("sample=").substringBefore(' ')
}
