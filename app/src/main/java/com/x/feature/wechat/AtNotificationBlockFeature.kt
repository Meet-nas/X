package com.x.feature.wechat

import com.x.config.XConfig
import com.x.config.XSettings
import com.x.core.XLog
import com.x.diagnostics.FeatureCapability
import com.x.diagnostics.XDiagnostics
import com.x.feature.Feature
import com.x.feature.FeatureContext
import com.x.feature.FeatureRegistry
import com.x.feature.FeatureSpec
import com.x.host.SelfAccount
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "X/BlockAtNotify"
private const val DND_CACHE_TTL_MS = 15_000L

/** 屏蔽群@通知：只拦截系统通知派发，不改会话未读、列表角标与消息本体。 */
class AtNotificationBlockFeature : Feature {

    override val spec: FeatureSpec = FeatureRegistry.find("block_at_notification")!!

    private val pending = AtNotificationPendingStore()
    private val msgSourceFields = ConcurrentHashMap<Class<*>, List<Field>>()
    private val dndCache = ConcurrentHashMap<String, Pair<Long, Boolean>>()

    @Volatile private var contactByUsername: Method? = null
    @Volatile private var contactDndCheck: Method? = null
    @Volatile private var contactStorage: Any? = null
    @Volatile private var selfWxidCache: String = ""

    override fun install(context: FeatureContext) {
        val dealNotify = context.target("notification_deal_notify")
        val lightPush = context.target("notification_light_push")
        if (dealNotify == null && lightPush == null) {
            context.markPureRegistration()
            FeatureCapability.runtimeFailure(spec.id, "通知派发入口未命中", required = false)
            return
        }
        contactByUsername = context.target("contact_by_username")?.apply { isAccessible = true }
        contactDndCheck = context.target("contact_dnd_check")?.apply { isAccessible = true }
        val mentions = context.target("ai_message_mentions")?.apply { isAccessible = true }

        val config = context.config
        val diagnostics = context.diagnostics
        val id = spec.id

        MessageInsertObserver.subscribe(context, id) { info ->
            try {
                if (!info.isRoom || info.isSend == 1) return@subscribe
                if (!masterOn(config)) return@subscribe
                val talker = info.talker ?: return@subscribe
                val content = info.content.orEmpty()
                val selfWxid = selfWxid(context)
                val xml = msgSourceOf(info.raw)
                val flags = AtMentionClassifier.fromAtUsers(
                        AtMentionClassifier.parseAtUsersFromXml(xml), content, selfWxid
                )
                val atMeByApi = if (!flags.atMe && selfWxid.isNotEmpty() && mentions != null &&
                        mentions.declaringClass.isInstance(info.raw)) {
                    runCatching { mentions.invoke(info.raw, selfWxid) as? Boolean == true }.getOrDefault(false)
                } else false
                val merged = AtMentionFlags(flags.atAll, flags.atMe || atMeByApi)
                if (!merged.atAll && !merged.atMe) return@subscribe
                val blockAtMuteMe = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_MUTE_ME_NOTIFY, XSettings.DEFAULT_BLOCK_AT_MUTE_ME_NOTIFY)
                val isMuted = if (merged.atMe && blockAtMuteMe) isMutedGroup(context, talker) else false
                pending.record(talker, content, merged, isMuted)
            } catch (error: Throwable) {
                XLog.w(TAG, "群@消息记录失败：${XLog.errorType(error)}")
            }
        }

        var installedAny = false
        if (dealNotify != null && dealNotify.parameterTypes.size == 6 &&
                dealNotify.parameterTypes[1] == String::class.java) {
            val handle = context.hooks.hook(dealNotify, XposedInterface.Hooker { chain ->
                if (!masterOn(config)) return@Hooker chain.proceed()
                val blockAtAll = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_ALL_NOTIFY, XSettings.DEFAULT_BLOCK_AT_ALL_NOTIFY)
                val blockAtMuteMe = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_MUTE_ME_NOTIFY, XSettings.DEFAULT_BLOCK_AT_MUTE_ME_NOTIFY)
                val blockAtMe = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_ME_NOTIFY, XSettings.DEFAULT_BLOCK_AT_ME_NOTIFY)
                if (!AtNotificationPolicy.hasAnyRuleEnabled(blockAtAll, blockAtMuteMe, blockAtMe)) {
                    return@Hooker chain.proceed()
                }
                val args = chain.getArgs()
                val talker = args.getOrNull(1) as? String ?: return@Hooker chain.proceed()
                val rawContent = (args.getOrNull(2) as? String).orEmpty()
                if (!ChatBinding.isRoomTalker(talker)) return@Hooker chain.proceed()
                val entry = pending.peek(talker, rawContent)
                if (entry == null) return@Hooker chain.proceed()
                val isMuted = if (entry.mention.atMe && blockAtMuteMe) {
                    isMutedGroup(context, talker)
                } else entry.isMuted
                val block = AtNotificationPolicy.shouldBlock(
                        masterEnabled = true,
                        isGroup = true,
                        mention = entry.mention,
                        isMuted = isMuted,
                        blockAtAll = blockAtAll,
                        blockAtMuteMe = blockAtMuteMe,
                        blockAtMe = blockAtMe
                )
                if (block) {
                    XDiagnostics.hit(diagnostics, id)
                    XLog.d(TAG, "已拦截群@通知 dealNotify")
                    null
                } else chain.proceed()
            }, "x.block_at.deal_notify")
            if (handle != null) installedAny = true
        }

        if (lightPush != null && lightPush.parameterTypes.size == 7 &&
                lightPush.parameterTypes[1] == String::class.java &&
                Map::class.java.isAssignableFrom(lightPush.parameterTypes[5])) {
            val handle = context.hooks.hook(lightPush, XposedInterface.Hooker { chain ->
                if (!masterOn(config)) return@Hooker chain.proceed()
                val blockAtAll = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_ALL_NOTIFY, XSettings.DEFAULT_BLOCK_AT_ALL_NOTIFY)
                val blockAtMuteMe = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_MUTE_ME_NOTIFY, XSettings.DEFAULT_BLOCK_AT_MUTE_ME_NOTIFY)
                val blockAtMe = config.getBoolean(
                        XSettings.KEY_BLOCK_AT_ME_NOTIFY, XSettings.DEFAULT_BLOCK_AT_ME_NOTIFY)
                if (!AtNotificationPolicy.hasAnyRuleEnabled(blockAtAll, blockAtMuteMe, blockAtMe)) {
                    return@Hooker chain.proceed()
                }
                val args = chain.getArgs()
                val talker = args.getOrNull(1) as? String ?: return@Hooker chain.proceed()
                if (!ChatBinding.isRoomTalker(talker)) return@Hooker chain.proceed()
                val msgSource = args.getOrNull(5) as? Map<*, *>
                val flags = AtMentionClassifier.fromMsgSourceMap(msgSource, args.getOrNull(3) as? String, selfWxid(context))
                if (!flags.atAll && !flags.atMe) return@Hooker chain.proceed()
                val isMuted = if (flags.atMe && blockAtMuteMe) isMutedGroup(context, talker) else false
                val block = AtNotificationPolicy.shouldBlock(
                        masterEnabled = true,
                        isGroup = true,
                        mention = flags,
                        isMuted = isMuted,
                        blockAtAll = blockAtAll,
                        blockAtMuteMe = blockAtMuteMe,
                        blockAtMe = blockAtMe
                )
                if (block) {
                    XDiagnostics.hit(diagnostics, id)
                    XLog.d(TAG, "已拦截群@通知 LightPush")
                    null
                } else chain.proceed()
            }, "x.block_at.light_push")
            if (handle != null) installedAny = true
        }

        context.hooks.onRollback { pending.clear(); dndCache.clear() }
        if (installedAny) FeatureCapability.clearRuntime(spec.id, "群@通知拦截")
        else {
            context.markDeferredInstallation("群@通知入口钩子安装中")
            FeatureCapability.runtimeFailure(spec.id, "通知拦截钩子安装失败", required = false)
        }
    }

    private fun masterOn(config: com.x.config.ConfigSource): Boolean =
            FeatureSwitch.on(config, XConfig.KEY_BLOCK_AT_NOTIFICATION, XConfig.DEFAULT_BLOCK_AT_NOTIFICATION)

    private fun selfWxid(context: FeatureContext): String {
        selfWxidCache.takeIf { it.isNotBlank() }?.let { return it }
        val value = SelfAccount.wxid(context.appContext)
        if (value.isNotBlank()) selfWxidCache = value
        return value
    }

    private fun msgSourceOf(raw: Any): String? {
        val fields = msgSourceFields.getOrPut(raw.javaClass) {
            val result = ArrayList<Field>()
            var type: Class<*>? = raw.javaClass
            while (type != null && type != Any::class.java) {
                for (field in type.declaredFields) {
                    if (Modifier.isStatic(field.modifiers) || field.type != String::class.java) continue
                    if (field.name == "field_content") continue
                    runCatching { field.isAccessible = true }.getOrNull()
                            ?.let { result.add(field) }
                }
                type = type.superclass
            }
            result
        }
        for (field in fields) {
            val value = runCatching { field.get(raw) as? String }.getOrNull() ?: continue
            if (value.contains("<msgsource") || value.contains("<atuserlist")) return value
        }
        return null
    }

    private fun isMutedGroup(context: FeatureContext, talker: String): Boolean {
        val now = System.currentTimeMillis()
        dndCache[talker]?.let { (at, value) ->
            if (now - at < DND_CACHE_TTL_MS) return value
        }
        val query = contactByUsername ?: return false
        val check = contactDndCheck ?: return false
        val storage = contactStorage ?: ServiceStorageLocator.locate(context, query.declaringClass)
                ?.also { contactStorage = it } ?: return false
        val contact = runCatching { query.invoke(storage, talker, false) }.getOrNull() ?: return false
        if (!check.parameterTypes[0].isInstance(contact)) return false
        val muted = runCatching { check.invoke(null, contact) as? Boolean == true }.getOrDefault(false)
        if (dndCache.size > 512) dndCache.clear()
        dndCache[talker] = now to muted
        return muted
    }
}
