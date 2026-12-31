package com.x.ui

import com.x.config.XSettings
import com.x.diagnostics.FeatureHealth
import com.x.diagnostics.HealthState
import com.x.diagnostics.isIssue
import java.util.Locale

internal data class ChatUi(
        val antiRevokeEnabled: Boolean = false,
        val groupActivity: String = "",
        val swipeQuote: Boolean = XSettings.DEFAULT_SWIPE_QUOTE,
        val swipeRepeat: Boolean = XSettings.DEFAULT_SWIPE_REPEAT,
        val chatVoiceForwardEnabled: Boolean = true,
        val chatVoiceSaveEnabled: Boolean = true,
        val favoriteVoiceForwardEnabled: Boolean = true,
        val favoriteVoiceSaveEnabled: Boolean = true,
        val noticeEnabled: Boolean = true,
        val selfCustomNoticeEnabled: Boolean = false,
        val showNativeNoticeEnabled: Boolean = true,
        val noticeText: String = "",
        val noticeTimeFormat: String = "",
        val messageTimeEnabled: Boolean = false,
        val timePosition: String = "",
        val messageTimePattern: String = "",
        val messageTimeTextColor: String = "",
        val messageTimeTextColorDark: String = "",
        val messageTimeTextSize: String = "",
        val messageTimeMarginH: String = "",
        val messageTimeMarginV: String = "",
        val fakeVoiceDurationMs: String = "",
        val fakeVoiceDurationApplyForward: Boolean = false,
        val editMessageTimeEnabled: Boolean = false,
        val autoOriginalSend: Boolean = true,
        val autoOriginalLive: Boolean = true,
        val autoOriginalView: Boolean = true,
        val autoOriginalMerge: Boolean = true,
        val realNameGroupNickname: Boolean = XSettings.DEFAULT_REAL_NAME_GROUP_NICKNAME,
        val realNameMaskReplacement: String = "",
        val secMsgSendEnabled: Boolean = XSettings.DEFAULT_SEC_MSG_SEND,
        val secMsgAntiEnabled: Boolean = XSettings.DEFAULT_SEC_MSG_ANTI,
        val blockAtAll: Boolean = XSettings.DEFAULT_BLOCK_AT_ALL_NOTIFY,
        val blockAtMuteMe: Boolean = XSettings.DEFAULT_BLOCK_AT_MUTE_ME_NOTIFY,
        val blockAtMe: Boolean = XSettings.DEFAULT_BLOCK_AT_ME_NOTIFY,
        val imageToEmoji: Boolean = XSettings.DEFAULT_IMAGE_TO_EMOJI,
        val audioToVoice: Boolean = XSettings.DEFAULT_AUDIO_TO_VOICE,
        val emojiSaveAction: Boolean = XSettings.DEFAULT_EMOJI_SAVE_ACTION,
        val longPressRepeat: Boolean = XSettings.DEFAULT_LONG_PRESS_REPEAT,
        val editMessageContent: Boolean = XSettings.DEFAULT_EDIT_MESSAGE_CONTENT,
        val quickMarkReadMenu: Boolean = XSettings.DEFAULT_QUICK_MARK_READ_MENU
)

internal enum class FeatureGroup(val title: String) {
    CHAT("聊天"),
    MOMENTS("朋友圈"),
    ADS("广告"),
    PAYMENT("钱包"),
    OTHER("工具"),
    AI("智能")
}

internal enum class FeatureKind {
    AI,
    API,
    ANTI_REVOKE,
    MESSAGE_TIME,
    MESSAGE_TAIL,
    REAL_NAME_TAIL,
    MOMENTS_BOTTOM_DETAIL,
    SNS_ANTI_RECALL,
    FAKE_SNS,
    FAKE_LOCATION,
    GAME_EMOJI,
    FAKE_BALANCE,
    EXT_LOGIN,
    RED_PACKET_DETAILS,
    PAYMENT,
    MOMENTS_SOURCE,
    GROUP_ACTIVITY,
    REPEAT_MESSAGE,
    VOICE_FORWARD,
    EMOJI_SAVE,
    FAKE_VOICE_DURATION,
    EDIT_MESSAGE,
    AUTO_ORIGINAL_IMAGE,
    SEC_MSG,
    QUICK_MARK_READ,
    BLOCK_AT_NOTIFICATION,
    FRIEND_CHECK,
    WECHAT_STEP,
    DIAGNOSTICS,
    SCHEDULED_SEND,
    GENERIC
}

internal data class ToolsUi(
        val latitude: String = "",
        val longitude: String = "",
        val locationName: String = "",
        val dice: String = "",
        val rps: String = "",
        val gameEmojiMode: String = "",
        val appletEnabled: Boolean = true,
        val balanceAmount: String = "",
        val balanceMode: String = "",
        val extSyncRecent: Boolean = true,
        val extAutoDevice: Boolean = true,
        val redPacketFilterMode: String = "0",
        val redPacketWhitelist: String = "",
        val redPacketBlacklist: String = "",
        val redPacketDelayMs: String = "0",
        val redPacketGrabSelf: Boolean = XSettings.DEFAULT_RED_PACKET_GRAB_SELF,
        val transferFilterMode: String = "0",
        val transferWhitelist: String = "",
        val transferBlacklist: String = "",
        val transferDelayMs: String = "0",
        val stepAutoStep: String = "",
        val stepAutoStop: String = "",
        val stepQuietStart: String = "",
        val stepQuietEnd: String = ""
)

    internal data class MomentsUi(
        val chatMomentsForwardEnabled: Boolean = XSettings.DEFAULT_CHAT_MOMENTS_FORWARD,
        val snsForwardMomentAction: Boolean = XSettings.DEFAULT_SNS_FORWARD_MOMENT_ACTION,
        val snsDynamicAntiRecall: Boolean = XSettings.DEFAULT_SNS_DYNAMIC_ANTI_RECALL,
        val sourceLabel: String = "",
        val sourceRandom: Boolean = false,
        val messageTailSourceLabel: String = "",
        val messageTailSourceRandom: Boolean = false,
        val bottomDetailEnabled: Boolean = false,
        val textFormat: String = "",
        val timeFormat: String = "",
        val hideGroupIcon: Boolean = false,
        val deletedMark: String = "",
        val antiRecallEnabled: Boolean = false,
        val commentAntiRecallEnabled: Boolean = XSettings.DEFAULT_SNS_COMMENT_ANTI_RECALL,
        val commentDeletedMark: String = ""
)

/** 列表副标题展示不可用原因或功能效果。 */
internal fun FeatureUi.listSummary(): String {
    if (unavailable()) return pendingReason()
    return summary
}

internal fun FeatureUi.sectionTitle(): String = when (id) {
    "anti_revoke", "message_tail", "repeat_message", "edit_message", "remove_forward_limit",
    "block_typing_report", "sec_msg" -> "消息互动"
    "emoji_save", "voice_forward", "video_to_voice", "fake_voice_duration",
    "call_media_limit", "auto_original_image" -> "语音与图片"
    "message_time", "quick_mark_read", "block_at_notification" -> "状态与提醒"
    "profile_id", "real_name_tail", "group_member_inviter", "group_member_history",
    "group_activity", "friend_check" -> "好友与群聊"
    "tablet_mode", "ext_device_login", "disable_hot_update" -> "设备与登录"
    "fake_location", "game_emoji", "fake_scan_camera", "wechat_step" -> "常用工具"
    "plus_menu", "settings_entry", "qq_settings_entry" -> "模块入口"
    else -> group.title
}

internal class FeatureSearch(features: List<FeatureUi>) {
    private val entries = features.map { feature ->
        val text = with(feature) {
            listOf(id, title, summary, badge, group.title, sectionTitle(), listSummary())
                    .distinct().joinToString(" ").searchText()
        }
        feature to text
    }

    fun find(query: String): List<FeatureUi> {
        val terms = query.searchText().split(' ').filter { it.isNotEmpty() }
        return entries.mapNotNull { (feature, text) ->
            feature.takeIf { terms.all(text::contains) }
        }
    }
}

internal fun FeatureUi.onFeatureTab(): Boolean = kind != FeatureKind.AI && kind != FeatureKind.API &&
        kind != FeatureKind.DIAGNOSTICS && kind != FeatureKind.SCHEDULED_SEND

internal fun featureTabItems(features: List<FeatureUi>): List<FeatureUi> =
        features.filter(FeatureUi::onFeatureTab)

private val searchSpaces = Regex("\\s+")

private fun String.searchText(): String = lowercase(Locale.ROOT)
        .replace('_', ' ')
        .replace('-', ' ')
        .replace(searchSpaces, " ").trim()

internal data class FeatureUi(
        val id: String,
        val title: String,
        val summary: String,
        val enabled: Boolean,
        val switchEnabled: Boolean,
        val badge: String,
        val healthState: HealthState? = null,
        /** 功能依赖的宿主接口名，按目标 id 列出。 */
        val requiredTargets: List<String>,
        /** 本进程累计命中次数。 */
        val hits: Long = 0,
        /** 本进程累计失败次数。 */
        val failures: Long = 0,
        /** 最近一次运行的时钟时间，没跑过为空串。 */
        val lastSeen: String = "",
        /** 最近一次运行的时间戳，未运行时为 0。 */
        val lastSeenAt: Long = 0L,
        val group: FeatureGroup,
        val kind: FeatureKind = FeatureKind.GENERIC,
        val locked: Boolean = false,
        val blockedReason: String = "",
        val limitationReason: String = ""
)

/** 功能的必需依赖、安装与运行结论。 */
internal fun FeatureUi.withHealth(health: FeatureHealth?, blocked: String): FeatureUi {
    val missing = blocked.trim()
    val broken = health?.state == HealthState.ERROR || health?.state == HealthState.TARGET_MISSING
    val limitation = health?.error.orEmpty().takeIf { health?.state == HealthState.PARTIAL }.orEmpty()
    return copy(
            switchEnabled = switchEnabled && missing.isEmpty() && !broken,
            badge = when {
                missing.isNotEmpty() || health?.state == HealthState.TARGET_MISSING -> "待适配"
                health?.state == HealthState.ERROR -> "不可用"
                health != null -> health.state.label()
                else -> badge
            },
            healthState = health?.state,
            blockedReason = when {
                missing.isNotEmpty() -> missing
                broken -> health.error.ifBlank {
                    if (health.state == HealthState.TARGET_MISSING) "缺少必需接口" else "运行异常，当前无法生效"
                }
                else -> blockedReason
            },
            limitationReason = limitation
    )
}

internal fun FeatureUi.hasIssue(): Boolean = blockedReason.isNotBlank() || limitationReason.isNotBlank() ||
        healthState?.isIssue() == true

/** 主功能可用、仅部分可选接口未适配的功能。 */
internal fun FeatureUi.limited(): Boolean = switchEnabled && blockedReason.isBlank() &&
        (limitationReason.isNotBlank() || healthState == HealthState.PARTIAL)

internal fun FeatureUi.unavailable(): Boolean = if (limited()) false else hasIssue() || (!locked && !switchEnabled)

/** 可选接口未适配的说明文字。 */
internal fun FeatureUi.limitationDetail(): String = limitationReason.trim()

/** 功能不可用的原因：阻塞优先，其次受限，最后用页面给的兜底说明。 */
internal fun FeatureUi.issueReason(fallback: String = ""): String =
        blockedReason.trim().ifEmpty { limitationReason.trim().ifEmpty { fallback.trim() } }

internal fun FeatureUi.pendingReason(): String = issueReason().ifEmpty {
    when {
        healthState == HealthState.PARTIAL -> "部分子项未适配，其余功能可用"
        healthState == HealthState.DEFERRED -> "等待宿主运行时就绪"
        healthState == HealthState.TARGET_MISSING -> "缺少必需接口，当前无法生效"
        healthState == HealthState.ERROR -> "运行异常，当前无法生效"
        !switchEnabled -> "当前宿主版本不支持该功能"
        else -> "运行状态：$badge"
    }
}
