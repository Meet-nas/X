package com.x.feature.wechat

import com.x.config.ConfigSource
import com.x.config.XConfig
import com.x.config.XSettings
import org.junit.Assert.*
import org.junit.Test

class MessageSwipeTest {
    @Test fun `方向子开关默认开启且随主开关与各自子开关控制`() {
        val flags = mutableMapOf(XConfig.KEY_ENABLED to true, XConfig.KEY_REPEAT_MESSAGE to true)
        val config = object : ConfigSource {
            override val origin = "test"
            override fun getBoolean(key: String, default: Boolean) = flags[key] ?: default
            override fun getString(key: String, default: String) = default
        }
        assertFalse(WeChatFeatures.REPEAT_MESSAGE.defaultEnabled)
        assertTrue(SwipeAction.QUOTE.defaultEnabled)
        assertTrue(SwipeAction.REPEAT.defaultEnabled)
        assertTrue(SwipeAction.QUOTE.enabled(config))
        assertTrue(SwipeAction.REPEAT.enabled(config))
        flags[XSettings.KEY_SWIPE_QUOTE] = false
        assertFalse(SwipeAction.QUOTE.enabled(config))
        assertTrue(SwipeAction.REPEAT.enabled(config))
        flags[XSettings.KEY_SWIPE_REPEAT] = false
        assertFalse(SwipeAction.QUOTE.enabled(config))
        assertFalse(SwipeAction.REPEAT.enabled(config))
        flags[XSettings.KEY_SWIPE_REPEAT] = true
        assertFalse(SwipeAction.QUOTE.enabled(config))
        assertTrue(SwipeAction.REPEAT.enabled(config))
        flags[XConfig.KEY_REPEAT_MESSAGE] = false
        assertFalse(SwipeAction.REPEAT.enabled(config))
        flags[XConfig.KEY_REPEAT_MESSAGE] = true
        flags[XConfig.KEY_ENABLED] = false
        assertFalse(SwipeAction.REPEAT.enabled(config))
    }

    @Test fun `左右滑触发距离分别独立且未达线不触发`() {
        assertFalse(SwipeGesture(true, false, 8f).move(-15f, 1f))
        assertFalse(SwipeGesture(true, false, 8f).move(-20f, 14f))
        val leftEarly = SwipeGesture(true, false, 8f)
        assertTrue(leftEarly.move(-20f, 2f))
        assertNull(leftEarly.release(-75f, 2f))
        val left = SwipeGesture(true, false, 8f)
        assertTrue(left.move(-20f, 2f))
        assertEquals(SwipeAction.QUOTE, left.release(-SwipeGesture.QUOTE_TRIGGER, 2f))
        assertFalse(SwipeGesture(true, false, 8f).move(15f, 2f))
        assertFalse(SwipeGesture(false, true, 8f).move(-80f, 2f))
        assertFalse(SwipeGesture(false, true, 8f).move(20f, 14f))
        val rightEarly = SwipeGesture(false, true, 8f)
        assertFalse(rightEarly.move(17f, 2f))
        assertTrue(rightEarly.move(19f, 2f))
        assertNull(rightEarly.release(109f, 3f))
        val right = SwipeGesture(false, true, 8f)
        assertTrue(right.move(19f, 2f))
        assertEquals(SwipeAction.REPEAT, right.release(SwipeGesture.REPEAT_TRIGGER, 3f))
    }

    @Test fun `纵向确认放弃交还原生滚动且临界帧不永久取消`() {
        val scroll = SwipeGesture(true, true, 8f)
        assertFalse(scroll.move(4f, 14f))
        assertTrue(scroll.nativeScroll)
        assertFalse(scroll.captured)
        assertFalse(scroll.move(-90f, 20f))
        assertNull(scroll.release(-90f, 40f))

        val edge = SwipeGesture(true, true, 8f)
        assertFalse(edge.move(14f, 13f))
        assertFalse(edge.move(22f, 19f))
        assertFalse(edge.canceled)
        assertFalse(edge.nativeScroll)
        assertFalse(edge.captured)
        assertTrue(edge.move(30f, 6f))
        assertEquals(SwipeAction.REPEAT, edge.release(115f, 6f))

        val hold = SwipeGesture(true, true, 8f)
        assertFalse(hold.move(-4f, 1f, longPressTimeout = true))
        assertTrue(hold.nativeScroll)
    }

    @Test fun `竖滑起始弧线横漂未纵向占优时不锁定后续也不能误触发`() {
        val arc = SwipeGesture(true, true, 8f)
        assertFalse(arc.move(-15f, 10f))
        assertFalse(arc.captured)
        assertFalse(arc.nativeScroll)
        assertFalse(arc.move(-18f, 16f))
        assertFalse(arc.captured)
        assertFalse(arc.move(-28f, 32f))
        assertTrue(arc.nativeScroll)
        assertFalse(arc.move(-95f, 36f))
        assertFalse(arc.captured)
        assertNull(arc.release(-95f, 36f))
    }

    @Test fun `锁定横滑后MOVE实时更新到位与回差且明显转竖滑取消不触发`() {
        val drag = SwipeGesture(true, true, 8f)
        assertTrue(drag.move(-24f, 2f))
        assertFalse(drag.armed)
        assertTrue(drag.move(-80f, 4f))
        assertTrue(drag.armed)
        assertFalse(drag.move(-76f, 90f))
        assertTrue(drag.captured)
        assertTrue(drag.canceled)
        assertFalse(drag.armed)
        assertFalse(drag.move(-95f, 95f))
        assertNull(drag.release(-95f, 95f))

        val curved = SwipeGesture(true, true, 8f)
        assertTrue(curved.move(-24f, 2f))
        assertTrue(curved.move(-80f, 30f))
        assertTrue(curved.armed)
        assertEquals(SwipeAction.QUOTE, curved.release(-82f, 32f))
    }

    @Test fun `初始抖动恢复后左滑触发与二十百分比回差`() {
        val jitter = SwipeGesture(true, true, 8f)
        assertFalse(jitter.move(10f, 8.5f))
        assertFalse(jitter.canceled)
        assertFalse(jitter.nativeScroll)
        assertTrue(jitter.move(-80f, 10f))
        assertEquals(SwipeAction.QUOTE, jitter.release(-80f, 10f))

        val quote = SwipeGesture(true, true, 8f)
        assertTrue(quote.move(-80f, 2f))
        assertTrue(quote.armed)
        assertTrue(quote.move(-62f, 2f))
        assertTrue(quote.armed)
        assertEquals(SwipeAction.QUOTE, quote.release(-62f, 2f))
        val hysteresis = SwipeGesture(true, true, 8f)
        hysteresis.move(-80f, 2f)
        hysteresis.move(-60f, 2f)
        assertFalse(hysteresis.armed)
        assertNull(hysteresis.release(-60f, 2f))
        hysteresis.move(-78f, 2f)
        assertEquals(SwipeAction.QUOTE, hysteresis.release(-61f, 2f))
    }

    @Test fun `锁定后滑废回弹保持捕获直到松手且不触发`() {
        val repeat = SwipeGesture(false, true, 8f)
        assertTrue(repeat.move(120f, 0f))
        assertTrue(repeat.armed)
        assertTrue(repeat.move(60f, 0f))
        assertFalse(repeat.armed)
        assertTrue(repeat.captured)
        assertFalse(repeat.canceled)
        assertNull(repeat.release(70f, 0f))
        assertFalse(repeat.nativeScroll)

        val canceled = SwipeGesture(true, true, 8f)
        assertTrue(canceled.move(-90f, 0f))
        canceled.cancel()
        assertTrue(canceled.captured)
        assertNull(canceled.release(-120f, 0f))
    }

    @Test fun dragStartsWithoutJumpAndAlignsWithTrigger() {
        val start = SwipeGesture.QUOTE_START
        val trigger = SwipeGesture.QUOTE_TRIGGER
        assertEquals(0f, SwipeGesture.displacement(0f, trigger, start), 0f)
        assertEquals(0f, SwipeGesture.displacement(start, trigger, start), 0f)
        assertEquals(trigger - start, SwipeGesture.displacement(trigger, trigger, start), 0f)
        assertEquals(92f, SwipeGesture.displacement(110f, 110f, 18f), 0f)
        var last = 0f
        for (dx in 17..500) {
            val travel = SwipeGesture.displacement(dx.toFloat(), trigger, start)
            assertEquals(-travel, SwipeGesture.displacement(-dx.toFloat(), trigger, start), 0f)
            assertTrue(travel > last && travel <= last + 1f && travel < trigger - start + 24f)
            last = travel
        }
    }

    private class Message

    private class Footer {
        fun typedQuote(name: String, localId: Long, raw: Message) = nativeQuote(name, localId, raw)

        var id = 0L
        var talker = ""
        var message: Any? = null
        var rendered: Pair<Boolean, Boolean>? = null
        fun nativeQuote(name: String, localId: Long, extra: Any?) {
            talker = name
            id = localId
            message = extra
        }
        fun refreshQuote(active: Boolean, reset: Boolean) { rendered = active to reset }
    }

    @Test fun `原生引用使用会话和本地消息号或完整的旧版接口`() {
        val raw = Message()
        val info = ChatBinding.MessageInfo(123, 1, 0, "friend", "hello", null, 77L, raw, 88L)
        val modern = Footer()
        assertTrue(NativeQuote.apply(modern, info, Footer::class.java.declaredMethods.single { it.name == "nativeQuote" }))
        assertEquals("friend", modern.talker)
        assertEquals(77L, modern.id)
        assertNull(modern.message)
        val typed = Footer::class.java.declaredMethods.single { it.name == "typedQuote" }
        assertTrue(NativeQuote.apply(modern, info, typed))
        assertSame(raw, modern.message)
        assertFalse(NativeQuote.apply(Any(), info, null))
    }

    @Test fun `引用绑定后按微信原生参数刷新引用栏`() {
        val footer = Footer()
        val refresh = Footer::class.java.declaredMethods.single { it.name == "refreshQuote" }
        val native = Footer::class.java.declaredMethods.single { it.name == "nativeQuote" }
        assertTrue(NativeQuote.render(footer, refresh))
        assertEquals(true to false, footer.rendered)
        assertFalse(NativeQuote.render(footer, native))
        assertFalse(NativeQuote.render(footer, null))
    }
}
