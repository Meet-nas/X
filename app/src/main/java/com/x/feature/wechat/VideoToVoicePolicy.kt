package com.x.feature.wechat

/** 聊天普通视频的转换入口。 */
internal object VideoToVoicePolicy {
    fun accepts(type: Int, talker: String?, messageId: Long): Boolean =
            (type == 43 || type == 62) && !talker.isNullOrBlank() && messageId > 0

    fun videoDuration(microseconds: Long?) {
        require(microseconds != null && microseconds > 0L) { "无法确认完整视频时长，暂不支持转换" }
        require(microseconds <= 60_000_000L) { "视频超过 60 秒，暂不支持转换" }
    }

    fun mayRetry(result: VoiceSendOperation.Result): Boolean = when (result.stage) {
        VoiceSendOperation.Stage.READY -> result.recovery == VoiceSendOperation.Recovery.NONE
        VoiceSendOperation.Stage.INSERT, VoiceSendOperation.Stage.COPY -> result.recovery == VoiceSendOperation.Recovery.REMOVED
        else -> false
    }
}
