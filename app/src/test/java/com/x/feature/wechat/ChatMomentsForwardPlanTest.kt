package com.x.feature.wechat

import com.x.feature.wechat.ChatForwardTrace.Detail
import org.junit.Assert.*
import org.junit.Test

class ChatMomentsForwardPlanTest {
    @Test fun `文字按输入勾选顺序双换行拼接而不按时间排序`() {
        val first = message(8, content = "先勾选", time = 900)
        val second = message(2, content = "后勾选", time = 100)
        val plan = ChatMomentsForwardPlan.create(listOf(first, second))
        assertEquals("先勾选\n\n后勾选", plan.text)
        assertEquals(listOf(8L, 2L), plan.items.map { it.message.msgId })
    }

    @Test fun `非群聊普通文字保留看似发送者的首行前缀`() {
        val plan = ChatMomentsForwardPlan.create(listOf(message(1, content = "note:\n完整正文")))
        assertEquals("note:\n完整正文", plan.text)
    }

    @Test fun `群聊普通文字仅剥离收到消息的发送者前缀`() {
        val received = message(1, content = "sender:\n正文", talker = "room@chatroom")
        assertEquals("正文", ChatMomentsForwardPlan.create(listOf(received)).text)
        val sent = received.copy(isSend = 1, content = "note:\n自己的正文")
        assertEquals("note:\n自己的正文", ChatMomentsForwardPlan.create(listOf(sent)).text)
    }

    @Test fun `引用转为可读回复及引用原文并去除群发送者前缀`() {
        val xml = "sender:\n<msg><appmsg><title><![CDATA[回复 &amp; 正文]]></title><type>57</type>" +
                "<refermsg><type>1</type><content><![CDATA[原消息]]></content></refermsg></appmsg></msg>"
        val plan = ChatMomentsForwardPlan.create(listOf(message(1, 49, xml, "room@chatroom")))
        assertEquals("回复 & 正文\n\n引用：原消息", plan.text)
    }

    @Test fun `图文组合保留全部文字和图片的各自勾选顺序`() {
        val plan = ChatMomentsForwardPlan.create(listOf(message(8, 3), message(4, content = "甲"),
                message(3, 3), message(2, content = "乙")))
        assertEquals("甲\n\n乙", plan.text)
        assertEquals(listOf(8L, 3L), plan.images.map { it.message.msgId })
        assertNull(plan.video)
        assertNull(plan.card)
    }

    @Test fun `九图接受但十图整组拒绝`() {
        assertEquals(9, ChatMomentsForwardPlan.create((1L..9L).map { message(it, 3) }).images.size)
        fails("9张") { ChatMomentsForwardPlan.create((1L..10L).map { message(it, 3) }) }
    }

    @Test fun `文字与单视频接受且保留所有文字`() {
        val plan = ChatMomentsForwardPlan.create(listOf(message(3, content = "前"), message(2, 43),
                message(1, content = "后")))
        assertEquals("前\n\n后", plan.text)
        assertEquals(2L, plan.video?.message?.msgId)
        assertTrue(plan.images.isEmpty())
    }

    @Test fun `图片视频混合和多个视频均不跳项而是整组失败`() {
        fails("不能混合") { ChatMomentsForwardPlan.create(listOf(message(1, 3), message(2, 43))) }
        fails("1条视频") { ChatMomentsForwardPlan.create(listOf(message(1, 62), message(2, 43))) }
    }

    @Test fun `不支持项不能被过滤后只发其他内容`() {
        fails("不支持") { ChatMomentsForwardPlan.create(listOf(message(1), message(2, 34), message(3, 3))) }
    }

    @Test fun `原生链接音乐视频号只生成单卡片计划不生成摘要`() {
        for ((subtype, kind) in listOf(5 to ChatMomentsForwardPlan.Kind.LINK,
                92 to ChatMomentsForwardPlan.Kind.MUSIC, 51 to ChatMomentsForwardPlan.Kind.FINDER)) {
            val plan = ChatMomentsForwardPlan.create(listOf(message(1, 49, appmsg(subtype))))
            assertEquals(kind, plan.card?.kind)
            assertEquals("", plan.text)
        }
    }

    @Test fun `卡片与文字或其他卡片不能混合拼接`() {
        val card = message(1, 49, appmsg(5))
        fails("单条") { ChatMomentsForwardPlan.create(listOf(card, message(2))) }
        fails("单条") { ChatMomentsForwardPlan.create(listOf(card, message(2, 49, appmsg(92)))) }
    }

    @Test fun `未知卡片即使有标题链接也不会转摘要`() {
        fails("不会转成摘要") { ChatMomentsForwardPlan.create(listOf(message(1, 49, appmsg(33)))) }
    }

    @Test fun `显式实况与未知图片扩展类型拒绝而非取静态封面`() {
        for (marker in listOf("livePhoto", "live_photo", "motionphoto", "liveVideo")) {
            fails("不会降为静态图片") {
                ChatMomentsForwardPlan.create(listOf(message(1, 3, "<msg><img $marker=\"1\"/></msg>")))
            }
        }
        fails("不会降为静态图片") { ChatMomentsForwardPlan.create(listOf(message(1, 0x10003))) }
    }

    @Test fun `默认零值live节点仍为普通图片计划而未知配对保守拒绝`() {
        val ordinary = message(1, 3, "<msg><img><live size=\"0\" hdsize=\"0\" duration=\"0\" /></img></msg>")
        val plainItem = ChatMomentsForwardPlan.create(listOf(ordinary)).images.single()
        assertEquals(ChatMomentsForwardPlan.Kind.IMAGE, plainItem.kind)
        assertFalse(plainItem.live)
        for (live in listOf("<live hdsize=\"2\"/>", "<live size=\"-1\"/>", "<live unknown=\"0\"/>", "<live fileid=\"paired\"/>")) {
            fails("不会降为静态图片") {
                ChatMomentsForwardPlan.create(listOf(message(1, 3, "<msg><img>$live</img></msg>")))
            }
        }
    }

    @Test fun `空内容重复身份跨会话和缺失身份均整组拒绝`() {
        assertTrue(runCatching { ChatMomentsForwardPlan.create(emptyList()) }.isFailure)
        fails("空白文字") { ChatMomentsForwardPlan.create(listOf(message(1, content = " \n"))) }
        fails("重复") { ChatMomentsForwardPlan.create(listOf(message(1), message(1))) }
        fails("同一会话") { ChatMomentsForwardPlan.create(listOf(message(1), message(2, talker = "other"))) }
        fails("身份不完整") { ChatMomentsForwardPlan.create(listOf(message(0))) }
    }

    @Test fun `宿主完整集合即使按时间排序也按冻结勾选键重新组装`() {
        val first = message(9, time = 900)
        val second = message(1, time = 100)
        val order = listOf(ChatMomentsForwardPlan.key(first), ChatMomentsForwardPlan.key(second))
        assertEquals(listOf(9L, 1L), ChatMomentsForwardPlan.reorder(order, listOf(second, first)).map { it.msgId })
    }

    @Test fun `宿主集合遗漏重复多出或替换任一消息均不能提交`() {
        val first = message(1)
        val second = message(2)
        val order = listOf(ChatMomentsForwardPlan.key(first), ChatMomentsForwardPlan.key(second))
        for (current in listOf(listOf(first), listOf(first, first), listOf(first, second, message(3)),
                listOf(first, message(3)), listOf(first, message(2, talker = "other")))) {
            fails("集合与顺序记录不一致") { ChatMomentsForwardPlan.reorder(order, current) }
        }
    }

    @Test fun `实际计划拒绝均携带明确枚举且保持原异常类型`() {
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { ChatMomentsForwardPlan.create(emptyList()) }
        rejects(ChatForwardTrace.Reason.IDENTITY) { ChatMomentsForwardPlan.create(listOf(message(0))) }
        rejects(ChatForwardTrace.Reason.DUPLICATE) { ChatMomentsForwardPlan.create(listOf(message(1), message(1))) }
        rejects(ChatForwardTrace.Reason.SELECTION_CONTEXT) {
            ChatMomentsForwardPlan.create(listOf(message(1), message(2, talker = "other")))
        }
        rejects(ChatForwardTrace.Reason.EMPTY_TEXT) { ChatMomentsForwardPlan.create(listOf(message(1, content = "  "))) }
        rejects(ChatForwardTrace.Reason.COMBINATION) { ChatMomentsForwardPlan.create((1L..10L).map { message(it, 3) }) }
        rejects(ChatForwardTrace.Reason.COMBINATION) { ChatMomentsForwardPlan.create(listOf(message(1, 43), message(2, 62))) }
        rejects(ChatForwardTrace.Reason.COMBINATION) { ChatMomentsForwardPlan.create(listOf(message(1, 3), message(2, 43))) }
        rejects(ChatForwardTrace.Reason.COMBINATION) {
            ChatMomentsForwardPlan.create(listOf(message(1, 49, appmsg(5)), message(2)))
        }
        for (info in listOf(message(1, 34), message(1, 49, appmsg(33)), message(1, 0x10003))) {
            val error = runCatching { ChatMomentsForwardPlan.create(listOf(info)) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals(ChatForwardTrace.Reason.UNSUPPORTED, (error as ChatForwardReasoned).reason)
        }
    }

    @Test fun `重排的无顺序重复与快照变化分别枚举拒绝`() {
        val one = message(1)
        val two = message(2)
        val order = listOf(ChatMomentsForwardPlan.key(one), ChatMomentsForwardPlan.key(two))
        rejects(ChatForwardTrace.Reason.ORDER_UNAVAILABLE) { ChatMomentsForwardPlan.reorder(emptyList(), listOf(one)) }
        rejects(ChatForwardTrace.Reason.DUPLICATE) { ChatMomentsForwardPlan.reorder(order, listOf(one, one)) }
        rejects(ChatForwardTrace.Reason.DUPLICATE) { ChatMomentsForwardPlan.reorder(listOf(order[0], order[0]), listOf(one, two)) }
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { ChatMomentsForwardPlan.reorder(order, listOf(one)) }
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { ChatMomentsForwardPlan.reorder(order, listOf(one, message(3))) }
    }

    @Test fun `真实计划失败日志不携带正文会话与消息身份`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI, { _, line -> lines.add(line) })
        val messages = listOf(message(987654321, content = "私密正文", talker = "wxid_private"),
                message(987654322, 34, "私密路径/storage/video.mp4", "wxid_private"))
        trace.count(messages.size)
        trace.describe(messages.map { it.type })
        trace.at(ChatForwardTrace.Stage.COMBINE)
        val error = runCatching { ChatMomentsForwardPlan.create(messages) }.exceptionOrNull()!!
        trace.failure(error)
        assertTrue(lines.last().contains("reason=UNSUPPORTED"))
        val output = lines.joinToString("\n")
        for (private in listOf("私密", "storage", "wxid_private", "987654321", "987654322")) {
            assertFalse(output, output.contains(private))
        }
    }

    @Test fun `普通单图菜单不因缺失或不完整元数据静默消失且准备仍严格拒绝`() {
        val ordinary = message(1, 3, "<msg><img><live size=\"0\" hdsize=\"0\" duration=\"0\" /></img></msg>")
        assertTrue(ChatMomentsForwardPlan.acceptsSingle(ordinary) { error("图片不应检查卡片") })
        assertEquals(ChatMomentsForwardPlan.Kind.IMAGE, ChatMomentsForwardPlan.create(listOf(ordinary)).images.single().kind)
        for (content in listOf("", "正文", "<msg><img", "<msg/>")) {
            val image = ordinary.copy(content = content)
            assertTrue(content, ChatMomentsForwardPlan.acceptsSingle(image) { error("图片不应检查卡片") })
            assertFalse(content, (ChatMediaPolicy.imageMetadataRejection(content, null) == null))
            if (content.startsWith("<")) {
                fails("图片XML") { ChatMomentsForwardPlan.create(listOf(image)) }
            }
        }
    }

    @Test fun `单图菜单接受有效实况但拒绝扩展类型半配对与缺失身份`() {
        for (xml in listOf("<msg><img livePhoto=\"1\"/></msg>",
                "<msg><img><live size=\"0\" fileid=\"pair\"/></img></msg>",
                "<msg><img><live unknown=\"0\"/></img></msg>")) {
            assertFalse(xml, ChatMomentsForwardPlan.acceptsSingle(message(1, 3, xml)) { true })
        }
        val liveXml = "<msg><img><live size=\"1\"/></img></msg>"
        assertTrue(ChatMomentsForwardPlan.acceptsSingle(message(1, 3, liveXml)) { true })
        assertTrue(ChatMomentsForwardPlan.create(listOf(message(1, 3, liveXml))).images.single().live)
        for (image in listOf(message(1, 0x10003), message(1, 0x20003), message(0, 3), message(1, 3, talker = ""))) {
            assertFalse(ChatMomentsForwardPlan.acceptsSingle(image) { true })
        }
        assertFalse(ChatMomentsForwardPlan.acceptsSingle(null) { true })
        val room = message(1, 3, "sender:\n<msg><img><live size=\"1\"/></img></msg>", "room@chatroom")
        assertTrue(ChatMomentsForwardPlan.acceptsSingle(room) { true })
        assertTrue(ChatMomentsForwardPlan.create(listOf(room)).images.single().live)
    }

    @Test fun `非图片单条菜单沿用原计划和卡片支持校验`() {
        assertTrue(ChatMomentsForwardPlan.acceptsSingle(message(1)) { false })
        assertFalse(ChatMomentsForwardPlan.acceptsSingle(message(1, content = "  ")) { true })
        assertTrue(ChatMomentsForwardPlan.acceptsSingle(message(1, 43)) { false })
        assertFalse(ChatMomentsForwardPlan.acceptsSingle(message(1, 34)) { true })
        val card = message(1, 49, appmsg(5))
        assertFalse(ChatMomentsForwardPlan.acceptsSingle(card) { false })
        assertTrue(ChatMomentsForwardPlan.acceptsSingle(card) { it.kind == ChatMomentsForwardPlan.Kind.LINK })
    }

    @Test fun `图片扩展类型在元数据扫描前以固定明细拒绝且异常契约不变`() {
        for (type in listOf(0x10003, 0x20003, -65533)) {
            val error = runCatching {
                ChatMomentsForwardPlan.create(listOf(message(1, type, "<!DOCTYPE msg><msg><img/></msg>")))
            }.exceptionOrNull()!!
            assertTrue(error is IllegalStateException)
            assertTrue(error is ChatForwardException)
            assertEquals(ChatForwardTrace.Reason.UNSUPPORTED, (error as ChatForwardReasoned).reason)
            assertEquals(Detail.IMAGE_EXTENDED_TYPE, error.detail)
            assertEquals("聊天实况或未知图片类型暂不能确认，不会降为静态图片", error.message)
            assertNull(error.cause)
        }
    }

    @Test fun `普通图片保留UNKNOWN拒绝且XML异常文案与实况拒绝明确区分`() {
        val liveMessage = "聊天实况或未知图片类型暂不能确认，不会降为静态图片"
        val cases = listOf(
                Triple("<msg><img/>${" ".repeat(1_048_576)}</msg>", Detail.IMAGE_XML_LIMIT,
                        "图片XML超出安全大小限制，未转发任何消息"),
                Triple("<!DOCTYPE msg><msg><img/></msg>", Detail.IMAGE_XML_DECLARATION,
                        "图片XML包含不支持的声明，未转发任何消息"),
                Triple("<msg><img", Detail.IMAGE_XML_PARSE, "图片XML解析失败，未转发任何消息"),
                Triple("<msg/>", Detail.IMAGE_XML_MISSING_IMG, "图片XML缺少img节点，未转发任何消息"),
                Triple("<msg><img><live><live/></live></img></msg>", Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE, liveMessage),
                Triple("<msg><img livePhoto=\"0\"/></msg>", Detail.IMAGE_LIVE_MARKER, liveMessage),
                Triple("<msg><img><live size=\"0\" fileid=\"pair\"/></img></msg>", Detail.IMAGE_LIVE_NUMBER, liveMessage),
                Triple("<msg><img><live unknown=\"0\"/></img></msg>", Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE, liveMessage),
                Triple("<msg><img><live>text</live></img></msg>", Detail.IMAGE_LIVE_TEXT, liveMessage))
        for ((xml, detail, expectedMessage) in cases) {
            val lines = mutableListOf<String>()
            val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI, { _, line -> lines.add(line) })
            trace.at(ChatForwardTrace.Stage.COMBINE)
            val error = runCatching {
                ChatMomentsForwardPlan.create(listOf(message(9), message(1, 3, xml), message(3, 3)))
            }.exceptionOrNull()!!
            assertTrue(error is ChatForwardException)
            assertEquals(ChatForwardTrace.Reason.UNSUPPORTED, (error as ChatForwardReasoned).reason)
            assertEquals(detail, error.detail)
            assertEquals(expectedMessage, error.message)
            assertNull(error.cause)
            assertFalse((ChatMediaPolicy.imageMetadataRejection(xml, null) == null))
            trace.failure(java.lang.reflect.InvocationTargetException(error))
            assertTrue(lines.last().contains("stage=COMBINE reason=UNSUPPORTED"))
            assertTrue(lines.last().endsWith(" detail=$detail"))
            assertEquals(1, lines.count { it.contains("terminal=") })
        }
    }

    @Test fun `非XML图片保持原计划行为但不能据此通过实际媒体校验`() {
        for (content in listOf("", "正文", " \n正文", "x<!DOCTYPE msg>", "x".repeat(1_048_577))) {
            val plan = ChatMomentsForwardPlan.create(listOf(message(1, 3, content)))
            assertEquals(listOf(1L), plan.images.map { it.message.msgId })
            assertFalse((ChatMediaPolicy.imageMetadataRejection(content, null) == null))
        }
        val ordinary = "<msg><img><live size=\"0\" hdsize=\"0\" duration=\"0\" stillimagetimems=\"0\" " +
                "md5=\"\" fileid=\"\" hdmd5=\"\" hdfileid=\"\"/></img></msg>"
        val plan = ChatMomentsForwardPlan.create(listOf(message(9, 3, ordinary), message(3, content = "保留文字"),
                message(1, 3, ordinary)))
        assertEquals(listOf(9L, 3L, 1L), plan.items.map { it.message.msgId })
        assertEquals(listOf(9L, 1L), plan.images.map { it.message.msgId })
        assertEquals("保留文字", plan.text)
    }

    @Test fun `多图仍首个失败整组终止且不新增trace事件或泄露结构键值`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI, { _, line -> lines.add(line) })
        trace.at(ChatForwardTrace.Stage.COMBINE)
        val messages = listOf(message(1, 3, "<msg><img/></msg>"),
                message(987654321, 3, "<msg><img><live private_marker=\"/storage/private wxid_private\"/></img></msg>", "friend"),
                message(3, 3, "<msg><img><live size=\"1\"/></img></msg>"))
        val before = lines.toList()
        val error = runCatching { ChatMomentsForwardPlan.create(messages) }.exceptionOrNull()!!
        assertEquals(before, lines)
        assertEquals(Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE, (error as ChatForwardReasoned).detail)
        assertNull(error.cause)
        trace.failure(error)
        trace.failure(error)
        assertEquals(1, lines.count { it.contains("terminal=") })
        assertTrue(lines.last().contains("stage=COMBINE reason=UNSUPPORTED"))
        assertTrue(lines.last().contains("detail=IMAGE_LIVE_UNKNOWN_ATTRIBUTE"))
        for (private in listOf("private_marker", "/storage", "wxid_private", "987654321", "friend")) {
            assertFalse(lines.joinToString(), lines.joinToString().contains(private))
            assertFalse(error.message.orEmpty().contains(private))
        }
    }

    @Test fun `群聊正文去前缀后沿相同分类且身份校验优先级不改变`() {
        val image = message(1, 3, "sender:\n<msg><img><live size=\"-1\"/></img></msg>", "room@chatroom")
        val error = runCatching { ChatMomentsForwardPlan.create(listOf(image)) }.exceptionOrNull()!!
        assertEquals(Detail.IMAGE_LIVE_NUMBER, (error as ChatForwardReasoned).detail)
        val missing = runCatching { ChatMomentsForwardPlan.create(listOf(image.copy(msgId = 0))) }.exceptionOrNull()!!
        assertEquals(ChatForwardTrace.Reason.IDENTITY, (missing as ChatForwardReasoned).reason)
        assertNull(missing.detail)
        val duplicate = runCatching { ChatMomentsForwardPlan.create(listOf(image, image)) }.exceptionOrNull()!!
        assertEquals(ChatForwardTrace.Reason.DUPLICATE, (duplicate as ChatForwardReasoned).reason)
        assertNull(duplicate.detail)
        val video = ChatMomentsForwardPlan.create(listOf(message(9, 43), message(3, content = "视频文字")))
        assertEquals(9L, video.video?.message?.msgId)
        assertEquals("视频文字", video.text)
    }

    @Test fun `三种实况序列化形式均进入实况计划且半配对数值异常拒绝降级`() {
        val forms = listOf(
                "<live size=\"900\" duration=\"1500\" md5=\"abc\" fileid=\"pair\"></live>",
                "<live size=\"900\" duration=\"1500\"/>",
                "<live><duration>1500</duration><size>900</size><md5>abc</md5><fileid>pair</fileid>" +
                        "<hdsize>0</hdsize><hdmd5></hdmd5><hdfileid></hdfileid><stillimagetimems>200</stillimagetimems></live>")
        for (live in forms) {
            val xml = "<msg><img>$live</img></msg>"
            val plan = ChatMomentsForwardPlan.create(listOf(message(1, 3, xml)))
            assertTrue(live, plan.images.single().live)
            assertEquals(ChatMomentsForwardPlan.Kind.IMAGE, plan.images.single().kind)
            assertEquals(900L, ChatMediaPolicy.livePhotoSpec(xml, null)?.size)
            assertTrue(ChatMomentsForwardPlan.acceptsSingle(message(1, 3, xml)) { error("图片不应检查卡片") })
        }
        for (bad in listOf("<live size=\"0\" duration=\"1500\" fileid=\"pair\"></live>",
                "<live><size>-1</size><duration>1500</duration></live>")) {
            fails("不会降为静态图片") {
                ChatMomentsForwardPlan.create(listOf(message(1, 3, "<msg><img>$bad</img></msg>")))
            }
        }
    }

    private fun rejects(reason: ChatForwardTrace.Reason, action: () -> Unit) {
        val error = runCatching(action).exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error is ChatForwardReasoned)
        assertEquals(reason, (error as ChatForwardReasoned).reason)
    }

    private fun appmsg(type: Int): String = "<msg><appmsg><title>原生标题</title><type>$type</type>" +
            "<url>https://example.test/item</url></appmsg></msg>"

    private fun message(id: Long, type: Int = 1, content: String = "正文", talker: String = "friend", time: Long = id) =
            ChatBinding.MessageInfo(time, type, 0, talker, content, "media", id, Any())

    private fun fails(text: String, action: () -> Unit) {
        val error = runCatching(action).exceptionOrNull()
        assertNotNull(error)
        assertTrue(error?.message.orEmpty(), error?.message.orEmpty().contains(text))
    }
}
