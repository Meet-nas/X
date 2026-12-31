package com.x.feature.wechat

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.animation.DecelerateInterpolator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import com.x.config.ConfigSource
import com.x.config.XConfig
import com.x.config.XSettings
import com.x.core.Reflect
import com.x.core.XLog
import com.x.diagnostics.FeatureCapability
import com.x.diagnostics.XDiagnostics
import com.x.feature.FeatureContext
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import kotlin.math.abs

internal enum class SwipeAction(val key: String, val defaultEnabled: Boolean) {
    QUOTE(XSettings.KEY_SWIPE_QUOTE, XSettings.DEFAULT_SWIPE_QUOTE),
    REPEAT(XSettings.KEY_SWIPE_REPEAT, XSettings.DEFAULT_SWIPE_REPEAT);

    fun enabled(config: ConfigSource) = FeatureSwitch.on(config, XConfig.KEY_REPEAT_MESSAGE, false) &&
            config.getBoolean(key, defaultEnabled)
}

/** 单指横滑的方向锁定、回差与松手判定，距离单位为 dp。 */
internal class SwipeGesture(
        private val quote: Boolean,
        private val repeat: Boolean,
        private val touchSlop: Float
) {
    var direction: SwipeAction? = null
        private set
    var canceled = false
        private set
    var nativeScroll = false
        private set
    var armed = false
        private set

    val captured get() = direction != null
    private val active get() = captured && !canceled

    fun cancel() {
        canceled = true
        armed = false
    }

    fun abandonToNative() {
        if (captured) cancel() else {
            nativeScroll = true
            armed = false
        }
    }

    fun trigger(): Float = if (direction == SwipeAction.REPEAT) REPEAT_TRIGGER else QUOTE_TRIGGER

    fun startOffset(): Float = if (direction == SwipeAction.REPEAT) {
        maxOf(touchSlop, REPEAT_START)
    } else {
        maxOf(touchSlop, QUOTE_START)
    }

    fun move(dx: Float, dy: Float, longPressTimeout: Boolean = false): Boolean {
        if (canceled || nativeScroll) return active
        val ax = abs(dx)
        val ay = abs(dy)
        if (!captured) {
            if (longPressTimeout) {
                abandonToNative()
                return false
            }
            if (ay > maxOf(touchSlop, VERTICAL_ABANDON) && ay > VERTICAL_RATIO * ax) {
                abandonToNative()
                return false
            }
            direction = when {
                dx <= -maxOf(touchSlop, QUOTE_START) && quote && ax > HORIZONTAL_RATIO * ay -> SwipeAction.QUOTE
                dx >= maxOf(touchSlop, REPEAT_START) && repeat && ax > HORIZONTAL_RATIO * ay -> SwipeAction.REPEAT
                else -> return false
            }
        } else if (ay > VERTICAL_ESCAPE_Y && ay > VERTICAL_ESCAPE_RATIO * ax) {
            cancel()
            return false
        }
        val trigger = trigger()
        val distance = if (direction == SwipeAction.QUOTE) -dx else dx
        if (distance >= trigger) armed = true
        else if (distance < trigger * HYSTERESIS) armed = false
        return active
    }

    fun release(dx: Float, dy: Float): SwipeAction? {
        if (!captured || canceled) return null
        move(dx, dy)
        return if (armed && !canceled) direction else null
    }

    companion object {
        const val QUOTE_TRIGGER = 76f
        const val REPEAT_TRIGGER = 110f
        const val QUOTE_START = 16f
        const val REPEAT_START = 18f
        private const val VERTICAL_ABANDON = 12f
        private const val VERTICAL_RATIO = 1.0f
        private const val HORIZONTAL_RATIO = 1.8f
        private const val VERTICAL_ESCAPE_Y = 28f
        private const val VERTICAL_ESCAPE_RATIO = 1.0f
        private const val HYSTERESIS = 0.8f

        /** 起滑扣除锁定偏移，到触发距离保持 1:1 跟随，越过触发线后增加阻力。 */
        fun displacement(dx: Float, trigger: Float, startOffset: Float): Float {
            val distance = abs(dx)
            val base = (minOf(distance, trigger) - startOffset).coerceAtLeast(0f)
            val beyond = (distance - trigger).coerceAtLeast(0f)
            val travel = base + 24f * (beyond / (24f + beyond))
            return if (dx < 0) -travel else travel
        }
    }
}

/** 微信聊天列表的消息手势。 */
internal class MessageSwipe(private val context: FeatureContext) {
    private val binding get() = ChatMenuHost.binding
    private val config get() = context.config
    private var active: Drag? = null
    private val quoteMethod = context.target("chat_quote_input")
    private val quoteRender = context.target("chat_quote_render")

    private class Drag(parent: ViewGroup, view: View, val info: ChatBinding.MessageInfo, event: MotionEvent,
                       val gesture: SwipeGesture) {
        val list = WeakReference(parent)
        val row = WeakReference(view)
        val pointerId = event.getPointerId(0)
        val x = event.getX(0)
        val y = event.getY(0)
        val origin = view.translationX
        val density = view.resources.displayMetrics.density
        var ready = false

        private var released = false

        fun reset(animated: Boolean = false) {
            list.get()?.requestDisallowInterceptTouchEvent(false)
            list.get()?.parent?.requestDisallowInterceptTouchEvent(false)
            if (!gesture.captured || released) return
            released = true
            val view = row.get() ?: return
            val distance = abs(view.translationX - origin) / density
            if (!animated || !view.isAttachedToWindow || distance < 1f) {
                view.translationX = origin
                return
            }
            val animation = ObjectAnimator.ofFloat(view, View.TRANSLATION_X, origin)
            animation.duration = 110L + distance.coerceAtMost(88f).toLong()
            animation.interpolator = DecelerateInterpolator(1.6f)
            animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (view.getTag(RETURN_TAG) === animation) view.setTag(RETURN_TAG, null)
                }
            })
            view.setTag(RETURN_TAG, animation)
            animation.start()
        }
    }

    fun install() {
        if (context.has("ai_chat_talker")) runCatching { ChatFooterBinding.install(context) }
                .onFailure { XLog.w("X/Swipe", "输入栏绑定未就绪") }
        ChatMenuHost.onBind(context) { row, _ ->
            (row?.getTag(RETURN_TAG) as? ObjectAnimator)?.end()
            active?.takeIf { it.row.get() === row }?.let { it.gesture.cancel(); clear(animated = true) }
        }
        var installed = 0
        for (name in listOf("androidx.recyclerview.widget.RecyclerView", "android.support.v7.widget.RecyclerView")) {
            val type = Reflect.classOf(name, context.loader) ?: continue
            val method = Reflect.methodUp(type, "dispatchTouchEvent", MotionEvent::class.java)
            if (method == null) {
                XLog.w("X/Swipe", "未找到列表触摸分发入口：$name")
                continue
            }
            val handler = XposedInterface.Hooker { chain ->
                val list = chain.getThisObject() as? ViewGroup
                val event = chain.getArgs().firstOrNull() as? MotionEvent
                val consumed = list != null && type.isInstance(list) && event != null &&
                        runCatching { dispatch(list, event) }.getOrElse {
                            clear(animated = true)
                            XLog.w("X/Swipe", "手势已取消：${XLog.errorType(it)}")
                            false
                        }
                if (consumed) true else chain.proceed()
            }
            if (context.hooks.optionalHook(method, handler, "x.repeat.dispatch.$name") != null) {
                installed++
            } else {
                XLog.w("X/Swipe", "列表触摸钩子安装失败：$name")
            }
        }
        if (installed == 0) {
            FeatureCapability.runtimeFailure(WeChatFeatures.REPEAT_MESSAGE.id, "滑动触摸钩子未安装")
        } else {
            FeatureCapability.clearRuntime(WeChatFeatures.REPEAT_MESSAGE.id, "滑动触摸钩子")
        }
    }

    private fun clear(animated: Boolean = false) {
        val previous = active
        active = null
        previous?.reset(animated)
    }

    private fun begin(list: ViewGroup, event: MotionEvent) {
        if (active != null) clear(animated = true)
        val density = list.resources.displayMetrics.density
        val edge = 14f * density
        if (event.x < edge || event.x > list.width - edge || event.pointerCount != 1) return
        val quote = SwipeAction.QUOTE.enabled(config)
        val repeat = SwipeAction.REPEAT.enabled(config)
        if (!quote && !repeat) return
        for (index in list.childCount - 1 downTo 0) {
            val row = list.getChildAt(index)
            if (row.visibility != View.VISIBLE || event.x < row.x || event.x >= row.x + row.width ||
                    event.y < row.y || event.y >= row.y + row.height) continue
            val raw = binding.boundMessage(row) ?: continue
            val info = binding.read(raw) ?: return
            if (info.msgId <= 0 || info.talker.isNullOrBlank() || (info.type and 65535) !in 1..9998) return
            val canRepeat = repeat && RepeatLogic.accepts(info)
            if (!quote && !canRepeat) return
            (row.getTag(RETURN_TAG) as? ObjectAnimator)?.end()
            val touchSlop = ViewConfiguration.get(list.context).scaledTouchSlop / density
            active = Drag(list, row, info, event, SwipeGesture(quote, canRepeat, touchSlop))
            return
        }
    }

    private fun dispatch(list: ViewGroup, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            begin(list, event)
            return false
        }
        val drag = active?.takeIf { it.list.get() === list } ?: return false
        val gesture = drag.gesture
        val row = drag.row.get()
        val masked = event.actionMasked
        val index = event.findPointerIndex(drag.pointerId)
        if (masked == MotionEvent.ACTION_CANCEL || masked == MotionEvent.ACTION_OUTSIDE ||
                row == null || row.parent !== list || index < 0) {
            val consume = gesture.captured
            clear(animated = consume && row?.parent === list)
            return consume
        }
        if (gesture.nativeScroll) {
            if (masked == MotionEvent.ACTION_UP) clear()
            return false
        }
        if (event.pointerCount != 1 || masked == MotionEvent.ACTION_POINTER_DOWN ||
                masked == MotionEvent.ACTION_POINTER_UP) {
            gesture.cancel()
            if (gesture.captured) drag.reset(animated = true) else clear()
            return gesture.captured
        }
        val dx = (event.getX(index) - drag.x) / drag.density
        val dy = (event.getY(index) - drag.y) / drag.density
        if (masked == MotionEvent.ACTION_UP) {
            val action = if (gesture.captured && !gesture.canceled) gesture.release(dx, dy) else null
            val consume = gesture.captured
            clear(animated = consume)
            if (action != null) {
                if (!drag.ready) hapticTick(row)
                perform(row, drag.info, action)
            }
            return consume
        }
        if (masked != MotionEvent.ACTION_MOVE) return gesture.captured
        val wasCaptured = gesture.captured
        val timeout = !wasCaptured && event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
        gesture.move(dx, dy, timeout)
        if (gesture.nativeScroll) return false
        if (gesture.canceled) {
            drag.ready = false
            drag.reset(animated = true)
            return true
        }
        if (!wasCaptured && gesture.captured) {
            list.requestDisallowInterceptTouchEvent(true)
            list.parent?.requestDisallowInterceptTouchEvent(true)
            row.cancelLongPress()
            cancelRowTouch(row, event)
        }
        if (gesture.captured) {
            val travelDx = if (gesture.direction == SwipeAction.QUOTE) minOf(dx, 0f) else maxOf(dx, 0f)
            row.translationX = drag.origin +
                    SwipeGesture.displacement(travelDx, gesture.trigger(), gesture.startOffset()) * drag.density
            val ready = gesture.armed
            if (ready && !drag.ready) hapticTick(row)
            drag.ready = ready
        }
        return gesture.captured
    }

    private fun hapticTick(row: View) {
        row.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }

    private fun cancelRowTouch(row: View, event: MotionEvent) {
        try {
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                row.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        } catch (_: Throwable) {
        }
    }

    private fun perform(row: View, start: ChatBinding.MessageInfo, action: SwipeAction) {
        if (!action.enabled(config)) return
        if (!row.isShown || !row.hasWindowFocus()) {
            logSkipThrottled("消息行不可见或窗口未获焦")
            return
        }
        val raw = binding.boundMessage(row)
        val info = raw?.let { binding.read(it) }
        if (raw == null || info == null) {
            logSkipThrottled("消息行绑定已失效")
            return
        }
        if (raw !== start.raw || info.msgId != start.msgId || info.talker != start.talker ||
                info.type != start.type || info.content != start.content) {
            logSkipThrottled("松手时消息绑定与起滑不一致")
            return
        }
        val root = row.rootView
        val known = ChatFooterBinding.visible(root)
        val footer = if (known.isEmpty()) findView(root) { it.javaClass.name == FOOTER }
                else known.singleOrNull { ChatFooterBinding.room(it) == info.talker }
        if (footer == null) {
            UiSupport.toast(row.context, "无法确认当前会话，已取消操作")
            return
        }
        val success = when (action) {
            SwipeAction.REPEAT -> RepeatLogic.perform(row, info, config)
            SwipeAction.QUOTE -> quote(footer, info)
        }
        if (success) XDiagnostics.hit(context.diagnostics, WeChatFeatures.REPEAT_MESSAGE.id)
        else UiSupport.toast(row.context, if (action == SwipeAction.QUOTE) "当前消息无法引用" else "当前消息无法复读")
    }

    private var lastSkipLogAt = 0L

    private fun logSkipThrottled(reason: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSkipLogAt < 2000L) return
        lastSkipLogAt = now
        XLog.i("X/Swipe", "滑动未执行：$reason")
    }

    private fun findView(view: View, matches: (View) -> Boolean): View? {
        if (view.visibility != View.VISIBLE) return null
        if (matches(view)) return view
        if (view is ViewGroup) for (i in view.childCount - 1 downTo 0) {
            findView(view.getChildAt(i), matches)?.let { return it }
        }
        return null
    }

    private fun quote(footer: View, info: ChatBinding.MessageInfo): Boolean {
        if (!NativeQuote.apply(footer, info, quoteMethod)) return false
        if (!NativeQuote.render(footer, quoteRender)) {
            Reflect.invoke(footer, Reflect.methodUp(footer.javaClass, "setMsgQuoteRlVisibility", Integer.TYPE), View.VISIBLE)
        }
        footer.requestLayout()
        footer.invalidate()
        footer.post {
            if (!footer.isShown || !footer.hasWindowFocus() ||
                    ChatFooterBinding.room(footer)?.let { it != info.talker } == true) return@post
            val current = Reflect.invoke(footer, Reflect.methodUp(footer.javaClass, "getLastQuoteMsgId")) as? Number
            if (current != null && current.toLong() != info.msgId) return@post
            val input = findView(footer) { it is EditText && it.isEnabled && it.isShown } as? EditText
                    ?: return@post
            runCatching {
                input.requestFocus()
                footer.requestLayout()
                footer.invalidate()
                if (input.hasFocus() && input.showSoftInputOnFocus) {
                    input.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, 0)
                }
            }.onFailure { XLog.w("X/Swipe", "引用输入栏刷新失败：${XLog.errorType(it)}") }
        }
        return true
    }

    private companion object {
        const val RETURN_TAG = 0x7F0EFF06
        const val FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
    }
}

internal object NativeQuote {
    fun apply(footer: Any, info: ChatBinding.MessageInfo, method: Method?): Boolean {
        if (method == null || !method.declaringClass.isInstance(footer) || Reflect.isStatic(method) ||
                !Reflect.isVoid(method) || method.parameterTypes.let {
                    it.size == 3 && it[0] == String::class.java && it[1] == java.lang.Long.TYPE && !it[2].isPrimitive
                } == false) return false
        return runCatching {
            method.isAccessible = true
            val type = method.parameterTypes[2]
            val message = info.raw.takeIf { type != Any::class.java && type.isInstance(it) }
            method.invoke(footer, info.talker, info.msgId, message)
        }.isSuccess
    }

    fun render(footer: Any, method: Method?): Boolean {
        if (method == null || !method.declaringClass.isInstance(footer) || Reflect.isStatic(method) ||
                !Reflect.isVoid(method) || method.parameterCount != 2 ||
                method.parameterTypes[0] != Boolean::class.javaPrimitiveType ||
                method.parameterTypes[1] != Boolean::class.javaPrimitiveType) return false
        return runCatching {
            method.isAccessible = true
            method.invoke(footer, true, false)
        }.isSuccess
    }
}
