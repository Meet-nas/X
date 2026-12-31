package com.x.feature.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtNotificationPolicyTest {

    @Test fun `解析 msgsource XML 中 CDATA 与纯文本 atuserlist`() {
        val xml = "<msgsource><atuserlist><![CDATA[wxid_a, notify@all ,wxid_b]]></atuserlist></msgsource>"
        assertEquals(listOf("wxid_a", "notify@all", "wxid_b"), AtMentionClassifier.parseAtUsersFromXml(xml))
        assertEquals(listOf("wxid_c"), AtMentionClassifier.parseAtUsersFromXml("wxid_c"))
        assertEquals(emptyList<String>(), AtMentionClassifier.parseAtUsersFromXml("<msg><appmsg/></msg>"))
        assertEquals(emptyList<String>(), AtMentionClassifier.parseAtUsersFromXml(null))
    }

    @Test fun `群公告与 notify 都归为 @所有人 且本人 wxid 归为 @我`() {
        val flags = AtMentionClassifier.fromAtUsers(
                listOf("announcement@all", "wxid_me"), "群公告正文", "wxid_me"
        )
        assertTrue(flags.atAll)
        assertTrue(flags.atMe)

        val notify = AtMentionClassifier.fromAtUsers(listOf("notify@all"), null, "wxid_me")
        assertTrue(notify.atAll)
        assertFalse(notify.atMe)

        val fallback = AtMentionClassifier.fromAtUsers(emptyList(), "张三: @所有人 开会", "wxid_me")
        assertTrue(fallback.atAll)

        val mapFlags = AtMentionClassifier.fromMsgSourceMap(
                mapOf(".msgsource.atuserlist" to "wxid_me,wxid_other"), null, "wxid_me"
        )
        assertFalse(mapFlags.atAll)
        assertTrue(mapFlags.atMe)
    }

    @Test fun `策略只拦截命中子开关的群系统通知且三种子开关互相独立`() {
        val atAll = AtMentionFlags(atAll = true, atMe = false)
        val atMe = AtMentionFlags(atAll = false, atMe = true)

        assertFalse(AtNotificationPolicy.shouldBlock(false, true, atAll, false, true, true, true))
        assertFalse(AtNotificationPolicy.shouldBlock(true, false, atAll, false, true, true, true))

        assertTrue(AtNotificationPolicy.shouldBlock(true, true, atAll, false, true, false, false))
        assertFalse(AtNotificationPolicy.shouldBlock(true, true, atMe, true, true, false, false))

        assertTrue(AtNotificationPolicy.shouldBlock(true, true, atMe, true, false, true, false))
        assertFalse(AtNotificationPolicy.shouldBlock(true, true, atMe, false, false, true, false))
        assertFalse(AtNotificationPolicy.shouldBlock(true, true, atAll, true, false, true, false))

        assertTrue(AtNotificationPolicy.shouldBlock(true, true, atMe, false, false, false, true))
        assertTrue(AtNotificationPolicy.shouldBlock(true, true, atMe, true, false, false, true))
        assertTrue(AtNotificationPolicy.hasAnyRuleEnabled(false, true, false))
        assertFalse(AtNotificationPolicy.hasAnyRuleEnabled(false, false, false))
    }

    @Test fun `待配对缓存支持非破坏查询过期淘汰与容量上限`() {
        val store = AtNotificationPendingStore(ttlMillis = 1000L, maxTotal = 5, maxPerTalker = 2)
        val flags = AtMentionFlags(atAll = true, atMe = false)
        store.record("room@chatroom", "a", flags, false, now = 100L)
        assertEquals("a", store.peek("room@chatroom", "a", now = 200L)?.rawContent)
        assertEquals("a", store.peek("room@chatroom", "a", now = 300L)?.rawContent)
        assertNull(store.peek("room@chatroom", "missing", now = 300L))
        assertNull(store.peek("room@chatroom", "a", now = 1200L))

        store.record("room@chatroom", "b", flags, false, now = 1300L)
        store.record("room@chatroom", "c", flags, false, now = 1301L)
        store.record("room@chatroom", "d", flags, false, now = 1302L)
        assertNull(store.peek("room@chatroom", "b", now = 1303L))
        assertEquals("c", store.peek("room@chatroom", "c", now = 1303L)?.rawContent)
        assertEquals("d", store.peek("room@chatroom", "d", now = 1303L)?.rawContent)

        for (i in 0 until 10) {
            store.record("other$i@chatroom", "m$i", flags, false, now = 1400L + i)
        }
        assertNull(store.peek("room@chatroom", "c", now = 1500L))
        assertNull(store.peek("other4@chatroom", "m4", now = 1500L))
        assertEquals("m5", store.peek("other5@chatroom", "m5", now = 1500L)?.rawContent)
        assertEquals("m9", store.peek("other9@chatroom", "m9", now = 1500L)?.rawContent)
        store.clear()
        assertNull(store.peek("other5@chatroom", "m5", now = 1500L))
        assertNull(store.peek("other9@chatroom", "m9", now = 1500L))
    }
}
