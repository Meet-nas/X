package com.x.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.x.ai.AiCancellation
import com.x.ai.AiReplyState
import com.x.ai.AiReplyStatus
import com.x.ui.components.*
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 当前会话自动回复的乐观选择、保存结果与错误。 */
internal class AssistantReplyControl(initial: Boolean) {
    var selected by mutableStateOf(initial)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private var confirmed = initial
    private var generation = 0L
    private var call: AiCancellation? = null
    private var disposed = false

    fun sync(value: Boolean) {
        if (!saving && !disposed) {
            confirmed = value
            selected = value
        }
    }

    fun toggle(value: Boolean, submit: (Boolean, (Result<Boolean>) -> Unit) -> AiCancellation) {
        if (disposed) return
        val token = ++generation
        call?.cancel()
        call = null
        selected = value
        saving = true
        error = ""
        fun finish(result: Result<Boolean>) {
            if (disposed || generation != token || !saving) return
            saving = false
            call = null
            result.onSuccess { selected = it; confirmed = it }
                    .onFailure { selected = confirmed; error = it.message?.takeIf(String::isNotBlank) ?: "保存失败，请重试" }
        }
        try {
            val started = submit(value, ::finish)
            if (disposed || generation != token) started.cancel()
            else if (saving) call = started
        } catch (failure: Exception) {
            finish(Result.failure(failure))
        }
    }

    fun cancel() {
        disposed = true
        generation++
        call?.cancel()
        call = null
        saving = false
    }
}

internal fun assistantReplySummary(
        featureOn: Boolean, available: Boolean, selected: Boolean, saving: Boolean,
        group: Boolean, status: AiReplyStatus?
): String {
    val state = when {
        saving -> if (selected) "正在开启" else "正在关闭"
        !featureOn -> "功能未开启"
        !available -> "会话尚未就绪"
        !selected -> "本会话已关闭"
        status == null -> "等待新消息"
        else -> when (status.state) {
            AiReplyState.WAITING -> "准备回复"
            AiReplyState.BUSY -> "排队回复"
            AiReplyState.UNAVAILABLE -> "等待通道"
            AiReplyState.GENERATING -> "正在生成"
            AiReplyState.SENT -> "已提交"
            AiReplyState.CANCELED -> "已取消"
            AiReplyState.FAILED -> "发送失败"
        }
    }
    return if (group) "仅@我 · $state" else state
}

private val LocalAssistantPageActive = staticCompositionLocalOf { true }
private const val ASSISTANT_MOTION_MS = 240
internal val ASSISTANT_ROW_ESTIMATE = 72.dp
internal const val ASSISTANT_VISIBLE_ROWS = 4

/** 助手行的业务身份、正文与真实操作。 */
internal class AssistantItem(
        val id: String, val title: String, val summary: String, val icon: ImageVector,
        val enabled: Boolean = true, val checked: Boolean? = null,
        val switchEnabled: Boolean = enabled, val onCheckedChange: ((Boolean) -> Unit)? = null,
        val onClick: (() -> Unit)? = null
)

internal fun <T> assistantPageRows(
        page: Int, smartRows: List<T>, convertRows: List<T>, settingRows: List<T>, customRows: List<T>
): List<T> = when (page) {
    0 -> smartRows
    1 -> convertRows
    else -> settingRows + customRows
}

/** 原四个智能功能全关而转换可用时默认落「转换」Tab，否则落「智能」Tab。 */
internal fun assistantInitialActionsTab(smartAnyOn: Boolean, convertAnyReady: Boolean): Int =
        if (!smartAnyOn && convertAnyReady) 1 else 0

internal fun assistantConvertSummary(ready: Boolean, readyText: String): String =
        if (ready) readyText else "已关闭"

/** 助手列表最多显示四行；超过四行时固定为四行高度并在页内滚动。 */
internal fun assistantBoundedHeight(available: Dp, max: Dp = 420.dp): Dp =
        if (available == Dp.Unspecified || available == Dp.Infinity || available <= 0.dp) max
        else minOf(available, max)

/** 达到四行时固定为统一行高的四行高度，不足四行返回 null 按内容自然高度布局。 */
internal fun assistantViewportHeight(available: Dp, rowCount: Int, rowHeight: Dp?): Dp? {
    if (rowCount < ASSISTANT_VISIBLE_ROWS) return null
    val limit = assistantBoundedHeight(available)
    val four = (rowHeight?.takeIf { it > 0.dp } ?: ASSISTANT_ROW_ESTIMATE) * ASSISTANT_VISIBLE_ROWS
    return minOf(limit, four)
}

/** 本页真实开关与导航箭头共用的尾部列；同行同时有两种控件时才分列，否则单列右对齐。 */
internal data class AssistantTrailingColumns(
        val hasSwitch: Boolean, val hasNavigation: Boolean, val paired: Boolean = false
) {
    val width get() = when {
        paired -> 49.dp + 8.dp + 12.dp
        hasSwitch -> 49.dp
        hasNavigation -> 12.dp
        else -> 0.dp
    }
    val switchEndPadding get() = if (paired) 20.dp else 0.dp
}

internal fun assistantTrailingColumns(rows: List<AssistantItem>) = AssistantTrailingColumns(
        hasSwitch = rows.any { it.checked != null },
        hasNavigation = rows.any { it.onClick != null },
        paired = rows.any { it.checked != null && it.onClick != null })

internal fun assistantSummarySubtitle(featureOn: Boolean, available: Boolean): String = when {
    !featureOn -> "已关闭"
    !available -> "会话尚未就绪"
    else -> "按时间总结或统计"
}

internal fun assistantPageNotices(page: Int, replyFailure: String, message: String): List<String> = buildList {
    if (page == 0 && replyFailure.isNotBlank()) add("自动回复：$replyFailure")
    if (message.isNotBlank()) add(message)
}

/** 模块助手正文区域：有界高度内的平铺卡片列表、独立滚动与水平切页。 */
@Composable
internal fun ColumnScope.AssistantPages(
        selected: Int, smartRows: List<AssistantItem>, convertRows: List<AssistantItem>,
        settingRows: List<AssistantItem>, customRows: List<AssistantItem>,
        smartState: ScrollState, convertState: ScrollState, settingState: ScrollState,
        replyFailure: String, message: String, progress: String?
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var rowHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val pageHeight = assistantBoundedHeight(maxHeight)
        val measuredRow = if (rowHeightPx > 0) with(density) { rowHeightPx.toDp() } else null
        AnimatedContent(
            targetState = selected,
            modifier = Modifier.fillMaxWidth().heightIn(max = pageHeight),
            transitionSpec = {
                val direction = (if (targetState > initialState) 1 else -1) * (if (rtl) -1 else 1)
                (slideInHorizontally(tween(ASSISTANT_MOTION_MS, easing = FastOutSlowInEasing)) { direction * it } togetherWith
                        slideOutHorizontally(tween(ASSISTANT_MOTION_MS, easing = FastOutSlowInEasing)) { -direction * it })
                        .using(SizeTransform(clip = true, sizeAnimationSpec = { _, _ ->
                            tween(ASSISTANT_MOTION_MS, easing = FastOutSlowInEasing)
                        }))
            },
            label = "assistantPages"
        ) { page ->
            val active = page == selected
            val rows = assistantPageRows(page, smartRows, convertRows, settingRows, customRows)
            val trailingColumns = assistantTrailingColumns(rows)
            val viewportHeight = assistantViewportHeight(pageHeight, rows.size, measuredRow)
            CompositionLocalProvider(LocalAssistantPageActive provides active) {
                Column(Modifier.fillMaxWidth()
                        .then(if (viewportHeight != null) Modifier.height(viewportHeight) else Modifier)
                        .then(if (active) Modifier else Modifier.clearAndSetSemantics {})
                        .verticalScroll(when (page) {
                            0 -> smartState
                            1 -> convertState
                            else -> settingState
                        })) {
                    if (rows.isNotEmpty()) {
                        Card(modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                            rows.forEachIndexed { index, row ->
                                key(row.id) {
                                    Box(if (index == 0) Modifier.onSizeChanged { size ->
                                        if (rowHeightPx != size.height) rowHeightPx = size.height
                                    } else Modifier) {
                                        AssistantRow(row, trailingColumns)
                                    }
                                }
                            }
                        }
                    }
                    assistantPageNotices(page, replyFailure, message).forEach { notice ->
                        SelectionContainer {
                            Text(notice, modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = 12.dp).padding(bottom = 12.dp),
                                    style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface)
                        }
                    }
                    if (progress != null) Box(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        XProgressCard(progress)
                    }
                }
            }
        }
    }
}

/** 模块助手行：统一图文起点与尾部边距，导航和开关独立响应。 */
@Composable
internal fun AssistantRow(item: AssistantItem, trailingColumns: AssistantTrailingColumns) = with(item) {
    val active = LocalAssistantPageActive.current
    val rowEnabled = enabled
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val colors = MiuixTheme.colorScheme
    BasicComponent(
            modifier = if (active) Modifier else Modifier.clearAndSetSemantics {},
            enabled = rowEnabled,
            onClick = onClick?.takeIf { active },
            startAction = { XPreferenceIcon(icon, rowEnabled) },
            endActions = {
                Box(Modifier.width(trailingColumns.width).heightIn(min = 32.dp)) {
                    if (checked != null) Switch(checked = checked,
                            onCheckedChange = if (active) onCheckedChange else null,
                            enabled = switchEnabled,
                            modifier = Modifier.align(Alignment.CenterEnd)
                                    .padding(end = trailingColumns.switchEndPadding)
                                    .semantics { contentDescription = "$title 开关" })
                    if (onClick != null) Box(Modifier.align(Alignment.CenterEnd).width(12.dp).height(32.dp),
                            contentAlignment = Alignment.Center) {
                        Icon(XIcons.ArrowRight, contentDescription = null,
                                tint = if (rowEnabled) colors.onSurfaceVariantActions else colors.disabledOnSurface,
                                modifier = Modifier.size(10.dp, 16.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f })
                    }
                }
            }
    ) {
        Text(title, style = MiuixTheme.textStyles.headline1, fontWeight = FontWeight.Medium,
                color = if (rowEnabled) colors.onBackground else colors.disabledOnSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(summary, style = MiuixTheme.textStyles.body2,
                color = if (rowEnabled) colors.onSurfaceVariantSummary else colors.disabledOnSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
