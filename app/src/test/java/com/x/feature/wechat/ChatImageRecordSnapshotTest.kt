package com.x.feature.wechat

import org.junit.Assert.*
import org.junit.Test

class ChatImageRecordSnapshotTest {
    @Test fun `查询记录dirty标记为空时仍只读真实完整字段`() {
        val native = Record()
        val state = ChatImageRecordSnapshot.read(native, Record::class.java)
        assertEquals(27L, state.localId)
        assertEquals(12L, state.messageId)
        assertEquals(999L, state.svrId)
        assertEquals("friend", state.talker)
        assertEquals(100L, state.total)
        assertEquals(100L, state.downloaded)
        assertEquals("image", state.pathToken)
        assertEquals(31L, state.hdId)
        assertEquals("<msg><img/></msg>", state.extra)
        assertEquals("hevc", state.hevcPath)
        assertEquals("mid", state.midPath)
        assertEquals(listOf("image", "hevc", "mid"), state.candidatePaths())
        assertFalse(native.dirty)
        assertEquals(0, native.conversions)
    }

    @Test fun `类型不符和缺失原字段均不能猜测转换`() {
        assertTrue(runCatching { ChatImageRecordSnapshot.read(Record(), Any::class.java) }.isFailure)
        assertTrue(runCatching { ChatImageRecordSnapshot.read(Any(), Any::class.java) }.isFailure)
    }

    @Test fun `候选路径去重并跳过服务端占位与空白`() {
        val base = ChatImageRecordSnapshot.read(Record(), Record::class.java)
        assertEquals(listOf("image", "hevc", "mid"), base.candidatePaths())
        assertEquals(listOf("/abs/image"),
                base.copy(pathToken = "SERVERID://x", hevcPath = " /abs/image ", midPath = "").candidatePaths())
    }

    @Test fun `下载消息身份使用聊天消息id而非图片本地id`() {
        val state = ChatImageRecordSnapshot.read(Record(), Record::class.java)
        val identity = state.downloadIdentity(MessageIdentity::class.java) as MessageIdentity
        assertEquals(12L, identity.messageId)
        assertEquals("friend", identity.talker)
        assertEquals(27L, state.localId)
        val changedImage = state.copy(localId = 99L).downloadIdentity(MessageIdentity::class.java) as MessageIdentity
        assertEquals(identity.messageId, changedImage.messageId)
        assertEquals(identity.talker, changedImage.talker)
    }

    private class MessageIdentity(val messageId: Long, val talker: String)

    private class Record {
        @JvmField var a = 27L
        @JvmField var b = 999L
        @JvmField var o = 12L
        @JvmField var m = "friend"
        @JvmField var d = 100
        @JvmField var c = 100
        @JvmField var e = "image"
        @JvmField var f = "mid"
        @JvmField var j = "hevc"
        @JvmField var q = 31L
        @JvmField var t = "<msg><img/></msg>"
        @JvmField var dirty = false
        @JvmField var conversions = 0
        fun unusedConversion(): Map<String, Any> {
            conversions++
            return emptyMap()
        }
    }
}
