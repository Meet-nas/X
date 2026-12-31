package com.x.feature.wechat

import com.x.api.AudioTrackPolicy
import com.x.feature.wechat.VoiceSendOperation.Recovery
import com.x.feature.wechat.VoiceSendOperation.Stage
import org.junit.Assert.*
import org.junit.Test

class VideoToVoicePolicyTest {
    @Test fun `只接受有原会话及消息坐标的普通视频`() {
        assertTrue(VideoToVoicePolicy.accepts(43, "friend", 1))
        assertTrue(VideoToVoicePolicy.accepts(62, "room@chatroom", 2))
        for (type in listOf(0, 3, 34, 49, 0x10000 + 43, 0x10000 + 62)) {
            assertFalse(VideoToVoicePolicy.accepts(type, "friend", 1))
        }
        assertFalse(VideoToVoicePolicy.accepts(43, null, 1))
        assertFalse(VideoToVoicePolicy.accepts(43, " ", 1))
        assertFalse(VideoToVoicePolicy.accepts(43, "friend", 0))
    }

    @Test fun `时长上限严格为六十秒而非容差截断`() {
        AudioTrackPolicy.duration(0)
        AudioTrackPolicy.duration(59_999_999)
        AudioTrackPolicy.duration(60_000_000)
        assertTrue(runCatching { AudioTrackPolicy.duration(60_000_001) }.isFailure)
        assertTrue(runCatching { AudioTrackPolicy.duration(60_500_000) }.isFailure)
        assertTrue(runCatching { AudioTrackPolicy.duration(-1) }.isFailure)
    }

    @Test fun `视频本身超过六十秒或时长不明时即使音轨很短也拒绝`() {
        VideoToVoicePolicy.videoDuration(1L)
        VideoToVoicePolicy.videoDuration(59_999_999L)
        VideoToVoicePolicy.videoDuration(60_000_000L)
        for (duration in listOf(null, 0L, -1L, 60_000_001L, Long.MAX_VALUE)) {
            assertTrue("duration=$duration", runCatching { VideoToVoicePolicy.videoDuration(duration) }.isFailure)
        }
    }

    @Test fun `仅明确未写入消息且已回滚的失败开放重试`() {
        assertTrue(VideoToVoicePolicy.mayRetry(VoiceSendOperation.Result(Stage.READY)))
        assertTrue(VideoToVoicePolicy.mayRetry(VoiceSendOperation.Result(Stage.INSERT, Recovery.REMOVED)))
        assertTrue(VideoToVoicePolicy.mayRetry(VoiceSendOperation.Result(Stage.COPY, Recovery.REMOVED)))
        assertFalse(VideoToVoicePolicy.mayRetry(VoiceSendOperation.Result(Stage.INSERT, Recovery.NONE)))
        assertFalse(VideoToVoicePolicy.mayRetry(VoiceSendOperation.Result(Stage.COPY, Recovery.RETAINED)))
        for (stage in listOf(Stage.RECORD, Stage.SUBMIT, Stage.QUEUED)) {
            for (recovery in Recovery.entries) {
                assertFalse("stage=$stage recovery=$recovery",
                        VideoToVoicePolicy.mayRetry(VoiceSendOperation.Result(stage, recovery)))
            }
        }
    }
}
