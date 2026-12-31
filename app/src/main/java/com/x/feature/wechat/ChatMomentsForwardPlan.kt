package com.x.feature.wechat

import com.x.feature.wechat.ChatForwardTrace.Detail
import com.x.feature.wechat.ChatForwardTrace.Reason

/** 聊天消息到朋友圈编辑器的完整内容计划。 */
internal object ChatMomentsForwardPlan {
    data class Key(val talker: String, val id: Long)
    enum class Kind { TEXT, IMAGE, VIDEO, LINK, MUSIC, FINDER }
    data class Item(val message: ChatBinding.MessageInfo, val kind: Kind, val text: String = "", val live: Boolean = false)
    data class Plan(val items: List<Item>, val text: String) {
        val images: List<Item> get() = items.filter { it.kind == Kind.IMAGE }
        val video: Item? get() = items.singleOrNull { it.kind == Kind.VIDEO }
        val card: Item? get() = items.singleOrNull()?.takeIf { it.kind in CARDS }
    }

    fun key(info: ChatBinding.MessageInfo): Key {
        val talker = info.talker.orEmpty()
        validate(talker.isNotBlank() && info.msgId > 0L, Reason.IDENTITY, "消息身份不完整，无法转发")
        return Key(talker, info.msgId)
    }

    fun acceptsSingle(info: ChatBinding.MessageInfo?, supportsCard: (Item) -> Boolean): Boolean {
        if (info == null) return false
        return runCatching {
            if (ChatMediaPolicy.plainImageType(info.type)) {
                key(info)
                val body = ChatBinding.stripSenderPrefix(info.content)
                ChatMediaPolicy.imageMenuCandidate(body)
            } else {
                create(listOf(info)).card?.let(supportsCard) ?: true
            }
        }.getOrDefault(false)
    }

    fun create(messages: List<ChatBinding.MessageInfo>): Plan {
        validate(messages.isNotEmpty(), Reason.SELECTION_CHANGED, "没有勾选消息")
        val keys = messages.map(::key)
        validate(keys.distinct().size == keys.size, Reason.DUPLICATE, "消息集合存在重复，无法转发")
        validate(keys.map { it.talker }.distinct().size == 1, Reason.SELECTION_CONTEXT, "消息不属于同一会话")
        val items = messages.map(::item)
        val cards = items.count { it.kind in CARDS }
        validate(cards == 0 || items.size == 1, Reason.COMBINATION, "原生卡片仅支持单条转发，不能与其他消息组合")
        val images = items.count { it.kind == Kind.IMAGE }
        val videos = items.count { it.kind == Kind.VIDEO }
        validate(images <= 9, Reason.COMBINATION, "朋友圈最多支持9张图片，未转发任何消息")
        validate(videos <= 1, Reason.COMBINATION, "一次只能转发1条视频，未转发任何消息")
        validate(images == 0 || videos == 0, Reason.COMBINATION, "图片和视频不能混合转发，未转发任何消息")
        return Plan(items.toList(), items.filter { it.kind == Kind.TEXT }.joinToString("\n\n") { it.text })
    }

    fun reorder(order: List<Key>, current: List<ChatBinding.MessageInfo>): List<ChatBinding.MessageInfo> {
        val keys = current.map(::key)
        val mismatch = "当前勾选集合与顺序记录不一致，请退出多选后重新勾选"
        validate(order.isNotEmpty(), Reason.ORDER_UNAVAILABLE, mismatch)
        validate(order.distinct().size == order.size && keys.distinct().size == keys.size, Reason.DUPLICATE, mismatch)
        validate(keys.size == order.size && keys.toSet() == order.toSet(), Reason.SELECTION_CHANGED, mismatch)
        val byKey = current.associateBy(::key)
        return order.map { byKey.getValue(it) }
    }

    private fun item(info: ChatBinding.MessageInfo): Item {
        val body = if (info.isRoom) MessageXml.bodyOf(info.content, info.isSend) else info.content.orEmpty()
        val base = info.type and 0xffff
        var live = false
        if (base == 3) {
            val imageBody = ChatBinding.stripSenderPrefix(info.content)
            if (ChatMediaPolicy.plainImageType(info.type) &&
                    ChatMediaPolicy.livePhotoSpec(imageBody, null) != null) {
                live = true
            } else {
                val rejection = if (!ChatMediaPolicy.plainImageType(info.type)) Detail.IMAGE_EXTENDED_TYPE
                        else ChatMediaPolicy.imagePlanRejection(imageBody)
                if (rejection != null) {
                    throw ChatForwardException(Reason.UNSUPPORTED, ChatMediaPolicy.imageRejectionMessage(rejection), detail = rejection)
                }
            }
        }
        val kind = when {
            info.type == 1 -> Kind.TEXT
            info.type == 3 -> Kind.IMAGE
            info.type == 43 || info.type == 62 -> Kind.VIDEO
            base == 49 -> when (MessageXml.appMsgSubtype(body)) {
                57 -> Kind.TEXT
                5 -> Kind.LINK
                3, 76, 92 -> Kind.MUSIC
                51 -> Kind.FINDER
                else -> throw ChatForwardException(Reason.UNSUPPORTED, "这类原生卡片尚未适配，不会转成摘要")
            }
            else -> throw ChatForwardException(Reason.UNSUPPORTED, "包含不支持的消息类型，未转发任何消息")
        }
        val text = if (kind == Kind.TEXT) {
            if (base == 49) MessageXml.quoteDisplayText(body) else body
        } else ""
        validate(kind != Kind.TEXT || text.isNotBlank(), Reason.EMPTY_TEXT, "包含空白文字消息，未转发任何消息")
        return Item(info, kind, text, live)
    }

    private fun validate(valid: Boolean, reason: Reason, message: String) {
        if (!valid) throw ChatForwardValidationException(reason, message)
    }

    private val CARDS = setOf(Kind.LINK, Kind.MUSIC, Kind.FINDER)
}

/** 由实际勾选变更维护的顺序与提交快照。 */
internal class ChatSelectionOrder<K> {
    data class Frozen<K>(val keys: List<K>, val revision: Long)
    private val selected = LinkedHashSet<K>()
    private var reliable = false
    private var invalidReason = Reason.ORDER_UNAVAILABLE
    private var revision = 0L

    @Synchronized
    fun observe(before: List<K>, after: List<K>) {
        if (before.isEmpty()) {
            selected.clear()
            reliable = true
        }
        val beforeSet = before.toSet()
        val afterSet = after.toSet()
        val added = afterSet - beforeSet
        val removed = beforeSet - afterSet
        when {
            beforeSet.size != before.size || afterSet.size != after.size -> invalidate(Reason.DUPLICATE)
            !reliable -> return
            selected != beforeSet || added.size + removed.size > 1 -> invalidate(Reason.ORDER_UNRELIABLE)
            added.isNotEmpty() || removed.isNotEmpty() -> {
                removed.forEach(selected::remove)
                added.forEach(selected::add)
                revision++
            }
        }
    }

    @Synchronized
    fun freeze(current: List<K>): Frozen<K> {
        val reason = when {
            current.distinct().size != current.size -> Reason.DUPLICATE
            !reliable -> invalidReason
            current.isEmpty() || selected != current.toSet() -> Reason.SELECTION_CHANGED
            else -> null
        }
        if (reason != null) throw ChatForwardException(reason, "无法确认实际勾选顺序，请退出多选后重新勾选")
        return Frozen(selected.toList(), revision)
    }

    @Synchronized
    fun matches(frozen: Frozen<K>, current: List<K>): Boolean = reliable && revision == frozen.revision &&
            current.distinct().size == current.size && frozen.keys.toSet() == current.toSet() &&
            selected.toList() == frozen.keys

    @Synchronized
    fun checkCurrent(frozen: Frozen<K>, current: List<K>) {
        val reason = when {
            current.distinct().size != current.size -> Reason.DUPLICATE
            !reliable -> invalidReason
            !matches(frozen, current) -> Reason.SELECTION_CHANGED
            else -> null
        }
        if (reason != null) throw ChatForwardException(reason, "勾选内容已改变，请重新操作")
    }

    @Synchronized
    fun invalidate(reason: Reason = Reason.ORDER_UNRELIABLE) {
        reliable = false
        invalidReason = reason
        selected.clear()
        revision++
    }
}

/** 准备任务与原生编辑器对临时媒体的持有状态。 */
internal class ChatMomentsMediaLease {
    private var canceled = false
    private var workerDone = false
    private var handedToHost = false
    private var cleanupClaimed = false

    @Synchronized fun isCanceled(): Boolean = canceled
    @Synchronized fun isHandedToHost(): Boolean = handedToHost
    @Synchronized fun cancel() { canceled = true }
    @Synchronized fun finishWorker() { workerDone = true }

    @Synchronized fun beginHandoff(): Boolean {
        if (canceled || !workerDone || handedToHost || cleanupClaimed) return false
        handedToHost = true
        return true
    }

    @Synchronized fun handoffFailed() { handedToHost = false }

    @Synchronized fun hostClosed() {
        handedToHost = false
        canceled = true
    }

    @Synchronized fun claimCleanup(): Boolean {
        if (!canceled || !workerDone || handedToHost || cleanupClaimed) return false
        cleanupClaimed = true
        return true
    }
}
