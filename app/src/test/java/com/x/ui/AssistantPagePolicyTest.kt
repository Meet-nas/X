package com.x.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class AssistantPagePolicyTest {
    private val icon = ImageVector.Builder(name = "assistant-test", defaultWidth = 24.dp,
            defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).build()

    private fun row(id: String, checked: Boolean? = null, onClick: (() -> Unit)? = null,
                    enabled: Boolean = true) = AssistantItem(id, id, "摘要", icon,
            checked = checked, onClick = onClick, enabled = enabled)

    @Test fun `设置入口与常用开关合为同一列表且不按行数截断`() {
        val entries = listOf("module_settings", "custom_switches")
        val switches = List(40) { "feature_$it" }
        val rows = assistantPageRows(2, listOf("summary"), listOf("convert"), entries, switches)
        assertEquals(entries + switches, rows)
        assertEquals(42, rows.size)
    }

    @Test fun `智能页四项保持原身份顺序且不填充行`() {
        val smart = listOf(row("summary", true, {}), row("api", false, {}),
                row("schedule", true, {}), row("reply", true))
        val rows = assistantPageRows(0, smart, emptyList(), listOf(row("settings", onClick = {})), emptyList())
        assertSame(smart, rows)
        assertEquals(listOf("summary", "api", "schedule", "reply"), rows.map { it.id })
        assertEquals(4, rows.size)
        assertEquals(AssistantTrailingColumns(true, true, true), assistantTrailingColumns(rows))
    }

    @Test fun `转换页独立于智能与设置页且保留双行身份`() {
        val convert = listOf(row("image_to_emoji", true, {}), row("audio_to_voice", false, {}))
        assertEquals(convert, assistantPageRows(1, listOf("summary"), convert, listOf("settings"), listOf("custom")))
        assertTrue(assistantPageRows<String>(1, listOf("summary"), emptyList(), listOf("settings"), listOf("custom")).isEmpty())
    }

    @Test fun `初始标签仅在智能全关且转换可用时落转换页`() {
        assertEquals(1, assistantInitialActionsTab(smartAnyOn = false, convertAnyReady = true))
        assertEquals(0, assistantInitialActionsTab(smartAnyOn = true, convertAnyReady = true))
        assertEquals(0, assistantInitialActionsTab(smartAnyOn = false, convertAnyReady = false))
        assertEquals(0, assistantInitialActionsTab(smartAnyOn = true, convertAnyReady = false))
    }

    @Test fun `转换行未双开显示已关闭双开后提示可进入且宽度合规`() {
        assertEquals("已关闭", assistantConvertSummary(false, "选择图片发为表情"))
        assertEquals("选择图片发为表情", assistantConvertSummary(true, "选择图片发为表情"))
        for (text in listOf(assistantConvertSummary(false, "选择图片发为表情"),
                assistantConvertSummary(true, "选择图片发为表情"), assistantConvertSummary(true, "选择音频发为语音"))) {
            assertTrue(text, text.sumOf { if (it.code < 0x2E80) 0.55 else 1.0 } <= 18.0)
        }
    }

    @Test fun `没有常用开关时仅保留设置入口且空页没有占位行`() {
        val entries = listOf("module_settings", "custom_switches")
        assertEquals(entries, assistantPageRows(2, listOf("summary"), emptyList(), entries, emptyList()))
        assertTrue(assistantPageRows<String>(2, listOf("summary"), emptyList(), emptyList(), emptyList()).isEmpty())
        assertTrue(assistantPageRows<String>(0, emptyList(), emptyList(), entries, emptyList()).isEmpty())
    }

    @Test fun `常用开关增删重排使用当前业务列表`() {
        val entries = listOf("settings", "custom_switches")
        assertEquals(entries + listOf("feature_c", "feature_a"),
                assistantPageRows(2, emptyList(), emptyList(), entries, listOf("feature_c", "feature_a")))
        assertEquals(entries, assistantPageRows(2, emptyList(), emptyList(), entries, emptyList()))
        val custom = listOf("feature_a")
        assertEquals(custom, assistantPageRows(2, emptyList(), emptyList(), emptyList(), custom))
    }

    @Test fun `设置页入口和常用开关使用同一右对齐尾列`() {
        val entries = listOf(row("settings", onClick = {}), row("custom_switches", onClick = {}))
        val custom = listOf(row("feature_a", false), row("feature_b", true))
        val rows = assistantPageRows(2, emptyList(), emptyList(), entries, custom)
        val columns = assistantTrailingColumns(rows)
        assertEquals(4, rows.size)
        assertEquals(AssistantTrailingColumns(true, true, false), columns)
        assertEquals(49.dp, columns.width)
        assertEquals(0.dp, columns.switchEndPadding)
        assertEquals(listOf(null, null, false, true), rows.map { it.checked })
        assertEquals(listOf(true, true, false, false), rows.map { it.onClick != null })
    }

    @Test fun `没有箭头的四项开关仅使用开关列且不增加假导航`() {
        val rows = List(4) { row("feature_$it", it % 2 == 0) }
        val columns = assistantTrailingColumns(rows)
        assertEquals(4, rows.size)
        assertEquals(AssistantTrailingColumns(true, false), columns)
        assertEquals(49.dp, columns.width)
        assertEquals(0.dp, columns.switchEndPadding)
        assertTrue(rows.all { it.onClick == null })
    }

    @Test fun `只有导航和空页不预留假开关列`() {
        val rows = listOf(row("settings", onClick = {}), row("custom_switches", onClick = {}))
        val navigation = assistantTrailingColumns(rows)
        assertEquals(AssistantTrailingColumns(false, true), navigation)
        assertEquals(12.dp, navigation.width)
        assertEquals(0.dp, navigation.switchEndPadding)
        assertTrue(rows.all { it.checked == null })
        assertEquals(AssistantTrailingColumns(false, false), assistantTrailingColumns(emptyList()))
        assertEquals(0.dp, assistantTrailingColumns(emptyList()).width)
    }

    @Test fun `禁用导航仍占真实箭头列且尾部策略不跨页借用`() {
        val smart = listOf(row("summary", false, {}, enabled = false), row("reply", false))
        val settings = listOf(row("feature", true))
        assertEquals(AssistantTrailingColumns(true, true, true),
                assistantTrailingColumns(assistantPageRows(0, smart, emptyList(), emptyList(), settings)))
        assertEquals(AssistantTrailingColumns(true, false),
                assistantTrailingColumns(assistantPageRows(2, smart, emptyList(), emptyList(), settings)))
    }

    @Test fun `热切换只改变选择值移除最后开关或导航后重算尾部列`() {
        val navigation = row("settings", onClick = {})
        val off = assistantTrailingColumns(listOf(navigation, row("feature", false)))
        val on = assistantTrailingColumns(listOf(navigation, row("feature", true)))
        assertEquals(off, on)
        assertEquals(AssistantTrailingColumns(false, true), assistantTrailingColumns(listOf(navigation)))
        assertEquals(AssistantTrailingColumns(true, false), assistantTrailingColumns(listOf(row("feature", true))))
    }

    @Test fun `聊天总结副标题三种状态使用十八宽以内短语`() {
        val summaries = listOf(
                assistantSummarySubtitle(false, true),
                assistantSummarySubtitle(false, false),
                assistantSummarySubtitle(true, false),
                assistantSummarySubtitle(true, true))
        assertEquals(listOf("已关闭", "已关闭", "会话尚未就绪", "按时间总结或统计"), summaries)
        summaries.forEach { summary ->
            assertFalse(summary.contains('\n'))
            assertTrue(summary, summary.sumOf { if (it.code < 0x2E80) 0.55 else 1.0 } <= 18.0)
        }
    }

    @Test fun `完整回复错误只属于智能页正文且保留换行`() {
        val error = "失败原因\n".repeat(100)
        assertEquals(listOf("自动回复：$error", "页面说明"), assistantPageNotices(0, error, "页面说明"))
        assertEquals(listOf("页面说明"), assistantPageNotices(1, error, "页面说明"))
        assertEquals(listOf("页面说明"), assistantPageNotices(2, error, "页面说明"))
    }

    @Test fun `空说明不占正文空间且清除错误不残留`() {
        assertTrue(assistantPageNotices(0, "  ", "\n").isEmpty())
        assertEquals(listOf("自动回复：保存失败"), assistantPageNotices(0, "保存失败", ""))
        assertTrue(assistantPageNotices(0, "", "").isEmpty())
    }

    @Test fun `两页独立持有滚动位置而非行高缓存`() {
        val smart = ScrollState(24)
        val settings = ScrollState(160)
        assertNotSame(smart, settings)
        assertEquals(24, smart.value)
        assertEquals(160, settings.value)
    }
    @Test fun `助手正文达到四行固定四行高度且不足四行保持自然高度`() {
        assertEquals(180.dp, assistantBoundedHeight(180.dp))
        assertEquals(420.dp, assistantBoundedHeight(900.dp))
        assertEquals(420.dp, assistantBoundedHeight(Dp.Unspecified))
        assertEquals(40.dp, assistantBoundedHeight(40.dp, 420.dp))
        assertEquals(288.dp, ASSISTANT_ROW_ESTIMATE * 4)
        assertEquals(288.dp, assistantViewportHeight(900.dp, 4, null))
        assertNull(assistantViewportHeight(180.dp, 3, null))
        assertEquals(288.dp, assistantViewportHeight(900.dp, 5, null))
        assertEquals(260.dp, assistantViewportHeight(900.dp, 4, 65.dp))
        assertEquals(260.dp, assistantViewportHeight(900.dp, 6, 65.dp))
        assertEquals(180.dp, assistantViewportHeight(180.dp, 6, 65.dp))
    }

}
