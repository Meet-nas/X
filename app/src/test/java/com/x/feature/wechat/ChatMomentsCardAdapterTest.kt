package com.x.feature.wechat

import org.junit.Assert.*
import org.junit.Test

class ChatMomentsCardAdapterTest {
    private class Share(val id: String)
    private class NativePlugin(val share: Share)
    private class ParsedMessage(val plugins: Map<Class<*>, Any>)
    private class Cycle(var next: Any? = null)
    private class ConvertedPlugin(val id: String) {
        companion object {
            @JvmStatic fun share(plugin: ConvertedPlugin): Share = Share(plugin.id)
        }
    }

    @Test fun `只取原生解析插件中实际存在的匹配share负载`() {
        val share = Share("native-id")
        val appmsg = ParsedMessage(mapOf(NativePlugin::class.java to NativePlugin(share)))
        assertSame(share, ChatMomentsCardAdapter.payload(appmsg, Share::class.java))
        assertNotSame(appmsg, ChatMomentsCardAdapter.payload(appmsg, Share::class.java))
    }

    @Test fun `音乐插件可用明确单参静态转换取得真实share类型`() {
        val appmsg = ParsedMessage(mapOf(ConvertedPlugin::class.java to ConvertedPlugin("music-id")))
        val share = ChatMomentsCardAdapter.payload(appmsg, Share::class.java) as? Share
        assertNotNull(share)
        assertEquals("music-id", share?.id)
    }

    @Test fun `多个不同share负载不擅自选首个`() {
        val appmsg = listOf(NativePlugin(Share("first")), NativePlugin(Share("second")))
        assertNull(ChatMomentsCardAdapter.payload(appmsg, Share::class.java))
    }

    @Test fun `没有原生share时不把appmsg或链接摘要冒充负载`() {
        val appmsg = ParsedMessage(mapOf(String::class.java to "<finderFeed>摘要</finderFeed>"))
        assertNull(ChatMomentsCardAdapter.payload(appmsg, Share::class.java))
    }

    @Test fun `环形插件引用终止且同一负载引用多次不被误判为歧义`() {
        val cycle = Cycle()
        cycle.next = cycle
        assertNull(ChatMomentsCardAdapter.payload(cycle, Share::class.java))
        val share = Share("one")
        assertSame(share, ChatMomentsCardAdapter.payload(listOf(NativePlugin(share), NativePlugin(share)), Share::class.java))
    }

    @Test fun `超出有限对象层级不继续深挖或假造卡片`() {
        var source: Any = Share("deep")
        repeat(8) { source = Cycle(source) }
        assertNull(ChatMomentsCardAdapter.payload(source, Share::class.java))
    }
}
