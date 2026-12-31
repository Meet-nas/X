package com.x.feature.wechat

import org.junit.Assert.*
import org.junit.Test

class ChatPreparationPolicyTest {
    @Test fun `快速完成不展示等待且结束后不再超时`() {
        var now = 0L
        val policy = ChatPreparationPolicy({ now }, 450L, 120_000L)
        assertFalse(policy.shouldShow())
        now = 100L
        policy.prepared()
        now = 500L
        assertFalse(policy.shouldShow())
        policy.finish()
        now = 200_000L
        assertFalse(policy.timedOut())
        assertFalse(policy.shouldShow())
    }

    @Test fun `慢任务到门槛才展示且只展示一次`() {
        var now = 0L
        val policy = ChatPreparationPolicy({ now }, 450L, 120_000L)
        now = 449L
        assertFalse(policy.shouldShow())
        now = 450L
        assertTrue(policy.shouldShow())
        now = 900L
        assertFalse(policy.shouldShow())
        assertFalse(policy.timedOut())
    }

    @Test fun `总期限包含准备完成后的交接前等待`() {
        var now = 0L
        val policy = ChatPreparationPolicy({ now }, 450L, 120_000L)
        now = 119_999L
        policy.prepared()
        assertFalse(policy.timedOut())
        now = 120_000L
        assertTrue(policy.timedOut())
        assertFalse(policy.shouldShow())
    }

    @Test fun `取消后不能迟到展示窗口`() {
        var now = 0L
        val policy = ChatPreparationPolicy({ now }, 450L, 120_000L)
        policy.finish()
        now = 450L
        assertFalse(policy.shouldShow())
        now = 120_000L
        assertFalse(policy.timedOut())
    }

    @Test fun `过期任务直接终止而不是迟到弹窗`() {
        var now = 0L
        val policy = ChatPreparationPolicy({ now }, 450L, 120_000L)
        now = 120_001L
        assertTrue(policy.timedOut())
        assertFalse(policy.shouldShow())
    }

    @Test fun `展示门槛必须小于总期限`() {
        assertTrue(runCatching { ChatPreparationPolicy({ 0L }, 450L, 450L) }.isFailure)
        assertTrue(runCatching { ChatPreparationPolicy({ 0L }, -1L, 450L) }.isFailure)
    }
}
