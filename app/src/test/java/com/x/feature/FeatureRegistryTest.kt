package com.x.feature

import com.x.feature.qq.QqFeatures
import com.x.feature.wechat.WeChatFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 功能清单按宿主拆分的单测。 */
class FeatureRegistryTest {

    @Test
    fun `每个宿主的清单数量固定`() {
        assertEquals(52, WeChatFeatures.all.size)
        assertEquals(6, FeatureRegistry.of(FeatureRegistry.QQ).size)
        assertEquals(58, FeatureRegistry.all.size)
    }

    @Test
    fun `编号不重复且归属正确`() {
        val items = FeatureRegistry.all
        assertEquals(items.size, items.map { it.id }.toSet().size)
        assertTrue(WeChatFeatures.all.all { it.hostId == FeatureRegistry.WECHAT })
        assertTrue(QqFeatures.all.all { it.hostId == FeatureRegistry.QQ })
    }

    @Test
    fun `微信清单覆盖全部设置页分组`() {
        assertEquals(
                setOf("CHAT", "MOMENTS", "ADS", "PAYMENT", "OTHER", "AI"),
                WeChatFeatures.all.map { it.group }.toSet()
        )
    }

    @Test
    fun `聊天转朋友圈并入父功能且视频转语音保持独立`() {
        assertNull(FeatureRegistry.find("chat_moments_forward"))
        val features = FeatureManager.featuresFor(FeatureRegistry.WECHAT)
        assertEquals(WeChatFeatures.all.map { it.id }.toSet(), features.map { it.spec.id }.toSet())
        assertEquals(1, features.count { it is com.x.feature.wechat.SnsForwardFeature })
        val video = WeChatFeatures.VIDEO_TO_VOICE
        assertEquals("CHAT", video.group)
        assertEquals("feature_video_to_voice_enabled", video.configKey)
        assertFalse(video.defaultEnabled)
        assertTrue(video.toggleable)
        assertFalse(video.locked)
        assertEquals(listOf("chat_bind", "message_menu_create", "message_menu_click"), video.requiredTargets)
        assertTrue(video.optionalTargets.containsAll(listOf("voice_info_remove", "voice_send_fail")))
        assertEquals(setOf("chat_video_path", "chat_video_path_msg", "chat_video_info", "chat_video_values", "chat_media_input"),
                video.optionalTargets.filter { it.startsWith("chat_") }.toSet())
        assertFalse(video.optionalTargets.any { it.startsWith("chat_image_") })
        assertEquals(video.optionalTargets.size, video.optionalTargets.toSet().size)
        assertEquals(17, WeChatFeatures.all.count { it.group == "CHAT" })
        val parent = WeChatFeatures.FAKE_SNS_FORWARD
        assertTrue(parent.optionalTargets.containsAll(listOf(
                "chat_bind", "message_menu_create", "message_menu_click", "message_identity", "ai_chat_talker",
                "chat_image_path", "chat_image_storage", "chat_image_record", "chat_image_record_msg", "chat_image_record_svr", "chat_image_by_id",
                "chat_video_path", "chat_video_path_msg", "chat_video_info",
                "chat_image_download_service", "chat_image_download", "chat_image_convert", "chat_video_values", "chat_media_input",
                "chat_live_media_factory", "chat_live_download_exec",
                "chat_multi_menu_create", "chat_multi_menu_click", "chat_multi_exit", "chat_multi_selected", "chat_multi_toggle")))
        assertFalse(parent.optionalTargets.contains("chat_image_values"))
        assertTrue(parent.optionalTargets.none { it in parent.requiredTargets })
        assertEquals(parent.optionalTargets.size, parent.optionalTargets.toSet().size)
        assertEquals(listOf("sns_menu_create", "sns_delete"), parent.requiredTargets)
    }

    @Test
    fun `图片助手合并勾选并入原功能且为可选锚点`() {
        val feature = WeChatFeatures.AUTO_ORIGINAL_IMAGE
        assertEquals("图片助手", feature.label)
        assertEquals("原图、实况、合并与看原图", feature.summary)
        assertTrue(feature.summary.length <= 12)
        assertEquals("feature_auto_original_image_enabled", feature.configKey)
        assertFalse(feature.defaultEnabled)
        assertTrue(feature.optionalTargets.containsAll(
                listOf("gallery_media_group_bar_checked", "gallery_media_group_chrome_visibility")))
        assertTrue(feature.optionalTargets.none { it in feature.requiredTargets })
    }

    @Test
    fun `防撤回共用宿主配置键`() {
        assertEquals("anti_revoke", WeChatFeatures.ANTI_REVOKE.configKey)
        assertFalse(WeChatFeatures.ANTI_REVOKE.defaultEnabled)
        assertTrue(WeChatFeatures.ANTI_REVOKE.requiresHostApis)
    }

    @Test
    fun `加号菜单入口可关闭，设置页入口必开`() {
        assertFalse(WeChatFeatures.PLUS_MENU.locked)
        assertTrue(WeChatFeatures.SETTINGS_ENTRY.locked)
        assertTrue(WeChatFeatures.PLUS_MENU.defaultEnabled)
        assertTrue(WeChatFeatures.SETTINGS_ENTRY.defaultEnabled)
    }

    @Test
    fun `除加号菜单外可切换功能默认关闭`() {
        val toggleable = (WeChatFeatures.all + QqFeatures.all)
                .filter { it.toggleable && !it.locked && it.id != WeChatFeatures.PLUS_MENU.id }
        assertTrue(toggleable.all { !it.defaultEnabled })
    }

    @Test
    fun `收藏语音并入语音转发保存`() {
        assertNull(FeatureRegistry.find("favorite_voice"))
        assertTrue(WeChatFeatures.VOICE_FORWARD.toggleable)
    }

    @Test
    fun `按编号查功能`() {
        assertNotNull(FeatureRegistry.find("message_time"))
        assertEquals("消息时间", FeatureRegistry.find("message_time")?.label)
        assertNull(FeatureRegistry.find("missing"))
    }

    @Test
    fun `朋友圈转发保留原生目标并将聊天能力声明为可选`() {
        val forward = WeChatFeatures.FAKE_SNS_FORWARD
        assertEquals("转发朋友圈", forward.label)
        assertTrue(forward.optionalTargets.containsAll(listOf(
                "sns_core_down_manager", "sns_core_video_service", "sns_core_acc_path",
                "sns_image_download", "sns_video_download", "sns_video_cdn_media_id",
                "sns_video_full_path", "sns_video_finished_path", "sns_video_path",
                "sns_video_thumb_path", "sns_media_file_path", "sns_big_name", "sns_string_id", "sns_forward_done"
        )))
        assertTrue(forward.optionalTargets.none { it in setOf(
                "ai_text_scene", "net_scene_queue", "scheduled_send_image", "scheduled_send_video",
                "display_name", "ai_contact_exclusions", "ai_contact_invisible"
        ) })
        assertEquals(listOf("sns_menu_create", "sns_delete"), forward.requiredTargets)
    }

    @Test
    fun `伪互动通讯录沿用共享读取能力且不阻断随机模式`() {
        for (feature in listOf(WeChatFeatures.FAKE_SNS_LIKE, WeChatFeatures.FAKE_SNS_COMMENT)) {
            assertEquals(listOf("sns_menu_create", "sns_delete"), feature.requiredTargets)
            assertEquals(setOf("message_identity", "ai_contact_exclusions", "ai_contact_invisible",
                    "display_name", "sns_like_tuple"),
                    feature.optionalTargets.toSet())
        }
    }

    @Test
    fun `评论防删除声明独立展示与删除目标且不阻断动态防删除`() {
        val retention = WeChatFeatures.SNS_ANTI_RECALL
        assertEquals(listOf("sns_delete"), retention.requiredTargets)
        assertTrue(retention.optionalTargets.containsAll(listOf(
                "sns_comment_read", "sns_comment_bind", "sns_comment_format", "sns_comment_delete"
        )))
        assertFalse(retention.optionalTargets.contains("sns_menu_create"))
    }

    @Test
    fun `默认值跟随宿主行为`() {
        assertFalse(WeChatFeatures.MESSAGE_TIME.defaultEnabled)
        assertFalse(WeChatFeatures.SNS_ANTI_RECALL.defaultEnabled)
        assertTrue(WeChatFeatures.HOST_DIAGNOSTICS.defaultEnabled)
        assertTrue(QqFeatures.HOST_DIAGNOSTICS.defaultEnabled)
    }

    @Test
    fun `两个宿主的启动诊断各自独立`() {
        assertEquals("host_diagnostics", WeChatFeatures.HOST_DIAGNOSTICS.id)
        assertEquals("qq_host_diagnostics", QqFeatures.HOST_DIAGNOSTICS.id)
        assertEquals(
                WeChatFeatures.HOST_DIAGNOSTICS.configKey,
                QqFeatures.HOST_DIAGNOSTICS.configKey
        )
        assertEquals("OTHER", QqFeatures.HOST_DIAGNOSTICS.group)
    }
}
