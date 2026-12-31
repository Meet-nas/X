package com.x.feature.wechat

import org.junit.Assert.*
import org.junit.Test

class ChatMultiSelectBridgeTest {
    @Test fun `真实勾选顺序不受宿主集合枚举顺序影响`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(9))
        order.observe(listOf(9), listOf(2, 9))
        order.observe(listOf(2, 9), listOf(5, 9, 2))
        assertEquals(listOf(9, 2, 5), order.freeze(listOf(2, 5, 9)).keys)
    }

    @Test fun `取消移除而重新勾选追加到末尾`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(9))
        order.observe(listOf(9), listOf(9, 2))
        order.observe(listOf(9, 2), listOf(2))
        order.observe(listOf(2), listOf(9, 2))
        assertEquals(listOf(2, 9), order.freeze(listOf(2, 9)).keys)
    }

    @Test fun `中途接管不能把已有多选集合冒充勾选顺序`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(listOf(1), listOf(1, 2))
        assertTrue(runCatching { order.freeze(listOf(1, 2)) }.isFailure)
    }

    @Test fun `一次事件改变多项或宿主跳过事件均拒绝可靠顺序`() {
        val multiple = ChatSelectionOrder<Int>()
        multiple.observe(emptyList(), listOf(1, 2))
        assertTrue(runCatching { multiple.freeze(listOf(1, 2)) }.isFailure)
        val missed = ChatSelectionOrder<Int>()
        missed.observe(emptyList(), listOf(1))
        missed.observe(listOf(1, 2), listOf(1, 2, 3))
        assertTrue(runCatching { missed.freeze(listOf(1, 2, 3)) }.isFailure)
    }

    @Test fun `相同集合在冻结后取消再选也使旧快照失效`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(1))
        order.observe(listOf(1), listOf(1, 2))
        val frozen = order.freeze(listOf(1, 2))
        assertTrue(order.matches(frozen, listOf(2, 1)))
        order.observe(listOf(1, 2), listOf(1))
        order.observe(listOf(1), listOf(1, 2))
        assertFalse(order.matches(frozen, listOf(1, 2)))
    }

    @Test fun `宿主拒绝新勾选时不产生虚假的追加或失效`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(1))
        val frozen = order.freeze(listOf(1))
        order.observe(listOf(1), listOf(1))
        assertTrue(order.matches(frozen, listOf(1)))
    }

    @Test fun `完整当前集合多出遗漏或含重复均不能冻结`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(1))
        order.observe(listOf(1), listOf(1, 2))
        for (current in listOf(listOf(1), listOf(1, 2, 3), listOf(1, 1))) {
            assertTrue(runCatching { order.freeze(current) }.isFailure)
        }
    }

    @Test fun `清空或退出后旧快照不能复活而新空集合事件可重新建立顺序`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(1))
        val frozen = order.freeze(listOf(1))
        order.invalidate()
        assertFalse(order.matches(frozen, listOf(1)))
        assertTrue(runCatching { order.freeze(listOf(1)) }.isFailure)
        order.observe(emptyList(), listOf(2))
        assertEquals(listOf(2), order.freeze(listOf(2)).keys)
    }

    @Test fun `后台读取完整集合但始终沿冻结事件顺序组装`() {
        val first = message(9)
        val second = message(1)
        val selection = ChatMultiSelectBridge.Selection(listOf(key(first), key(second)), { true },
                { listOf(second, first) }, {})
        assertEquals(listOf(9L, 1L), selection.read().map { it.msgId })
    }

    @Test fun `准备期间勾选变化或完整集合缺项拒绝且不退出多选`() {
        var exited = false
        var current = true
        val info = message(1)
        val changed = ChatMultiSelectBridge.Selection(listOf(key(info)), { current }, {
            current = false
            listOf(info)
        }, { exited = true })
        assertTrue(runCatching { changed.read() }.isFailure)
        assertTrue(runCatching { changed.exit() }.isFailure)
        assertFalse(exited)
        val missing = ChatMultiSelectBridge.Selection(listOf(key(info), key(message(2))), { true },
                { listOf(info) }, { exited = true })
        assertTrue(runCatching { missing.read() }.isFailure)
        assertFalse(exited)
    }

    @Test fun `退出原生多选最多一次且退出后快照不可再次提交`() {
        var exits = 0
        val info = message(1)
        val selection = ChatMultiSelectBridge.Selection(listOf(key(info)), { true }, { listOf(info) }, { exits++ })
        selection.read()
        selection.exit()
        assertFalse(selection.isCurrent())
        assertTrue(runCatching { selection.exit() }.isFailure)
        assertTrue(runCatching { selection.read() }.isFailure)
        assertEquals(1, exits)
    }

    @Test fun `宿主退出抛错后也不会再次调用退出入口`() {
        var exits = 0
        val info = message(1)
        val selection = ChatMultiSelectBridge.Selection(listOf(key(info)), { true }, { listOf(info) }, {
            exits++
            error("宿主退出失败")
        })
        assertTrue(runCatching { selection.exit() }.isFailure)
        assertFalse(selection.isCurrent())
        assertTrue(runCatching { selection.exit() }.isFailure)
        assertTrue(runCatching { selection.read() }.isFailure)
        assertEquals(1, exits)
    }

    @Test fun `读取完整集合时的宿主异常不被转成空集合或部分提交`() {
        var exited = false
        val info = message(1)
        val selection = ChatMultiSelectBridge.Selection(listOf(key(info)), { true }, {
            error("宿主查询失败")
        }, { exited = true })
        assertTrue(runCatching { selection.read() }.isFailure)
        assertFalse(exited)
    }

    @Test fun `聊天转圈必须同时满足模块父子开关且关闭使旧选择立即失效`() {
        val parent = WeChatFeatures.FAKE_SNS_FORWARD.configKey
        val child = com.x.config.XSettings.KEY_CHAT_MOMENTS_FORWARD
        val module = com.x.config.XConfig.KEY_ENABLED
        assertFalse(ChatMomentsForwardRuntime.enabled(FakeConfig()))
        assertTrue(ChatMomentsForwardRuntime.enabled(FakeConfig(mapOf(module to true, parent to true))))
        for (moduleOn in listOf(false, true)) for (parentOn in listOf(false, true)) for (childOn in listOf(false, true)) {
            val config = FakeConfig(mapOf(module to moduleOn, parent to parentOn, child to childOn))
            assertEquals(moduleOn && parentOn && childOn, ChatMomentsForwardRuntime.enabled(config))
        }
        for (disabled in listOf(module, parent, child)) {
            val values = mutableMapOf<String, Any>(module to true, parent to true, child to true)
            val config = FakeConfig(values)
            val info = message(1)
            var exits = 0
            val selected = ChatMultiSelectBridge.Selection(listOf(key(info)),
                    { ChatMomentsForwardRuntime.enabled(config) }, { listOf(info) }, { exits++ })
            assertTrue(selected.isCurrent())
            values[disabled] = false
            assertFalse(selected.isCurrent())
            assertTrue(runCatching { selected.read() }.isFailure)
            assertTrue(runCatching { selected.exit() }.isFailure)
            assertEquals(0, exits)
        }
    }

    @Test fun `关闭聊天子开关不会关闭原朋友圈或独立视频转语音`() {
        val config = FakeConfig(mapOf(WeChatFeatures.FAKE_SNS_FORWARD.configKey to true,
                WeChatFeatures.VIDEO_TO_VOICE.configKey to true,
                com.x.config.XSettings.KEY_CHAT_MOMENTS_FORWARD to false))
        assertFalse(ChatMomentsForwardRuntime.enabled(config))
        assertTrue(FeatureSwitch.on(config, WeChatFeatures.FAKE_SNS_FORWARD.configKey, false))
        assertTrue(FeatureSwitch.on(config, WeChatFeatures.VIDEO_TO_VOICE.configKey, false))
    }

    @Test fun `顺序不可建立漏事件批量变化与重复身份各有枚举原因`() {
        val absent = ChatSelectionOrder<Int>()
        rejects(ChatForwardTrace.Reason.ORDER_UNAVAILABLE) { absent.freeze(listOf(1)) }
        absent.observe(listOf(1), listOf(1, 2))
        rejects(ChatForwardTrace.Reason.ORDER_UNAVAILABLE) { absent.freeze(listOf(1, 2)) }
        val missed = ChatSelectionOrder<Int>()
        missed.observe(emptyList(), listOf(1))
        missed.observe(listOf(1, 2), listOf(1, 2, 3))
        rejects(ChatForwardTrace.Reason.ORDER_UNRELIABLE) { missed.freeze(listOf(1, 2, 3)) }
        val multiple = ChatSelectionOrder<Int>()
        multiple.observe(emptyList(), listOf(1, 2))
        rejects(ChatForwardTrace.Reason.ORDER_UNRELIABLE) { multiple.freeze(listOf(1, 2)) }
        val duplicate = ChatSelectionOrder<Int>()
        duplicate.observe(emptyList(), listOf(1, 1))
        rejects(ChatForwardTrace.Reason.DUPLICATE) { duplicate.freeze(listOf(1)) }
        val repeated = ChatSelectionOrder<Int>()
        repeated.observe(emptyList(), listOf(1))
        repeated.observe(listOf(1), listOf(1, 2))
        repeated.observe(listOf(1), listOf(1, 2))
        rejects(ChatForwardTrace.Reason.ORDER_UNRELIABLE) { repeated.freeze(listOf(1, 2)) }
    }

    @Test fun `观察失败原因保留至提交但观察期间不创建任务日志`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(1))
        order.invalidate(ChatForwardTrace.Reason.IDENTITY)
        order.observe(listOf(1), listOf(1, 2))
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI, { _, line -> lines.add(line) })
        trace.at(ChatForwardTrace.Stage.SELECT)
        val error = runCatching { order.freeze(listOf(1, 2)) }.exceptionOrNull()!!
        trace.failure(error)
        assertEquals(2, lines.size)
        assertTrue(lines.last().contains("stage=SELECT reason=IDENTITY"))
        assertEquals(1, lines.map { it.substringAfter("sample=").substringBefore(' ') }.distinct().size)
    }

    @Test fun `快照变化和重复集合均有确定拒绝原因`() {
        val order = ChatSelectionOrder<Int>()
        order.observe(emptyList(), listOf(1))
        val frozen = order.freeze(listOf(1))
        rejects(ChatForwardTrace.Reason.DUPLICATE) { order.freeze(listOf(1, 1)) }
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { order.freeze(listOf(1, 2)) }
        rejects(ChatForwardTrace.Reason.DUPLICATE) { order.checkCurrent(frozen, listOf(1, 1)) }
        order.observe(listOf(1), emptyList())
        order.observe(emptyList(), listOf(1))
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { order.checkCurrent(frozen, listOf(1)) }
    }

    @Test fun `读取失败在原样本终态一次不退出也不泄露异常文案`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI, { _, line -> lines.add(line) })
        trace.at(ChatForwardTrace.Stage.SELECT)
        var exits = 0
        val info = message(1)
        val selection = ChatMultiSelectBridge.Selection(listOf(key(info)), { true }, {
            error("私密正文 /storage/private.mp4 wxid_private msgId=123456789")
        }, { exits++ }, trace)
        val error = runCatching { selection.read() }.exceptionOrNull()!!
        assertEquals(ChatForwardTrace.Reason.MESSAGE_READ, (error as ChatForwardReasoned).reason)
        trace.failure(error)
        assertEquals(1, lines.count { it.contains("terminal=") })
        assertTrue(lines.last().contains("stage=READ reason=MESSAGE_READ"))
        assertEquals(1, lines.map { it.substringAfter("sample=").substringBefore(' ') }.distinct().size)
        assertFalse(lines.joinToString().contains("private"))
        assertFalse(lines.joinToString().contains("私密正文"))
        assertEquals(0, exits)
        assertSame(trace, selection.trace)
    }

    @Test fun `轮询上下文异常不写日志直到读取才报告安全枚举`() {
        val lines = mutableListOf<String>()
        val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI, { _, line -> lines.add(line) })
        val selection = ChatMultiSelectBridge.Selection(listOf(key(message(1))), { error("私密会话") },
                { listOf(message(1)) }, {}, trace)
        repeat(250) { assertFalse(selection.isCurrent()) }
        assertTrue(lines.isEmpty())
        rejects(ChatForwardTrace.Reason.SELECTION_CONTEXT) { selection.read() }
        assertEquals(2, lines.size)
        assertTrue(lines.last().contains("reason=SELECTION_CONTEXT"))
        assertFalse(lines.joinToString().contains("私密会话"))
    }

    @Test fun `读取期间变化和宿主漏项或重复均整组报告枚举拒绝`() {
        val one = message(1)
        val two = message(2)
        val keys = listOf(key(one), key(two))
        var current = true
        val changed = ChatMultiSelectBridge.Selection(keys, { current }, {
            current = false
            listOf(one, two)
        }, {})
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { changed.read() }
        val missing = ChatMultiSelectBridge.Selection(keys, { true }, { listOf(one) }, {})
        rejects(ChatForwardTrace.Reason.SELECTION_CHANGED) { missing.read() }
        val duplicate = ChatMultiSelectBridge.Selection(keys, { true }, { listOf(one, one) }, {})
        rejects(ChatForwardTrace.Reason.DUPLICATE) { duplicate.read() }
    }

    @Test fun `多选入口统一转朋友圈标题`() {
        assertEquals("转朋友圈", ChatMultiSelectBridge.TITLE)
    }

    @Test fun `内部菜单监听器的synthetic外部组件引用可解析`() {
        val owner = SelectedOwner()
        val listener = owner.Click()
        assertTrue(listener.javaClass.declaredFields.any { it.isSynthetic && it.type == SelectedOwner::class.java })
        assertSame(owner, ChatMultiSelectBridge.component(listener, SelectedOwner::class.java))
        assertSame(owner, listener.owner())
    }

    @Test fun `接口或Object声明的组件引用按实际对象类型解析`() {
        val owner = SelectedOwner()
        assertSame(owner, ChatMultiSelectBridge.component(InterfaceMenu(owner), SelectedOwner::class.java))
        assertSame(owner, ChatMultiSelectBridge.component(ErasedMenu(owner), SelectedOwner::class.java))
    }

    @Test fun `继承字段可以解析且重复引用同一组件不算歧义`() {
        val owner = SelectedOwner()
        assertSame(owner, ChatMultiSelectBridge.component(InheritedMenu(owner), SelectedOwner::class.java))
        assertSame(owner, ChatMultiSelectBridge.component(TwoOwners(owner, owner), SelectedOwner::class.java))
        assertSame(owner, ChatMultiSelectBridge.component(owner, SelectedOwner::class.java))
    }

    @Test fun `多个实际组件候选拒绝而不按字段枚举顺序猜测`() {
        rejects(ChatForwardTrace.Reason.SELECTION_CONTEXT) {
            ChatMultiSelectBridge.component(TwoOwners(SelectedOwner(), SelectedOwner()), SelectedOwner::class.java)
        }
    }

    @Test fun `空引用静态组件和无关容器不能冒充当前菜单的组件`() {
        assertNull(ChatMultiSelectBridge.component(ErasedMenu(null), SelectedOwner::class.java))
        assertNull(ChatMultiSelectBridge.component(StaticMenu(), SelectedOwner::class.java))
        assertNull(ChatMultiSelectBridge.component(ErasedMenu(listOf(SelectedOwner())), SelectedOwner::class.java))
    }

    @Test fun `经内部监听器取完整集合后仍沿冻结勾选顺序而非宿主排序`() {
        val first = message(9)
        val second = message(1)
        val order = ChatSelectionOrder<ChatMomentsForwardPlan.Key>()
        order.observe(emptyList(), listOf(key(first)))
        order.observe(listOf(key(first)), listOf(key(second), key(first)))
        val frozen = order.freeze(listOf(key(second), key(first)))
        val owner = SelectedOwner(listOf(second, first))
        val selected = SelectedOwner::class.java.getDeclaredMethod("selected").apply { isAccessible = true }
        val resolved = ChatMultiSelectBridge.component(owner.Click(), selected.declaringClass)
        assertSame(owner, resolved)
        val selection = ChatMultiSelectBridge.Selection(frozen.keys, { true }, {
            @Suppress("UNCHECKED_CAST")
            (selected.invoke(resolved) as List<ChatBinding.MessageInfo>)
        }, {})
        val plan = ChatMomentsForwardPlan.create(selection.read())
        assertEquals(listOf(9L, 1L), plan.items.map { it.message.msgId })
        assertEquals("正文\n\n正文", plan.text)
    }

    @Test fun `内部监听器解析成功仍不接受宿主漏项重复或其他会话集合`() {
        val one = message(1)
        val two = message(2)
        val keys = listOf(key(one), key(two))
        for ((all, reason) in listOf(
                listOf(one) to ChatForwardTrace.Reason.SELECTION_CHANGED,
                listOf(one, one) to ChatForwardTrace.Reason.DUPLICATE,
                listOf(one, two.copy(talker = "other")) to ChatForwardTrace.Reason.SELECTION_CHANGED)) {
            val owner = SelectedOwner(all)
            val resolved = ChatMultiSelectBridge.component(owner.Click(), SelectedOwner::class.java) as SelectedOwner
            var exits = 0
            val selection = ChatMultiSelectBridge.Selection(keys, { true }, resolved::selected, { exits++ })
            rejects(reason) { selection.read() }
            assertEquals(0, exits)
        }
    }

    private interface Owner
    private class SelectedOwner(private val all: List<ChatBinding.MessageInfo> = emptyList()) : Owner {
        inner class Click {
            fun owner(): SelectedOwner = this@SelectedOwner
        }
        fun selected(): List<ChatBinding.MessageInfo> = all
    }
    private class InterfaceMenu(private val owner: Owner)
    private class ErasedMenu(private val owner: Any?)
    private open class ParentMenu(private val owner: Owner)
    private class InheritedMenu(owner: Owner) : ParentMenu(owner)
    private class TwoOwners(private val first: Owner, private val second: Owner)
    private class StaticMenu {
        companion object {
            @JvmField val owner: Any = SelectedOwner()
        }
    }

    private fun rejects(reason: ChatForwardTrace.Reason, action: () -> Unit) {
        val error = runCatching(action).exceptionOrNull()
        assertTrue(error is ChatForwardReasoned)
        assertEquals(reason, (error as ChatForwardReasoned).reason)
    }

    private fun message(id: Long) = ChatBinding.MessageInfo(id, 1, 0, "friend", "正文", null, id, Any())
    private fun key(info: ChatBinding.MessageInfo) = ChatMomentsForwardPlan.key(info)
}
