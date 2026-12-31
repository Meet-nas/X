package com.x.feature.wechat

import com.x.config.ConfigSource
import com.x.config.XConfig
import com.x.config.XSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMarkReadPlanTest {
    @Test fun `结果提示按实际成功数区分零与正数`() {
        assertEquals("没有未读会话", QuickMarkReadPlan.resultMessage(0))
        assertEquals("已读 3 个会话", QuickMarkReadPlan.resultMessage(3))
    }

    @Test fun `加号菜单全部已读排在模块设置前且两者独立开关`() {
        assertEquals(listOf(PlusMenuInjector.QUICK_READ_ITEM_ID, PlusMenuInjector.ITEM_ID),
                QuickMarkReadPlan.menuIds(true, true))
        assertEquals(listOf(PlusMenuInjector.QUICK_READ_ITEM_ID), QuickMarkReadPlan.menuIds(true, false))
        assertEquals(listOf(PlusMenuInjector.ITEM_ID), QuickMarkReadPlan.menuIds(false, true))
        assertEquals(emptyList<Int>(), QuickMarkReadPlan.menuIds(false, false))
    }

    @Test fun `加号菜单入口按总闸主开关与入口子开关共同决定`() {
        assertTrue(XSettings.DEFAULT_QUICK_MARK_READ_MENU)
        assertEquals(false, QuickMarkReadPlan.menuEntryVisible(configOf()))
        assertEquals(true, QuickMarkReadPlan.menuEntryVisible(configOf(
                XConfig.KEY_QUICK_MARK_READ to true)))
        assertEquals(false, QuickMarkReadPlan.menuEntryVisible(configOf(
                XConfig.KEY_QUICK_MARK_READ to true,
                XSettings.KEY_QUICK_MARK_READ_MENU to false)))
        assertEquals(false, QuickMarkReadPlan.menuEntryVisible(configOf(
                XConfig.KEY_QUICK_MARK_READ to false,
                XSettings.KEY_QUICK_MARK_READ_MENU to true)))
        assertEquals(false, QuickMarkReadPlan.menuEntryVisible(configOf(
                XConfig.KEY_ENABLED to false,
                XConfig.KEY_QUICK_MARK_READ to true,
                XSettings.KEY_QUICK_MARK_READ_MENU to true)))
    }

    private fun configOf(vararg entries: Pair<String, Boolean>): ConfigSource {
        val values = entries.toMap()
        return object : ConfigSource {
            override val origin: String = "test"
            override fun getBoolean(key: String, default: Boolean): Boolean = values[key] ?: default
            override fun getString(key: String, default: String): String = default
        }
    }

    @Test fun `未读查询覆盖三种原生未读计数`() {
        assertEquals(true, QuickMarkReadPlan.UNREAD_SQL.contains("unReadCount"))
        assertEquals(true, QuickMarkReadPlan.UNREAD_SQL.contains("unReadMuteCount"))
        assertEquals(true, QuickMarkReadPlan.UNREAD_SQL.contains("atCount"))
        assertEquals(true, QuickMarkReadPlan.UNREAD_SQL.contains("rconversation"))
    }
}
