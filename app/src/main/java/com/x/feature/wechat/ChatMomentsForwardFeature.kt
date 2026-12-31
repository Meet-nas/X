package com.x.feature.wechat

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import com.x.compat.PreparedForward
import com.x.compat.PreparedImage
import com.x.compat.SnsMomentAccess
import com.x.compat.SnsSnapshot
import com.x.config.XSettings
import com.x.core.HostMediaCache
import com.x.core.Reflect
import com.x.core.XLog
import com.x.diagnostics.FeatureCapability
import com.x.feature.FeatureContext
import com.x.host.SelfAccount
import com.x.ui.ChatMediaPreparationOverlay
import com.x.host.XActivity
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.net.URI
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/** 一次准备、会话快照和原生编辑器持有的媒体文件。 */
internal class ChatMomentsForwardRuntime(private val context: FeatureContext) {
    private data class Session(val footer: WeakReference<View>, val talker: String)
    private class Task(
            val activity: Activity,
            val account: String,
            val session: Session,
            val directory: File,
            val selection: ChatMultiSelectBridge.Selection?,
            val single: ChatBinding.MessageInfo?,
            val trace: ChatForwardTrace
    ) {
        val lease = ChatMomentsMediaLease()
        val timing = ChatPreparationPolicy()
        @Volatile var cache: HostMediaCache.Lease? = null
        @Volatile var stage = "正在准备消息"
        var editor: Activity? = null
        var worker: Thread? = null
        var retainMedia = false
        var preparation: ChatMediaPreparationOverlay.Handle? = null
    }
    private data class Prepared(val access: SnsMomentAccess, val media: PreparedForward, val card: Intent? = null)

    private val main = Handler(Looper.getMainLooper())
    private val app = requireNotNull(context.appContext) { "缺少宿主上下文" }
    private val application = app.applicationContext as? Application ?: app as? Application
    private val root = File(app.cacheDir, "x-chat-moments-forward")
    private val processDirectory = File(root, PROCESS_NONCE)
    @Volatile private var session: Session? = null
    @Volatile private var active: Task? = null
    private var bridge: ChatMultiSelectBridge? = null
    @Volatile private var rolledBack = false
    private var lifecycleRegistered = false
    private var releaseAccount: (() -> Unit)? = null
    private var observedAccount = SelfAccount.wxid(app)

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, saved: Bundle?) {
            val task = active ?: return
            if (task.lease.isHandedToHost() && task.editor == null && activity.javaClass.name == SNS_EDITOR &&
                    activity.taskId == task.activity.taskId) {
                task.editor = activity
                task.trace.done()
            }
        }
        override fun onActivityDestroyed(activity: Activity) {
            val task = active ?: return
            if (task.editor === activity) {
                task.editor = null
                if (!activity.isChangingConfigurations) {
                    task.lease.hostClosed()
                    cancelTask(task)
                } else monitorHandoff(task)
            } else if (task.activity === activity && !task.lease.isHandedToHost()) cancelTask(task)
        }
        override fun onActivityResumed(activity: Activity) {
            val task = active ?: return
            if (task.lease.isHandedToHost() && activity.javaClass.name == SNS_EDITOR &&
                    activity.taskId == task.activity.taskId) {
                task.editor = activity
                task.trace.done()
            }
        }
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, out: Bundle) = Unit
    }

    fun install(): Boolean {
        if (!listOf("chat_bind", "message_menu_create", "message_menu_click").all(context::has)) {
            FeatureCapability.runtimeFailure(WeChatFeatures.FAKE_SNS_FORWARD.id, "聊天转朋友圈菜单未适配")
            return false
        }
        val talker = context.target("ai_chat_talker")
        if (talker == null) {
            FeatureCapability.runtimeFailure(WeChatFeatures.FAKE_SNS_FORWARD.id, "无法确认当前聊天会话")
            return false
        }
        val appLifecycle = application
        if (appLifecycle == null) {
            FeatureCapability.runtimeFailure(WeChatFeatures.FAKE_SNS_FORWARD.id, "无法观察原生编辑器生命周期")
            return false
        }
        context.hooks.onRollback {
            rolledBack = true
            releaseAccount?.invoke()
            releaseAccount = null
            bridge?.clear()
            cancel()
            unregisterIfIdle()
        }
        appLifecycle.registerActivityLifecycleCallbacks(lifecycle)
        lifecycleRegistered = true
        ChatMenuHost.install(context)
        context.hooks.hook(talker, io.github.libxposed.api.XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            val footer = chain.getThisObject() as? View
            val room = chain.getArgs().firstOrNull() as? String
            if (footer != null && !room.isNullOrBlank()) {
                val before = session
                if (before == null || before.footer.get() !== footer || before.talker != room) {
                    session = Session(WeakReference(footer), room)
                    active?.takeIf { !it.lease.isHandedToHost() }?.let { task -> main.post { cancelTask(task) } }
                }
            }
            result
        }, "x.chat.moments.session")
        val cards = ChatMomentsCardAdapter(context)
        ChatMenuHost.register(context, ChatMenuAction(
                id = ChatMultiSelectBridge.MENU_ID,
                title = ChatMultiSelectBridge.TITLE,
                key = WeChatFeatures.FAKE_SNS_FORWARD.configKey,
                diagId = WeChatFeatures.FAKE_SNS_FORWARD.id,
                iconNames = MenuIcons.names(MenuIcons.ICON_SHARE),
                iconKind = MenuIconKind.SHARE,
                moveBefore = "收藏",
                enabled = ::enabled,
                accepts = { info -> ChatMomentsForwardPlan.acceptsSingle(info, cards::supports) },
                run = { view, _, info ->
                    val activity = UiSupport.activityOf(view) ?: XActivity.current()
                    if (activity != null && info != null) start(activity, single = info)
                    true
                }))
        val multiHooks = context.hooks.forFeature { _, _ ->
            FeatureCapability.runtimeFailure(WeChatFeatures.FAKE_SNS_FORWARD.id, "聊天转朋友圈多选入口未适配")
        }
        context.hooks.onRollback { multiHooks.rollback() }
        try {
            val multi = ChatMultiSelectBridge(context.withHooks(multiHooks), ::enabled) { activity, selection, trace ->
                start(activity, selection = selection, trace = trace)
            }
            check(multi.install())
            multiHooks.complete()
            bridge = multi
            FeatureCapability.clearRuntime(WeChatFeatures.FAKE_SNS_FORWARD.id, "聊天转朋友圈多选入口")
        } catch (_: Throwable) {
            multiHooks.rollback()
            FeatureCapability.runtimeFailure(WeChatFeatures.FAKE_SNS_FORWARD.id, "聊天转朋友圈多选入口未适配")
        }
        releaseAccount = SelfAccount.observe(app) {
            val owner = SelfAccount.wxid(app)
            main.post {
                if (owner != observedAccount) {
                    observedAccount = owner
                    session = null
                    bridge?.clear()
                    active?.let(::cancelTask)
                }
            }
        }
        Thread({
            try { HostMediaCache.prune(app.cacheDir) }
            catch (error: Throwable) {
                XLog.w("X/ChatForward", "prune=failed cause=${XLog.errorType(error)}")
            }
        }, "x-chat-moments-prune").start()
        return true
    }

    private fun enabled(): Boolean = context.hooks.isActive && !rolledBack && enabled(context.config)

    fun onConfigChanged() {
        if (!enabled()) {
            ChatMenuHost.removeAction(ChatMultiSelectBridge.MENU_ID)
            cancel()
        }
    }

    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { cancel() }; return }
        bridge?.clear()
        active?.let(::cancelTask)
    }

    private fun start(
            activity: Activity,
            single: ChatBinding.MessageInfo? = null,
            selection: ChatMultiSelectBridge.Selection? = null,
            trace: ChatForwardTrace = ChatForwardTrace(ChatForwardTrace.Entry.SINGLE)
    ) {
        trace.at(ChatForwardTrace.Stage.SELECT)
        if (!enabled()) {
            trace.failure(ChatForwardException(ChatForwardTrace.Reason.CANCELED, "功能已关闭"))
            return
        }
        active?.let {
            trace.failure(ChatForwardException(ChatForwardTrace.Reason.BUSY, "已有转朋友圈任务"))
            if (!it.lease.isHandedToHost()) {
                cancelTask(it)
                UiSupport.toast(activity, "已取消准备，请稍后重新操作")
            } else UiSupport.toast(activity, "请先完成或关闭当前朋友圈编辑器")
            return
        }
        try {
            val captured = session ?: throw ChatForwardException(ChatForwardTrace.Reason.CONTEXT_CHANGED,
                    "无法确认会话，请重新进入聊天后操作")
            val owner = SelfAccount.wxid(app)
            if (owner.isBlank()) throw ChatForwardException(ChatForwardTrace.Reason.CONTEXT_CHANGED, "请先登录微信")
            val keys = selection?.keys ?: listOf(ChatMomentsForwardPlan.key(requireNotNull(single)))
            trace.count(keys.size)
            if (keys.any { it.talker != captured.talker }) {
                throw ChatForwardException(ChatForwardTrace.Reason.IDENTITY, "消息与当前会话不一致")
            }
            val task = Task(activity, owner, captured, File(processDirectory, UUID.randomUUID().toString()), selection, single, trace)
            checkMain(task)
            val worker = Thread({ prepare(task) }, "x-chat-moments-prepare")
            task.worker = worker
            active = task
            try {
                worker.start()
                monitor(task)
                schedulePreparation(task)
            } catch (error: Throwable) {
                trace.failure(error)
                if (worker.state == Thread.State.NEW) task.lease.finishWorker()
                cancelTask(task)
                throw error
            }
        } catch (error: Throwable) {
            trace.failure(error)
            UiSupport.toast(activity, UiSupport.rootMessage(error))
        }
    }

    private fun checkDeadline(task: Task) {
        if (task.timing.timedOut()) throw ChatForwardException(ChatForwardTrace.Reason.TIMEOUT,
                "转朋友圈准备超时，已停止等待；微信下载可能仍在继续")
    }

    private fun checkWorker(task: Task) {
        if (task.lease.isCanceled() || !enabled() || active !== task || session !== task.session ||
                task.account != SelfAccount.wxid(app) || Thread.currentThread().isInterrupted) {
            throw ChatForwardException(ChatForwardTrace.Reason.CANCELED, "转发准备已取消")
        }
        checkDeadline(task)
    }

    private fun checkMain(task: Task, selection: Boolean = true) {
        checkDeadline(task)
        if (!enabled() || task.lease.isCanceled() || session !== task.session || task.account != SelfAccount.wxid(app)) {
            throw ChatForwardException(ChatForwardTrace.Reason.CONTEXT_CHANGED, "账号或会话已改变，已取消准备")
        }
        if (task.activity.isFinishing || task.activity.isDestroyed || XActivity.current() !== task.activity) {
            throw ChatForwardException(ChatForwardTrace.Reason.UI_GONE, "原聊天页面已离开，已取消准备")
        }
        val footer = task.session.footer.get()
        if (footer == null || !footer.isAttachedToWindow || footer.rootView !== task.activity.window.decorView.rootView) {
            throw ChatForwardException(ChatForwardTrace.Reason.UI_GONE, "当前会话不可用，已取消准备")
        }
        if (selection && task.selection?.isCurrent() == false) {
            throw ChatForwardException(ChatForwardTrace.Reason.SELECTION_CHANGED, "勾选内容已改变，请重新操作")
        }
    }

    private fun prepare(task: Task) {
        val result = runCatching {
            checkWorker(task)
            task.trace.at(ChatForwardTrace.Stage.READ)
            val infos = task.selection?.read() ?: listOf(requireNotNull(task.single))
            task.trace.describe(infos.map { it.type })
            checkWorker(task)
            task.trace.at(ChatForwardTrace.Stage.COMBINE)
            val plan = ChatMomentsForwardPlan.create(infos)
            val access = SnsMomentAccess(context, app)
            val card = plan.card
            if (card != null) {
                val snapshot = ChatMomentsCardAdapter(context).snapshot(card)
                checkWorker(task)
                val intent = when (card.kind) {
                    ChatMomentsForwardPlan.Kind.LINK -> access.prepareLinkCardEditor(task.activity, snapshot)
                    ChatMomentsForwardPlan.Kind.MUSIC -> access.prepareMusicCardEditor(task.activity, snapshot)
                    ChatMomentsForwardPlan.Kind.FINDER -> access.prepareFinderCardEditor(task.activity, snapshot)
                    else -> null
                } ?: error("这类原生卡片尚未适配，不会转成摘要")
                checkWorker(task)
                Prepared(access, PreparedForward(""), intent)
            } else {
                if (plan.images.isNotEmpty() || plan.video != null) {
                    task.cache = try {
                        HostMediaCache.acquire(task.directory)
                    } catch (error: Throwable) {
                        throw ChatForwardException(ChatForwardTrace.Reason.IO_FAILED, "无法创建转朋友圈媒体缓存", error)
                    }
                }
                val media = ChatMediaAccess(context, task.directory, task.trace)
                val progress: (String) -> Unit = { stage -> reportPreparation(task, stage) }
                val images = plan.images.map { item ->
                    checkWorker(task)
                    task.trace.at(ChatForwardTrace.Stage.IMAGE)
                    if (item.live) {
                        val live = media.livePhoto(item.message, progress) { checkWorker(task) }
                        val image = materialize(task, live.image, "live-image-${item.message.msgId}.jpg")
                        val video = materialize(task, live.video, "live-video-${item.message.msgId}.mp4")
                        PreparedImage(
                                imagePath = image.absolutePath,
                                liveVideoPath = video.absolutePath,
                                durationMs = live.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                                width = live.videoWidth,
                                height = live.videoHeight,
                                sizeBytes = video.length(),
                                coverTimeMs = live.spec.stillImageTimeMs
                        )
                    } else {
                        PreparedImage(materialize(task, media.image(item.message, progress) { checkWorker(task) },
                                "image-${item.message.msgId}.jpg").absolutePath)
                    }
                }
                val video = plan.video?.let { item ->
                    task.trace.at(ChatForwardTrace.Stage.VIDEO)
                    materialize(task, media.video(item.message, progress) { checkWorker(task) }, "video-${item.message.msgId}.mp4")
                }
                val thumb = if (video != null) {
                    task.trace.at(ChatForwardTrace.Stage.COVER)
                    reportPreparation(task, "正在准备视频封面")
                    val info = requireNotNull(plan.video).message
                    val cover = try {
                        media.videoThumb(video, info.msgId) { checkWorker(task) }
                    } catch (error: ChatForwardException) {
                        throw error
                    } catch (error: Throwable) {
                        throw ChatForwardException(ChatForwardTrace.Reason.MEDIA, "无法生成完整视频封面，未打开编辑器", error)
                    } ?: throw ChatForwardException(ChatForwardTrace.Reason.MEDIA, "无法生成完整视频封面，未打开编辑器")
                    materialize(task, cover, "cover-${info.msgId}.jpg").absolutePath
                } else ""
                checkWorker(task)
                task.cache?.retain(RETAIN_MS)
                checkWorker(task)
                Prepared(access, PreparedForward(plan.text, images, video?.absolutePath.orEmpty(), thumb))
            }
        }
        task.timing.prepared()
        task.lease.finishWorker()
        main.post { complete(task, result) }
    }

    private fun materialize(task: Task, source: File, name: String): File {
        task.trace.at(ChatForwardTrace.Stage.COPY)
        try {
            checkWorker(task)
            if (!source.isFile || !source.canRead() || source.length() <= 0L) {
                throw ChatForwardException(ChatForwardTrace.Reason.MEDIA, "媒体文件未准备完整")
            }
            if (source.canonicalPath.startsWith(task.directory.canonicalPath + File.separator)) return source
            val length = source.length()
            val modified = source.lastModified()
            val target = File(task.directory, name)
            val part = File(task.directory, "$name.part")
            source.inputStream().buffered().use { input ->
                part.outputStream().buffered().use { output ->
                    val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        checkWorker(task)
                        val read = input.read(bytes)
                        if (read < 0) break
                        output.write(bytes, 0, read)
                    }
                }
            }
            checkWorker(task)
            if (part.length() != length || source.length() != length || source.lastModified() != modified) {
                throw ChatForwardException(ChatForwardTrace.Reason.IO_CHANGED, "媒体内容在准备时发生变化，未打开编辑器")
            }
            if (!part.renameTo(target)) throw ChatForwardException(ChatForwardTrace.Reason.IO_FAILED, "无法保存完整临时媒体")
            return target
        } catch (error: java.io.IOException) {
            throw ChatForwardException(ChatForwardTrace.Reason.IO_FAILED, "无法复制完整临时媒体", error)
        }
    }

    private fun complete(task: Task, result: Result<Prepared>) {
        if (active !== task || task.lease.isCanceled()) { cancelTask(task); return }
        try {
            val prepared = result.getOrThrow()
            checkMain(task)
            task.trace.at(ChatForwardTrace.Stage.HANDOFF)
            task.selection?.exit()
            checkMain(task, selection = false)
            closePreparation(task)
            task.timing.finish()
            if (!task.lease.beginHandoff()) throw ChatForwardException(ChatForwardTrace.Reason.CANCELED, "转发准备已取消")
            try {
                if (prepared.card != null) task.activity.startActivity(prepared.card)
                else prepared.access.startEditor(task.activity, prepared.media, prepared.media.text,
                        withMedia = prepared.media.images.isNotEmpty() || prepared.media.video.isNotEmpty())
                task.retainMedia = prepared.media.images.isNotEmpty() || prepared.media.video.isNotEmpty()
                task.trace.event(ChatForwardTrace.Reason.OK)
                monitorHandoff(task)
            } catch (error: Throwable) {
                task.lease.handoffFailed()
                throw ChatForwardException(ChatForwardTrace.Reason.EDITOR_START, "无法打开朋友圈编辑器", error)
            }
        } catch (error: Throwable) {
            task.trace.failure(error)
            val notify = !task.lease.isCanceled() && enabled() && error !is InterruptedException
            cancelTask(task)
            if (notify) UiSupport.toast(task.activity, (error as? ChatMediaException)?.message ?: UiSupport.rootMessage(error))
        }
    }

    private fun monitor(task: Task) {
        main.postDelayed({
            if (active !== task || task.lease.isHandedToHost() || task.lease.isCanceled()) return@postDelayed
            val failure = runCatching { checkMain(task) }.exceptionOrNull()
            if (failure != null) {
                task.trace.failure(failure)
                cancelTask(task)
                if (enabled() && XActivity.current() === task.activity) {
                    UiSupport.toast(task.activity, UiSupport.rootMessage(failure))
                }
            } else monitor(task)
        }, 250L)
    }

    private fun schedulePreparation(task: Task) {
        main.postDelayed({
            if (active !== task || task.lease.isCanceled() || task.lease.isHandedToHost()) return@postDelayed
            if (!task.timing.shouldShow()) return@postDelayed
            try {
                checkMain(task)
                task.preparation = ChatMediaPreparationOverlay.show(task.activity) { cancelTask(task) }
                task.preparation?.update(task.stage)
            } catch (error: Throwable) {
                task.trace.failure(error, ChatForwardTrace.Reason.WAIT_UNAVAILABLE)
                cancelTask(task)
                if (enabled() && XActivity.current() === task.activity) {
                    UiSupport.toast(task.activity, "无法显示可取消的等待提示，已停止准备")
                }
            }
        }, ChatPreparationPolicy.WAIT_DELAY_MS)
    }

    private fun monitorHandoff(task: Task) {
        main.postDelayed({
            if (active !== task || !task.lease.isHandedToHost() || task.editor != null) return@postDelayed
            task.trace.failure(ChatForwardException(ChatForwardTrace.Reason.EDITOR_TIMEOUT, "未观察到朋友圈编辑器启动"))
            task.lease.hostClosed()
            cancelTask(task)
            if (enabled() && XActivity.current() === task.activity) {
                UiSupport.toast(task.activity, "未观察到朋友圈编辑器启动，请重新操作")
            }
        }, HANDOFF_TIMEOUT_MS)
    }

    private fun reportPreparation(task: Task, stage: String) {
        task.stage = stage
        main.post {
            if (active === task && !task.lease.isCanceled() && enabled() && session === task.session &&
                    task.account == SelfAccount.wxid(app)) task.preparation?.update(stage)
        }
    }

    private fun closePreparation(task: Task) {
        val handle = task.preparation
        task.preparation = null
        handle?.close()
    }

    private fun cancelTask(task: Task) {
        task.timing.finish()
        task.trace.failure(ChatForwardException(ChatForwardTrace.Reason.CANCELED, "转朋友圈任务已结束"))
        closePreparation(task)
        task.lease.cancel()
        task.worker?.interrupt()
        if (!task.lease.claimCleanup()) return
        Thread({
            try {
                task.cache?.release(if (task.retainMedia) RETAIN_MS else 0L)
                HostMediaCache.prune(app.cacheDir)
            } catch (error: Throwable) {
                XLog.w("X/ChatForward", "cleanup=failed cause=${XLog.errorType(error)}")
            } finally {
                main.post {
                    if (active === task) active = null
                    unregisterIfIdle()
                }
            }
        }, "x-chat-moments-cleanup").start()
    }

    private fun unregisterIfIdle() {
        if (rolledBack && active == null && lifecycleRegistered) {
            application?.unregisterActivityLifecycleCallbacks(lifecycle)
            lifecycleRegistered = false
        }
    }

    companion object {
        internal fun enabled(config: com.x.config.ConfigSource): Boolean =
                FeatureSwitch.on(config, WeChatFeatures.FAKE_SNS_FORWARD.configKey, false) &&
                        config.getBoolean(XSettings.KEY_CHAT_MOMENTS_FORWARD,
                                XSettings.DEFAULT_CHAT_MOMENTS_FORWARD)

        private const val SNS_EDITOR = "com.tencent.mm.plugin.sns.ui.SnsUploadUI"
        private val PROCESS_NONCE = "p_" + UUID.randomUUID().toString()
        private const val RETAIN_MS = 24L * 60L * 60L * 1000L
        private const val HANDOFF_TIMEOUT_MS = 30_000L
    }
}

/** 将宿主解析出的聊天卡片负载适配到既有原生朋友圈编辑器。 */
internal class ChatMomentsCardAdapter(private val context: FeatureContext) {
    private val musicSerializer = context.target("sns_music_share_xml")
    private val finderSerializer = context.target("sns_finder_feed_xml")
    private val appmsgSerializer = context.target("sns_appmsg_xml_serialize")

    fun supports(item: ChatMomentsForwardPlan.Item): Boolean {
        val body = MessageXml.bodyOf(item.message.content, item.message.isSend)
        return when (item.kind) {
            ChatMomentsForwardPlan.Kind.LINK -> http(MessageXml.xmlTag(MessageXml.xmlSection(body, "appmsg"), "url").trim())
            ChatMomentsForwardPlan.Kind.MUSIC -> musicSerializer != null && appmsgSerializer != null &&
                    MessageXml.xmlSection(body, "musicShareItem").isNotBlank()
            ChatMomentsForwardPlan.Kind.FINDER -> finderSerializer != null && appmsgSerializer != null &&
                    MessageXml.xmlSection(body, "finderFeed").isNotBlank()
            else -> false
        }
    }

    fun snapshot(item: ChatMomentsForwardPlan.Item): SnsSnapshot {
        check(supports(item)) { "这类原生卡片尚未适配，不会转成摘要" }
        val body = MessageXml.bodyOf(item.message.content, item.message.isSend)
        val xml = MessageXml.xmlSection(body, "appmsg")
        require(xml.isNotEmpty()) { "原生卡片内容不完整" }
        val url = MessageXml.xmlTag(xml, "url").trim()
        val musicData = MessageXml.xmlTag(xml, "dataurl").trim()
        val kind = item.kind
        if (kind == ChatMomentsForwardPlan.Kind.LINK || kind == ChatMomentsForwardPlan.Kind.MUSIC) {
            require(http(url)) { "原生卡片链接无效，不会转成摘要" }
        }
        val native = if (kind == ChatMomentsForwardPlan.Kind.LINK) null else nativeContent(body, kind)
        val type = when (kind) {
            ChatMomentsForwardPlan.Kind.LINK -> SnsSnapshot.LINK_CARD
            ChatMomentsForwardPlan.Kind.MUSIC -> 4
            ChatMomentsForwardPlan.Kind.FINDER -> SnsSnapshot.FINDER_VIDEO
            else -> error("不支持的原生卡片")
        }
        return SnsSnapshot(item.message.msgId.toString(), "", type, emptyList(),
                link = url, contentUrl = url, title = MessageXml.xmlTag(xml, "title"),
                coverUrl = MessageXml.xmlTag(xml, "thumburl").trim().takeIf(::http).orEmpty(),
                desc = MessageXml.xmlTag(xml, "des"), nativeContentObj = native, musicDataUrl = musicData,
                appId = MessageXml.xmlAttr(xml.substringBefore('>'), "appid"),
                appName = MessageXml.xmlTag(MessageXml.xmlSection(body, "appinfo"), "appname"))
    }

    private fun nativeContent(xml: String, kind: ChatMomentsForwardPlan.Kind): Any {
        val serializer = when (kind) {
            ChatMomentsForwardPlan.Kind.MUSIC -> musicSerializer
            ChatMomentsForwardPlan.Kind.FINDER -> finderSerializer
            else -> null
        } ?: error("原生卡片序列化入口未适配")
        val shareType = serializer.parameterTypes.singleOrNull() ?: error("原生卡片负载类型不明确")
        val messageType = appmsgSerializer?.parameterTypes?.firstOrNull()
                ?: error("聊天卡片解析入口未适配")
        val parsed = QuoteReplay.parse(messageType, xml) ?: error("聊天原生卡片解析失败")
        val payload = payload(parsed, shareType) ?: error("无法取得完整原生卡片负载，不会转成摘要")
        val timelineType = Class.forName("com.tencent.mm.protocal.protobuf.TimeLineObject", false, context.loader)
        val contentType = Reflect.field(timelineType, "ContentObj")?.type ?: error("朋友圈原生卡片容器未适配")
        val content = contentType.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val field = if (kind == ChatMomentsForwardPlan.Kind.FINDER) {
            Reflect.field(contentType, "o")?.takeIf { it.type == shareType }
        } else fields(contentType).filter { it.type == shareType }.singleOrNull()
        check(field != null && Reflect.write(content, field, payload)) { "原生卡片负载无法保真交接" }
        return content
    }

    companion object {
        internal fun payload(source: Any, type: Class<*>): Any? {
            val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
            val matches = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
            var level = listOf(source)
            repeat(5) {
                val next = ArrayList<Any>()
                for (value in level) {
                    if (!seen.add(value)) continue
                    if (seen.size > 256) return null
                    if (type.isInstance(value)) { matches.add(value); continue }
                    when (value) {
                        is Map<*, *> -> next.addAll(value.values.filterNotNull())
                        is Collection<*> -> next.addAll(value.filterNotNull())
                        is Array<*> -> next.addAll(value.filterNotNull())
                        is String, is Number, is Boolean, is Class<*> -> Unit
                        else -> {
                            if (value.javaClass.name.startsWith("java.") || value.javaClass.name.startsWith("android.")) continue
                            val convert = value.javaClass.declaredMethods.filter { method ->
                                Modifier.isStatic(method.modifiers) && method.returnType == type &&
                                        method.parameterTypes.contentEquals(arrayOf(value.javaClass))
                            }.singleOrNull()
                            if (convert != null) try {
                                convert.isAccessible = true
                                convert.invoke(null, value)?.takeIf(type::isInstance)?.let(matches::add)
                            } catch (_: Throwable) { }
                            fields(value.javaClass).mapNotNull { Reflect.read(value, it) }.forEach(next::add)
                        }
                    }
                }
                level = next
            }
            return matches.singleOrNull()
        }

        private fun fields(type: Class<*>): List<Field> = generateSequence(type) { it.superclass }
                .takeWhile { it != Any::class.java }.flatMap { it.declaredFields.asSequence() }
                .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
                .onEach { it.isAccessible = true }.toList()

        private fun http(value: String): Boolean = runCatching {
            val uri = URI(value)
            uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
        }.getOrDefault(false)
    }
}
