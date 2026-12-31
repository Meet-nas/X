package com.x.feature.wechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeAutoCheckPolicyTest {

    private fun step(
            state: MergeAutoCheckPolicy.State,
            eligible: Boolean,
            switchOn: Boolean = true,
            alreadyChecked: Boolean = false
    ) = MergeAutoCheckPolicy.update(state, eligible, switchOn, alreadyChecked)

    @Test
    fun `首次满足条件自动勾且继续加图不重复勾`() {
        val (s1, c1) = step(MergeAutoCheckPolicy.State(), false)
        assertFalse(c1)
        val (s2, c2) = step(s1, true)
        assertTrue(c2)
        val (s3, c3) = step(s2, true, alreadyChecked = true)
        assertFalse(c3)
        val (s4, c4) = step(s3, true)
        assertFalse(c4)
        assertFalse(s4.belowThreshold)
    }

    @Test
    fun `手动取消后未跌破门槛不抢回，跌破后回升重新勾`() {
        val (s1, _) = step(MergeAutoCheckPolicy.State(), true)
        val (s2, c2) = step(s1, true, alreadyChecked = false)
        assertFalse(c2)
        val (s3, c3) = step(s2, false)
        assertFalse(c3)
        assertTrue(s3.belowThreshold)
        val (_, c4) = step(s3, true)
        assertTrue(c4)
    }

    @Test
    fun `已手动勾选跨过门槛时不重复点击`() {
        val (s1, c1) = step(MergeAutoCheckPolicy.State(), true, alreadyChecked = true)
        assertFalse(c1)
        val (_, c2) = step(s1, true)
        assertFalse(c2)
    }

    @Test
    fun `开关关闭不勾且重新打开后等下次跨门槛`() {
        val (s1, c1) = step(MergeAutoCheckPolicy.State(), true, switchOn = false)
        assertFalse(c1)
        val (s2, c2) = step(s1, true, switchOn = true)
        assertFalse(c2)
        val (s3, c3) = step(s2, false, switchOn = true)
        assertFalse(c3)
        val (_, c4) = step(s3, true, switchOn = true)
        assertTrue(c4)
    }

    @Test
    fun `关闭开关时跌破门槛仍重置状态使重开后可自动勾`() {
        val (s1, _) = step(MergeAutoCheckPolicy.State(), true, switchOn = true)
        val (s2, c2) = step(s1, false, switchOn = false)
        assertFalse(c2)
        assertTrue(s2.belowThreshold)
        val (_, c3) = step(s2, true, switchOn = true)
        assertTrue(c3)
    }
}
