package com.x.feature.wechat

/** 群消息中的 @ 标记：@所有人（含群公告）与 @我 相互独立。 */
internal data class AtMentionFlags(val atAll: Boolean, val atMe: Boolean)

/** 从 atuserlist 或正文解析群消息的 @ 标记。 */
internal object AtMentionClassifier {
    const val NOTIFY_ALL = "notify@all"
    const val ANNOUNCE_ALL = "announcement@all"
    private const val AT_USER_LIST_OPEN = "<atuserlist>"
    private const val AT_USER_LIST_CLOSE = "</atuserlist>"

    fun parseAtUsersFromXml(xml: String?): List<String> {
        if (xml.isNullOrBlank()) return emptyList()
        val open = xml.indexOf(AT_USER_LIST_OPEN)
        val raw = if (open >= 0) {
            val start = open + AT_USER_LIST_OPEN.length
            val close = xml.indexOf(AT_USER_LIST_CLOSE, start)
            if (close < 0) return emptyList()
            xml.substring(start, close)
        } else {
            if ('<' in xml) return emptyList()
            xml
        }
        return raw.replace("<![CDATA[", "").replace("]]>", "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
    }

    fun fromAtUsers(atUsers: List<String>, content: String?, selfWxid: String?): AtMentionFlags {
        val tokenAll = atUsers.any { it == NOTIFY_ALL || it == ANNOUNCE_ALL }
        val textAll = atUsers.isEmpty() && content?.contains("@所有人") == true
        val me = !selfWxid.isNullOrBlank() && atUsers.contains(selfWxid)
        return AtMentionFlags(atAll = tokenAll || textAll, atMe = me)
    }

    fun fromMsgSourceMap(map: Map<*, *>?, content: String?, selfWxid: String?): AtMentionFlags {
        val raw = (map?.get(".msgsource.atuserlist") ?: map?.get("msgsource.atuserlist")) as? String
        val users = parseAtUsersFromXml(raw)
        return fromAtUsers(users, content, selfWxid)
    }
}

/** 屏蔽群 @ 通知的命中判定；只决定是否拦截系统通知，不影响会话未读与列表角标。 */
internal object AtNotificationPolicy {
    fun shouldBlock(
            masterEnabled: Boolean,
            isGroup: Boolean,
            mention: AtMentionFlags,
            isMuted: Boolean,
            blockAtAll: Boolean,
            blockAtMuteMe: Boolean,
            blockAtMe: Boolean
    ): Boolean {
        if (!masterEnabled || !isGroup) return false
        if (mention.atAll && blockAtAll) return true
        if (mention.atMe && (blockAtMe || (blockAtMuteMe && isMuted))) return true
        return false
    }

    fun hasAnyRuleEnabled(blockAtAll: Boolean, blockAtMuteMe: Boolean, blockAtMe: Boolean): Boolean =
            blockAtAll || blockAtMuteMe || blockAtMe
}

/** 入库消息后等待通知入口匹配的短期缓存；非破坏读取避免双通知入口互相消费。 */
internal class AtNotificationPendingStore(
        private val ttlMillis: Long = 20_000L,
        private val maxTotal: Int = 256,
        private val maxPerTalker: Int = 16
) {
    data class Entry(
            val rawContent: String,
            val mention: AtMentionFlags,
            val isMuted: Boolean,
            val capturedAt: Long
    )

    private val lock = Any()
    private val queues = LinkedHashMap<String, ArrayDeque<Entry>>()
    private var totalCount = 0

    fun record(
            talker: String,
            rawContent: String,
            mention: AtMentionFlags,
            isMuted: Boolean,
            now: Long = System.currentTimeMillis()
    ) {
        if (talker.isBlank()) return
        synchronized(lock) {
            purgeLocked(now)
            val queue = queues.getOrPut(talker) { ArrayDeque() }
            queue.addLast(Entry(rawContent, mention, isMuted, now))
            totalCount++
            while (queue.size > maxPerTalker) {
                queue.removeFirst()
                totalCount--
            }
            while (totalCount > maxTotal) {
                val eldestKey = queues.keys.firstOrNull() ?: break
                val eldest = queues[eldestKey]
                if (eldest == null || eldest.isEmpty()) {
                    queues.remove(eldestKey)
                    continue
                }
                eldest.removeFirst()
                totalCount--
                if (eldest.isEmpty()) queues.remove(eldestKey)
            }
        }
    }

    fun peek(talker: String, rawContent: String, now: Long = System.currentTimeMillis()): Entry? {
        synchronized(lock) {
            purgeLocked(now)
            val queue = queues[talker] ?: return null
            return queue.lastOrNull { it.rawContent == rawContent }
        }
    }

    fun clear() {
        synchronized(lock) {
            queues.clear()
            totalCount = 0
        }
    }

    private fun purgeLocked(now: Long) {
        val iterator = queues.entries.iterator()
        while (iterator.hasNext()) {
            val queue = iterator.next().value
            while (queue.firstOrNull()?.let { now - it.capturedAt > ttlMillis } == true) {
                queue.removeFirst()
                totalCount--
            }
            if (queue.isEmpty()) iterator.remove()
        }
    }
}
