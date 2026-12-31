package com.x.ui

import com.x.ai.AiCancellation
import com.x.ai.AiReplyState
import com.x.ai.AiReplyStatus
import org.junit.Assert.*
import org.junit.Test

class AssistantReplyControlTest {
    @Test fun `保存期间即时切换失败后回到已确认状态`() {
        val control = AssistantReplyControl(false)
        lateinit var finish: (Result<Boolean>) -> Unit
        control.toggle(true) { _, callback -> finish = callback; AiCancellation {} }
        assertTrue(control.selected)
        assertTrue(control.saving)
        finish(Result.failure(IllegalStateException("完整错误原因")))
        assertFalse(control.selected)
        assertFalse(control.saving)
        assertEquals("完整错误原因", control.error)
    }

    @Test fun `连续切换忽略被取消请求的迟到与重复回调`() {
        val control = AssistantReplyControl(false)
        lateinit var old: (Result<Boolean>) -> Unit
        lateinit var latest: (Result<Boolean>) -> Unit
        var canceled = false
        control.toggle(true) { _, callback -> old = callback; AiCancellation { canceled = true } }
        control.toggle(false) { _, callback -> latest = callback; AiCancellation {} }
        assertTrue(canceled)
        old(Result.success(true))
        assertFalse(control.selected)
        assertTrue(control.saving)
        latest(Result.success(false))
        latest(Result.success(true))
        assertFalse(control.selected)
        assertFalse(control.saving)
        assertEquals("", control.error)
    }

    @Test fun `最新请求失败回滚到确认值而非上一乐观值`() {
        val control = AssistantReplyControl(true)
        control.toggle(false) { _, _ -> AiCancellation {} }
        control.toggle(true) { _, callback -> callback(Result.failure(IllegalStateException("保存失败"))); AiCancellation {} }
        assertTrue(control.selected)
        assertFalse(control.saving)
    }

    @Test fun `同步成功不保留已完成任务且异常不会覆盖成功`() {
        val control = AssistantReplyControl(false)
        control.toggle(true) { _, callback ->
            callback(Result.success(true))
            throw IllegalStateException("回调后的异常")
        }
        assertTrue(control.selected)
        assertFalse(control.saving)
        assertEquals("", control.error)
        control.toggle(false) { _, _ -> throw IllegalStateException("不能保存") }
        assertTrue(control.selected)
        assertEquals("不能保存", control.error)
    }

    @Test fun `关闭后取消并忽略迟到回调`() {
        val control = AssistantReplyControl(false)
        lateinit var finish: (Result<Boolean>) -> Unit
        var canceled = false
        control.toggle(true) { _, callback -> finish = callback; AiCancellation { canceled = true } }
        control.cancel()
        finish(Result.failure(IllegalStateException("迟到错误")))
        assertTrue(canceled)
        assertEquals("", control.error)
        assertFalse(control.saving)
    }

    @Test fun `外部选择同步不会打断待确认选择`() {
        val control = AssistantReplyControl(false)
        control.sync(true)
        assertTrue(control.selected)
        control.toggle(false) { _, _ -> AiCancellation {} }
        control.sync(true)
        assertFalse(control.selected)
        assertTrue(control.saving)
    }

    @Test fun `群聊的关闭等待处理状态保留仅艾特语义`() {
        val off = assistantReplySummary(true, true, false, false, true, null)
        val waiting = assistantReplySummary(true, true, true, false, true, null)
        val busy = assistantReplySummary(true, true, true, false, true,
                AiReplyStatus(AiReplyState.GENERATING, 2, 0))
        assertTrue(off.contains("已关闭"))
        assertTrue(waiting.contains("等待新消息"))
        assertTrue(busy.contains("正在生成"))
        assertTrue(listOf(off, waiting, busy).all { it.contains("仅@我") })
    }

    @Test fun `实时副标题使用精简状态并保持单行宽度`() {
        val queued = assistantReplySummary(true, true, true, false, false,
                AiReplyStatus(AiReplyState.BUSY, 3, 0))
        val completed = assistantReplySummary(true, true, true, false, false,
                AiReplyStatus(AiReplyState.SENT, 0, 0))
        assertEquals("排队回复", queued)
        assertEquals("已提交", completed)
        val group = assistantReplySummary(true, true, true, false, true,
                AiReplyStatus(AiReplyState.UNAVAILABLE, 0, 0))
        assertEquals("仅@我 · 等待通道", group)
        listOf(queued, completed, group).forEach { summary ->
            assertFalse(summary.contains('\n'))
            assertTrue(summary, summary.sumOf { if (it.code < 0x2E80) 0.55 else 1.0 } <= 18.0)
        }
    }

    @Test fun `失败使用非空文案且成功重试清除旧错误`() {
        val control = AssistantReplyControl(false)
        control.toggle(true) { _, callback ->
            callback(Result.failure(IllegalStateException("   ")))
            AiCancellation {}
        }
        assertEquals("保存失败，请重试", control.error)
        control.toggle(true) { _, callback -> callback(Result.success(true)); AiCancellation {} }
        assertTrue(control.selected)
        assertFalse(control.saving)
        assertEquals("", control.error)
    }

    @Test fun `保存结束后允许同步新的外部选择`() {
        val control = AssistantReplyControl(false)
        lateinit var finish: (Result<Boolean>) -> Unit
        control.toggle(true) { _, callback -> finish = callback; AiCancellation {} }
        control.sync(false)
        assertTrue(control.selected)
        finish(Result.success(true))
        control.sync(false)
        assertFalse(control.selected)
        assertFalse(control.saving)
    }

    @Test fun `启停保存与关闭状态优先于旧回复阶段`() {
        val old = AiReplyStatus(AiReplyState.GENERATING, 3, 0)
        assertTrue(assistantReplySummary(true, true, false, true, false, old).contains("正在关闭"))
        assertTrue(assistantReplySummary(true, true, false, false, false, old).contains("已关闭"))
        assertFalse(assistantReplySummary(false, true, true, false, false, old).contains("正在生成"))
    }
}
