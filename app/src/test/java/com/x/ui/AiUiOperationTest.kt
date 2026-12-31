package com.x.ui

import com.x.ai.AiCancellation
import org.junit.Assert.*
import org.junit.Test

class AiUiOperationTest {
    @Test fun `关闭页面后迟到结果不再更新界面`() {
        val operation = AiUiOperation()
        lateinit var deliver: (Result<String>) -> Unit
        var cancelled = false
        var result = ""
        operation.start("获取模型", { callback -> deliver = callback; AiCancellation { cancelled = true } }) { result = it.getOrThrow() }
        operation.cancel()
        deliver(Result.success("旧列表"))
        assertTrue(cancelled)
        assertFalse(operation.busy)
        assertEquals("", result)
    }

    @Test fun `旧请求迟到不会结束正在进行的新操作`() {
        val operation = AiUiOperation()
        lateinit var old: (Result<String>) -> Unit
        lateinit var latest: (Result<String>) -> Unit
        var result = ""
        operation.start("旧请求", { callback -> old = callback; AiCancellation {} }) { result = it.getOrThrow() }
        operation.start("新请求", { callback -> latest = callback; AiCancellation {} }) { result = it.getOrThrow() }
        old(Result.success("旧结果"))
        assertTrue(operation.busy)
        assertEquals("新请求", operation.label)
        latest(Result.success("新结果"))
        assertFalse(operation.busy)
        assertEquals("新结果", result)
    }

    @Test fun `完成回调可以开启新操作且重复旧回调不会覆盖`() {
        val operation = AiUiOperation()
        lateinit var first: (Result<String>) -> Unit
        lateinit var next: (Result<String>) -> Unit
        var completed = 0
        operation.start<String>("读取", { callback -> first = callback; AiCancellation {} }) {
            completed++
            operation.start<String>("保存", { callback -> next = callback; AiCancellation {} }) { completed++ }
        }
        first(Result.success("列表"))
        first(Result.success("重复列表"))
        assertEquals(1, completed)
        assertEquals("保存", operation.label)
        next(Result.success("成功"))
        assertEquals(2, completed)
        assertFalse(operation.busy)
    }

    @Test fun `聊天总结预设含最近30天且下标映射准确`() {
        assertEquals(listOf("今天", "昨天", "最近1小时", "最近24小时", "最近7天", "最近30天"), SUMMARY_RANGE_PRESETS)
        assertEquals(com.x.ai.AiTimeRange.yesterday(), summaryPresetRange(1))
        val expectedHours = mapOf(2 to 1L, 3 to 24L, 4 to 168L, 5 to 720L)
        for ((index, hours) in expectedHours) {
            val range = summaryPresetRange(index)
            assertEquals(hours * 3_600_000L, range.end - range.start)
            assertTrue(range.end - System.currentTimeMillis() in -10_000L..10_000L)
            range.validate()
        }
        assertTrue(runCatching { summaryPresetRange(6) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { summaryPresetRange(-1) }.exceptionOrNull() is IllegalArgumentException)
    }
}
