package com.x.feature.wechat

import java.lang.reflect.Modifier

/** 普通聊天图片原记录的只读字段快照。 */
internal data class ChatImageRecordSnapshot(
        val localId: Long,
        val messageId: Long,
        val talker: String,
        val total: Long,
        val downloaded: Long,
        val pathToken: String,
        val hdId: Long,
        val extra: String?,
        val hevcPath: String = "",
        val midPath: String = "",
        val svrId: Long = 0L
) {
    fun downloadIdentity(type: Class<*>, talker: String = this.talker, messageId: Long = this.messageId): Any =
            type.getDeclaredConstructor(java.lang.Long.TYPE, String::class.java)
                    .apply { isAccessible = true }.newInstance(messageId, talker)

    fun candidatePaths(): List<String> = listOf(pathToken, hevcPath, midPath)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SERVERID://", true) }
            .distinct()

    companion object {
        fun read(native: Any, recordType: Class<*>): ChatImageRecordSnapshot {
            require(native.javaClass == recordType) { "图片原记录类型不匹配" }
            fun field(name: String, type: Class<*>): Any? {
                val field = recordType.getDeclaredField(name)
                require(!Modifier.isStatic(field.modifiers) && field.type == type) { "图片原记录字段不匹配" }
                field.isAccessible = true
                return field.get(native)
            }
            fun number(name: String, type: Class<*>): Long = (field(name, type) as Number).toLong()
            return ChatImageRecordSnapshot(
                    localId = number("a", java.lang.Long.TYPE),
                    messageId = number("o", java.lang.Long.TYPE),
                    talker = field("m", String::class.java) as? String ?: "",
                    total = number("d", java.lang.Integer.TYPE),
                    downloaded = number("c", java.lang.Integer.TYPE),
                    pathToken = field("e", String::class.java) as? String ?: "",
                    hdId = number("q", java.lang.Long.TYPE),
                    extra = field("t", String::class.java) as? String,
                    hevcPath = field("j", String::class.java) as? String ?: "",
                    midPath = field("f", String::class.java) as? String ?: "",
                    svrId = number("b", java.lang.Long.TYPE)
            )
        }
    }
}
