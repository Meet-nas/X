package com.x.feature.wechat

import android.app.Activity
import android.os.Looper
import com.x.core.Reflect
import com.x.diagnostics.FeatureCapability
import com.x.feature.FeatureContext
import com.x.feature.wechat.ChatForwardTrace.Reason
import com.x.feature.wechat.ChatForwardTrace.Stage
import com.x.host.XActivity
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArraySet

/** 原生聊天多选菜单、勾选事件和编辑器交接。 */
internal class ChatMultiSelectBridge(
        private val context: FeatureContext,
        private val enabled: () -> Boolean,
        private val submit: (Activity, Selection, ChatForwardTrace) -> Unit
) {
    internal class Selection(
            val keys: List<ChatMomentsForwardPlan.Key>,
            private val current: () -> Boolean,
            private val messages: () -> List<ChatBinding.MessageInfo>,
            private val leave: () -> Unit,
            val trace: ChatForwardTrace? = null
    ) {
        @Volatile private var consumed = false
        @Volatile private var currentReason = Reason.SELECTION_CHANGED

        fun isCurrent(): Boolean {
            if (consumed) return false
            return try {
                current().also { if (!it) currentReason = Reason.SELECTION_CHANGED }
            } catch (error: Throwable) {
                currentReason = ChatForwardTrace.reasonOf(error, Reason.SELECTION_CONTEXT)
                false
            }
        }

        fun read(): List<ChatBinding.MessageInfo> {
            trace?.at(Stage.READ)
            try {
                requireCurrent()
                val all = try {
                    messages()
                } catch (error: Throwable) {
                    throw ChatForwardException(ChatForwardTrace.reasonOf(error, Reason.MESSAGE_READ),
                            "勾选消息读取失败，未跳过任何消息", error)
                }
                trace?.describe(all.map { it.type })
                trace?.count(keys.size)
                requireCurrent()
                return ChatMomentsForwardPlan.reorder(keys, all)
            } catch (error: Throwable) {
                trace?.failure(error)
                throw error
            }
        }

        @Synchronized fun exit() {
            try {
                requireCurrent()
                consumed = true
                try {
                    leave()
                } catch (error: Throwable) {
                    throw ChatForwardException(Reason.SELECTION_CONTEXT, "原生多选退出失败", error)
                }
            } catch (error: Throwable) {
                trace?.failure(error)
                throw error
            }
        }

        private fun requireCurrent() {
            if (!isCurrent()) throw ChatForwardException(currentReason, "勾选内容已改变或已提交，请重新操作")
        }
    }

    private val orders = WeakHashMap<Any, ChatSelectionOrder<ChatMomentsForwardPlan.Key>>()
    private val setFields = HashMap<Class<*>, Field?>()
    private var lastAdapter: WeakReference<Any>? = null
    private val menus = ArrayList<WeakReference<Any>>()

    fun install(): Boolean {
        val create = context.target("chat_multi_menu_create") ?: return false
        val click = context.target("chat_multi_menu_click") ?: return false
        val toggle = context.target("chat_multi_toggle") ?: return false
        val selected = context.target("chat_multi_selected") ?: return false
        val exit = context.target("chat_multi_exit") ?: return false
        context.hooks.hook(toggle, XposedInterface.Hooker { chain ->
            val adapter = chain.getThisObject()
            val record = adapter?.let { synchronized(orders) { orders.getOrPut(it) { ChatSelectionOrder() } } }
            val before = if (enabled() && adapter != null) {
                lastAdapter = WeakReference(adapter)
                runCatching {
                    if (Looper.myLooper() != Looper.getMainLooper()) {
                        throw ChatForwardException(Reason.SELECTION_CONTEXT, "多选观察不在界面线程")
                    }
                    selectedKeys(adapter)
                }
            } else null
            val result = try {
                chain.proceed()
            } catch (error: Throwable) {
                record?.invalidate(Reason.ORDER_UNRELIABLE)
                throw error
            }
            try {
                if (adapter != null && record != null && before != null && enabled()) {
                    val error = before.exceptionOrNull()
                    if (error != null) record.invalidate(ChatForwardTrace.reasonOf(error, Reason.ORDER_UNAVAILABLE))
                    else record.observe(before.getOrThrow(), selectedKeys(adapter))
                } else record?.invalidate(Reason.ORDER_UNAVAILABLE)
            } catch (error: Throwable) {
                record?.invalidate(ChatForwardTrace.reasonOf(error, Reason.ORDER_UNAVAILABLE))
            }
            result
        }, "x.chat.moments.multi.toggle")
        context.hooks.hook(exit, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            clear()
            result
        }, "x.chat.moments.multi.exit")
        context.hooks.hook(create, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            if (enabled()) {
                val added = runCatching {
                    val menu = MenuSupport.menuOf(chain.getArgs())
                    if (menu != null) {
                        menus.removeAll { it.get() == null }
                        if (menus.none { it.get() === menu }) menus.add(WeakReference(menu))
                    }
                    MenuSupport.attach(menu, MenuSupport.viewOf(chain.getArgs()) ?: XActivity.current()?.window?.decorView,
                            MENU_ID, MENU_ID, TITLE,
                            iconNames = MenuIcons.names(MenuIcons.ICON_SHARE), iconKind = MenuIconKind.SHARE,
                            moveBefore = "收藏")
                }.getOrNull()
                if (added == null) FeatureCapability.runtimeFailure(WeChatFeatures.FAKE_SNS_FORWARD.id, "聊天转朋友圈多选菜单创建失败")
                else FeatureCapability.clearRuntime(WeChatFeatures.FAKE_SNS_FORWARD.id, "聊天转朋友圈多选菜单创建失败")
            }
            result
        }, "x.chat.moments.multi.create")
        context.hooks.hook(click, XposedInterface.Hooker { chain ->
            if (!enabled() || MenuSupport.itemId(chain.getArgs()) != MENU_ID) {
                chain.proceed()
            } else {
                val trace = ChatForwardTrace(ChatForwardTrace.Entry.MULTI)
                trace.at(Stage.SELECT)
                val activity = XActivity.current()
                if (activity != null) try {
                    val root = chain.getThisObject()
                            ?: throw ChatForwardException(Reason.SELECTION_CONTEXT, "无法读取多选上下文")
                    submit(activity, selection(root, selected, exit, trace), trace)
                } catch (error: Throwable) {
                    trace.failure(error, Reason.SELECTION_CONTEXT)
                    UiSupport.toast(activity, if (error is ChatForwardReasoned) error.message.orEmpty() else "无法读取多选内容，请重新操作")
                } else {
                    trace.failure(ChatForwardException(Reason.UI_GONE, "无法确认当前聊天页面"))
                    UiSupport.toast(context.appContext, "无法确认当前聊天页面")
                }
                null
            }
        }, "x.chat.moments.multi.click")
        context.hooks.onRollback { clear() }
        return true
    }

    fun clear() {
        synchronized(orders) {
            orders.values.forEach { it.invalidate() }
            orders.clear()
        }
        lastAdapter = null
        menus.forEach { MenuSupport.remove(it.get(), MENU_ID) }
        menus.clear()
    }

    private fun selection(root: Any, selected: Method, exit: Method, trace: ChatForwardTrace): Selection {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw ChatForwardException(Reason.SELECTION_CONTEXT, "多选提交不在界面线程")
        }
        val adapter = lastAdapter?.get()
                ?: throw ChatForwardException(Reason.ORDER_UNAVAILABLE, "没有可靠勾选事件，请退出多选后重新勾选")
        val record = synchronized(orders) { orders[adapter] }
                ?: throw ChatForwardException(Reason.ORDER_UNAVAILABLE, "没有可靠勾选顺序，请退出多选后重新勾选")
        val current = selectedKeys(adapter)
        trace.count(current.size)
        val frozen = record.freeze(current)
        val selectedOwner = component(root, selected.declaringClass)
                ?: throw ChatForwardException(Reason.SELECTION_CONTEXT, "无法读取完整勾选集合")
        val exitOwner = component(root, exit.declaringClass)
                ?: throw ChatForwardException(Reason.SELECTION_CONTEXT, "原生多选退出入口不可用")
        selected.isAccessible = true
        exit.isAccessible = true
        return Selection(frozen.keys,
                current = {
                    if (!enabled() || synchronized(orders) { orders[adapter] !== record }) false
                    else {
                        record.checkCurrent(frozen, selectedKeys(adapter))
                        true
                    }
                },
                messages = {
                    val all = selected.invoke(selectedOwner) as? List<*>
                            ?: throw ChatForwardException(Reason.MESSAGE_READ, "无法读取完整勾选集合")
                    all.map { raw ->
                        ChatMenuHost.binding.read(raw)
                                ?: throw ChatForwardException(Reason.MESSAGE_READ, "勾选消息读取失败，未跳过任何消息")
                    }
                },
                leave = { exit.invoke(exitOwner) }, trace = trace)
    }

    private fun selectedKeys(adapter: Any): List<ChatMomentsForwardPlan.Key> = try {
        val field = synchronized(setFields) {
            if (!setFields.containsKey(adapter.javaClass)) {
                setFields[adapter.javaClass] = fields(adapter.javaClass)
                        .filter { CopyOnWriteArraySet::class.java.isAssignableFrom(it.type) }.singleOrNull()
            }
            setFields[adapter.javaClass]
        } ?: throw ChatForwardException(Reason.ORDER_UNAVAILABLE, "无法确认宿主完整勾选集合")
        val values = Reflect.read(adapter, field) as? CopyOnWriteArraySet<*>
                ?: throw ChatForwardException(Reason.ORDER_UNAVAILABLE, "宿主勾选集合不可读")
        values.toTypedArray().map { value ->
            if (value == null) throw ChatForwardException(Reason.IDENTITY, "勾选身份缺失")
            val fields = fields(value.javaClass)
            val idField = fields.filter { it.type == java.lang.Long.TYPE }.singleOrNull()
                    ?: throw ChatForwardException(Reason.IDENTITY, "勾选消息身份不唯一")
            val talkerField = fields.filter { it.type == String::class.java }.singleOrNull()
                    ?: throw ChatForwardException(Reason.IDENTITY, "勾选会话身份不唯一")
            val id = (Reflect.read(value, idField) as? Number)?.toLong() ?: 0L
            val talker = Reflect.read(value, talkerField) as? String ?: ""
            if (id <= 0L || talker.isBlank()) throw ChatForwardException(Reason.IDENTITY, "勾选身份不完整")
            ChatMomentsForwardPlan.Key(talker, id)
        }
    } catch (error: Throwable) {
        throw ChatForwardException(ChatForwardTrace.reasonOf(error, Reason.ORDER_UNAVAILABLE),
                "无法读取完整勾选身份集合", error)
    }

    companion object {
        const val MENU_ID = 0x58434d46
        const val TITLE = "转朋友圈"
        private const val COMPONENT = "com.tencent.mm.ui.chatting.component."

        internal fun component(root: Any, type: Class<*>): Any? {
            val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
            val matches = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
            var level = listOf(root)
            repeat(5) {
                val next = ArrayList<Any>()
                for (node in level) {
                    if (!seen.add(node)) continue
                    if (seen.size > 64) throw ChatForwardException(Reason.SELECTION_CONTEXT, "多选组件关系不明确")
                    if (type.isInstance(node)) {
                        matches.add(node)
                        if (matches.size > 1) throw ChatForwardException(Reason.SELECTION_CONTEXT, "多选组件关系不唯一")
                        continue
                    }
                    fields(node.javaClass, includeSynthetic = true)
                            .filterNot { it.type.isPrimitive || it.type.isArray }
                            .forEach { field ->
                                val value = Reflect.read(node, field) ?: return@forEach
                                if (type.isInstance(value) || field.type.name.startsWith(COMPONENT) ||
                                        value.javaClass.name.startsWith(COMPONENT)) {
                                    next.add(value)
                                }
                            }
                }
                level = next
            }
            if (level.any { !seen.contains(it) }) {
                throw ChatForwardException(Reason.SELECTION_CONTEXT, "多选组件关系过深")
            }
            return matches.singleOrNull()
        }

        private fun fields(type: Class<*>, includeSynthetic: Boolean = false): List<Field> =
                generateSequence(type) { it.superclass }
                        .takeWhile { it != Any::class.java }
                        .flatMap { it.declaredFields.asSequence() }
                        .filterNot { Modifier.isStatic(it.modifiers) || (!includeSynthetic && it.isSynthetic) }
                        .onEach { it.isAccessible = true }.toList()
    }
}
