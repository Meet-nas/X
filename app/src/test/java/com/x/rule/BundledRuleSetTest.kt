package com.x.rule

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内置规则集必须能被运行时解析器接受。 */
class BundledRuleSetTest {

    private fun load(hostId: String): RuleSet {
        val file = File("src/main/assets/anchors/$hostId.json")
        assertTrue("缺少 $hostId 规则文件", file.exists())
        return RuleSetParser.parse(file.readText(), "asset")
    }

    @Test
    fun wechatRuleSetParses() {
        val rules = load("wechat").rules
        assertTrue(rules.size > 60)
        assertTrue(rules.all { it.usable() })
    }

    @Test
    fun anyOfParses() {
        val rule = RuleSetParser.parse(
                """{"hostId":"wechat","rulesVersion":1,"rules":[{"id":"t","name":"测试","classStrings":["a"],"anyOf":[{"methodName":"Y"},{"methodName":"Z"}]}]}""",
                "inline"
        ).rules.single()
        assertEquals(2, rule.anyOf.size)
    }

    @Test
    fun qqRuleSetParses() {
        val rules = load("qq").rules
        assertEquals(6, rules.size)
        assertTrue(rules.all { it.usable() })
    }

    @Test fun momentsSourceTargetsMatchBundledRules() {
        val rules = load("wechat").selectForVersion(3240L)
        assertTrue(rules.conflictIds.isEmpty())
        assertEquals(setOf("source_commit", "source_sdk_id", "source_sdk_name"),
                rules.ruleSet.rules.map { it.id }.filter { it.startsWith("source_") }.toSet())
    }

    @Test fun scheduledSendAnchorsMatchBothHostVersions() {
        val bundled = load("wechat")
        val ids = setOf("scheduled_send_image", "scheduled_send_video", "scheduled_send_file")
        for (version in listOf(3220L, 3240L)) {
            val rules = bundled.filterByVersion(version).rules.map { it.id }.toSet()
            assertTrue(rules.containsAll(ids))
        }
    }

    @Test fun chatTimeFormatUsesNativeTimeUtilForBothHostVersions() {
        val bundled = load("wechat")
        for (version in listOf(3220L, 3240L)) {
            val rule = bundled.filterByVersion(version).rules.single { it.id == "chat_time_format" }
            assertEquals(listOf("MicroMsg.TimeUtil"), rule.classStrings)
            assertEquals(listOf("android.content.Context", "long", "boolean", "boolean"), rule.paramTypes)
            assertEquals("java.lang.CharSequence", rule.returnType)
        }
    }

    @Test fun batchForwardCompletionIsNativeAndSingleTargetForBothVersions() {
        val bundled = load("wechat")
        for (version in listOf(3220L, 3240L)) {
            val rule = bundled.filterByVersion(version).rules.single { it.id == "sns_forward_done" }
            assertEquals("com.tencent.mm.ui.transmit.MsgRetransmitUI", rule.methodShape?.declaredClass?.value)
            assertEquals(listOf("sendResult", "SendMsgUsernames"), rule.strings)
            assertTrue(rule.exactStrings)
            assertEquals(listOf("java.lang.String"), rule.paramTypes)
            assertEquals("void", rule.returnType)
        }
    }

    @Test fun commentRetentionAnchorsCoverBindingFormattingAndDeletionForBothVersions() {
        val bundled = load("wechat")
        for (version in listOf(3220L, 3240L)) {
            val selection = bundled.selectForVersion(version)
            assertTrue(selection.conflictIds.isEmpty())
            val rules = selection.ruleSet.rules.associateBy { it.id }
            val read = rules.getValue("sns_comment_read")
            assertEquals(listOf("com.tencent.mm.plugin.sns.storage.SnsInfo"), read.paramTypes)
            assertEquals("com.tencent.mm.protocal.protobuf.SnsObject", read.returnType)
            assertEquals(listOf("getMergeSnsObject", "com.tencent.mm.plugin.sns.model.SnsInfoStorageLogic"),
                    read.strings)
            assertTrue(read.exactStrings)
            val bind = rules.getValue("sns_comment_bind")
            assertEquals(10, bind.paramCount)
            assertEquals(listOf("snsInfoToSnsStruct", "com.tencent.mm.plugin.sns.data.SnsUtil",
                    "mSnsInfo is null, why?"), bind.strings)
            assertTrue(bind.exactStrings)
            val format = rules.getValue("sns_comment_format")
            assertEquals(listOf("com.tencent.mm.plugin.sns.ui.widget.SnsCommentUtil"), format.classStrings)
            assertEquals(9, format.paramCount)
            assertEquals("java.lang.CharSequence", format.returnType)
            assertEquals(listOf("android.content.Context", null, null, "int", "java.lang.String",
                    "int", "boolean", "boolean", "com.tencent.mm.plugin.sns.storage.SnsInfo"),
                    format.methodShape?.params?.positional?.map { it.type?.value })
            val delete = rules.getValue("sns_comment_delete")
            assertEquals(listOf("long", "long", "int"), delete.paramTypes)
            assertEquals("boolean", delete.returnType)
            assertTrue(delete.exactStrings)
            assertTrue(listOf(read, bind, format, delete).none { it.all })
        }
    }

    @Test fun chatMediaAndMultiSelectionAnchorsCoverBothHostVersions() {
        val bundled = load("wechat")
        val ids = setOf("chat_image_path", "chat_image_storage", "chat_image_record", "chat_image_record_msg", "chat_image_record_svr", "chat_image_by_id",
                "chat_image_download", "chat_image_download_service", "chat_image_convert", "chat_video_path", "chat_video_path_msg", "chat_video_info",
                "chat_video_values", "chat_media_input", "chat_live_media_factory", "chat_live_download_exec",
                "chat_multi_menu_create", "chat_multi_menu_click", "chat_multi_exit", "chat_multi_selected", "chat_multi_toggle")
        assertEquals(136, bundled.rulesVersion)
        assertTrue(bundled.filterByVersion(3200L).rules.none { it.id in ids })
        for (version in listOf(3220L, 3240L)) {
            val selection = bundled.selectForVersion(version)
            assertTrue(selection.conflictIds.isEmpty())
            assertEquals(193, selection.ruleSet.rules.size)
            val rules = selection.ruleSet.rules.associateBy { it.id }
            assertTrue(rules.keys.containsAll(ids))
            assertTrue(ids.all { !rules.getValue(it).all })
            val path = rules.getValue("chat_image_path")
            assertEquals(listOf("[getBigPicPath] msg is null."), path.strings)
            assertTrue(path.exactStrings)
            assertEquals(1, path.paramCount)
            assertEquals("java.lang.String", path.returnType)
            val storage = rules.getValue("chat_image_storage")
            assertEquals(0, storage.paramCount)
            assertEquals(AccessFlag(8, contains = true), storage.methodShape?.accessFlags)
            assertEquals(listOf("[getBigPicPath] msg is null."),
                    storage.methodShape?.returnTypeShape?.usingStrings?.map { it.value })
            val record = rules.getValue("chat_image_record")
            assertEquals(listOf("[getBigPicPath] msg is null."), record.classStrings)
            assertEquals(listOf("msglocalid=? AND msgTalker=?"), record.strings)
            assertTrue(record.exactStrings)
            assertEquals(listOf("java.lang.String", "long"), record.paramTypes)
            val recordMsg = rules.getValue("chat_image_record_msg")
            assertEquals(listOf("deleteByMsg can't find correspond imgInfo"), recordMsg.strings)
            assertEquals(1, recordMsg.paramCount)
            val recordSvr = rules.getValue("chat_image_record_svr")
            assertEquals(listOf("[getBigPicPath] msg is null."), recordSvr.classStrings)
            assertEquals(listOf("msgSvrId=?"), recordSvr.strings)
            assertTrue(recordSvr.exactStrings)
            assertEquals(listOf("java.lang.String", "long"), recordSvr.paramTypes)
            val videoMsg = rules.getValue("chat_video_path_msg")
            assertEquals(listOf("msgInfo"), videoMsg.strings)
            assertEquals("java.lang.String", videoMsg.returnType)
            assertEquals("android.content.ContentValues",
                    record.methodShape?.returnTypeShape?.methods?.single()?.returnType?.value)
            val liveFactory = rules.getValue("chat_live_media_factory")
            assertEquals(listOf("create ChatLiveMediaInfo with MediaInfoLevel.DEFAULT("), liveFactory.strings)
            assertTrue(liveFactory.exactStrings)
            assertEquals(2, liveFactory.paramCount)
            val liveDownload = rules.getValue("chat_live_download_exec")
            assertEquals(listOf("MicroMsg.ImgUpload.MsgImgFeatureService"), liveDownload.classStrings)
            assertEquals(2, liveDownload.paramCount)
            assertEquals("java.lang.Object", liveDownload.returnType)
            assertEquals(AccessFlag(1, contains = true), liveDownload.methodShape?.accessFlags)
            val byId = rules.getValue("chat_image_by_id")
            assertEquals(listOf("java.lang.Long"), byId.paramTypes)
            assertEquals(listOf("id=?"), byId.strings)
            assertTrue(byId.exactStrings)
            val download = rules.getValue("chat_image_download")
            assertEquals(listOf("ModelImage.DownloadImgService", "] add failed, task already done"), download.strings)
            assertTrue(download.exactStrings)
            assertEquals(8, download.paramCount)
            assertEquals("int", download.returnType)
            assertEquals(listOf("long", "com.tencent.mm.plugin.msg.MsgIdTalker", "int", "java.lang.Object", "int", null, "int", "boolean"),
                    download.methodShape?.params?.positional?.map { it.type?.value })
            assertEquals(listOf(if (version >= 3240L) "Ly71/j;" else "Lg61/j;"),
                    rules.getValue("chat_image_download_service").usingFields)
            val imageConversion = rules.getValue("chat_image_convert")
            assertEquals(listOf("wxam2pic psdk %d, %d, %d, %d"), imageConversion.strings)
            assertTrue(imageConversion.exactStrings)
            assertEquals(3, imageConversion.paramCount)
            assertEquals(listOf("java.lang.String", "java.lang.String", "int"), imageConversion.paramTypes)
            assertEquals("int", imageConversion.returnType)
            val conversion = rules.getValue("chat_video_values")
            assertEquals(listOf("filename", "msglocalid", "totallen", "filenowsize", "netoffset"), conversion.strings)
            assertEquals("android.content.ContentValues", conversion.returnType)
            assertEquals(0, conversion.paramCount)
            val input = rules.getValue("chat_media_input")
            assertEquals(listOf("java.lang.String"), input.paramTypes)
            assertEquals("java.io.InputStream", input.returnType)
            assertEquals(AccessFlag(8, contains = true), input.methodShape?.accessFlags)
            assertEquals(if (version >= 3240L) "com.tencent.mm.vfs.d7" else "com.tencent.mm.vfs.z6",
                    input.methodShape?.declaredClass?.value)
            val video = rules.getValue("chat_video_path")
            assertEquals(listOf("MicroMsg.C2CVideoPathFeatureService", "success restore file, from ", ".mp4"), video.strings)
            assertTrue(video.exactStrings)
            assertEquals(listOf("java.lang.String"), video.paramTypes)
            assertEquals("java.lang.String", video.returnType)
            val info = rules.getValue("chat_video_info")
            assertEquals(listOf("java.lang.String"), info.paramTypes)
            assertEquals(AccessFlag(8, contains = true), info.methodShape?.accessFlags)
            assertEquals(listOf("MicroMsg.VideoLogic"), info.classShape?.usingStrings?.map { it.value })
            assertEquals(listOf("VideoInfo{fileName='"), info.methodShape?.returnTypeShape?.usingStrings?.map { it.value })
            val create = rules.getValue("chat_multi_menu_create")
            assertEquals("onCreateMMMenu", create.methodName)
            assertEquals(listOf("Lcom/tencent/wework/api/WWAPIFactory;->a(Landroid/content/Context;)Lcom/tencent/wework/api/IWWAPI;"), create.invokes)
            val click = rules.getValue("chat_multi_menu_click")
            assertEquals("onMMMenuItemSelected", click.methodName)
            assertEquals(listOf("FinalShareCountByType"), click.strings)
            assertTrue(click.exactStrings)
            val exit = rules.getValue("chat_multi_exit")
            assertEquals(listOf("MicroMsg.ChattingMoreBtnBarHelper"), exit.classStrings)
            assertEquals(0, exit.paramCount)
            assertEquals("void", exit.returnType)
            assertEquals(listOf("Lcom/tencent/mm/ui/chatting/x3;->a()V"), exit.invokes)
            val selected = rules.getValue("chat_multi_selected")
            assertEquals("Lcom/tencent/mm/ui/chatting/component/", selected.packagePrefix)
            assertEquals(0, selected.paramCount)
            assertEquals("java.util.List", selected.returnType)
            assertEquals(listOf("Ljava/util/Collections;->sort(Ljava/util/List;Ljava/util/Comparator;)V"), selected.invokes)
            val toggle = rules.getValue("chat_multi_toggle")
            assertEquals("Lcom/tencent/mm/ui/chatting/adapter/", toggle.packagePrefix)
            assertEquals(listOf("com.tencent.mm.plugin.msg.MsgIdTalker"), toggle.paramTypes)
            assertEquals("boolean", toggle.returnType)
            assertEquals(listOf("Ljava/util/concurrent/CopyOnWriteArraySet;->remove(Ljava/lang/Object;)Z"), toggle.invokes)
        }
    }

    @Test fun messageDigestRetainsCompleteOrderedBusinessContractForBothVersions() {
        val bundled = load("wechat")
        assertEquals(136, bundled.rulesVersion)
        for (version in listOf(3200L, 3220L)) {
            val digest = bundled.filterByVersion(version).rules.single { it.id == "message_digest" }
            assertEquals(5, digest.paramCount)
            assertEquals("java.lang.String", digest.returnType)
            val params = requireNotNull(digest.methodShape?.params)
            assertEquals(5..5, params.count)
            assertEquals(5, params.positional.size)
            assertEquals(listOf("[setRevokeContent] msgId=%d, revokeContent=%s"),
                    params.positional[0].typeShape?.usingStrings?.map { it.value })
            assertEquals(listOf("com.tencent.mm.pointers.PString", "com.tencent.mm.pointers.PString",
                    "com.tencent.mm.pointers.PInt", "boolean"),
                    params.positional.drop(1).map { it.type?.value })
            assertEquals("message_identity", digest.derive?.from)
            assertEquals("invokeReturnType", digest.derive?.use)
        }
    }

    @Test fun convertPanelAnchorsCoverBothHostVersionsWithoutWindows() {
        val bundled = load("wechat")
        val ids = listOf("emoji_process_path", "emoji_type47_send", "emoji_mgr_from_service",
                "emoji_storage_mgr_singleton", "emoji_info_storage_get", "emoji_lookup_by_md5", "voice_cdn_scene")
        for (version in listOf(3220L, 3240L)) {
            val selection = bundled.selectForVersion(version)
            assertTrue(selection.conflictIds.isEmpty())
            val rules = selection.ruleSet.rules.associateBy { it.id }
            assertTrue(rules.keys.containsAll(ids))
            for (id in ids) {
                val rule = rules.getValue(id)
                assertEquals(null, rule.minVersionCode)
                assertEquals(null, rule.maxVersionCode)
                assertTrue(!rule.all)
            }
            assertEquals("java.lang.String", rules.getValue("emoji_process_path").returnType)
            assertEquals(5, rules.getValue("emoji_type47_send").paramCount)
            assertEquals("class", rules.getValue("voice_cdn_scene").kind)
            assertEquals("com.tencent.mm.storage.emotion.EmojiInfo", rules.getValue("emoji_lookup_by_md5").returnType)
        }
    }
}