package com.x.feature.wechat

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.x.adapt.wechat.WeChatSymbols
import com.x.config.XSettings
import com.x.core.Reflect
import com.x.feature.FeatureContext
import com.x.host.SelfAccount
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.UUID

/** 已安装功能绑定转换运行时上下文，供模块助手直接调用宿主接口。 */
internal object ConvertRuntime {
    @Volatile private var emojiContext: FeatureContext? = null
    @Volatile private var voiceContext: FeatureContext? = null

    fun attachEmoji(context: FeatureContext) {
        emojiContext = context
        context.hooks.onRollback { if (emojiContext === context) emojiContext = null }
    }

    fun attachVoice(context: FeatureContext) {
        voiceContext = context
        context.hooks.onRollback { if (voiceContext === context) voiceContext = null }
    }

    fun emojiContext(): FeatureContext? = emojiContext?.takeIf { it.hooks.isActive }
            ?: voiceContext?.takeIf { it.hooks.isActive }

    fun voiceContext(): FeatureContext? = voiceContext?.takeIf { it.hooks.isActive }
            ?: emojiContext?.takeIf { it.hooks.isActive }

    fun emojiEnabled(context: FeatureContext): Boolean = context.hooks.isActive &&
            FeatureSwitch.on(context.config, WeChatFeatures.EMOJI_SAVE.configKey, false) &&
            context.config.getBoolean(XSettings.KEY_IMAGE_TO_EMOJI, XSettings.DEFAULT_IMAGE_TO_EMOJI)

    fun voiceEnabled(context: FeatureContext): Boolean = context.hooks.isActive &&
            FeatureSwitch.on(context.config, WeChatFeatures.VOICE_FORWARD.configKey, false) &&
            context.config.getBoolean(XSettings.KEY_AUDIO_TO_VOICE, XSettings.DEFAULT_AUDIO_TO_VOICE)
}

internal fun copyConvertSource(
        resolver: ContentResolver,
        uri: Uri,
        target: File,
        maxBytes: Long,
        limitMessage: String,
        check: () -> Unit
) {
    val input = resolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件，请重新选择")
    input.use { source ->
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                check()
                val count = source.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) throw IllegalArgumentException(limitMessage)
                output.write(buffer, 0, count)
            }
        }
    }
    if (target.length() <= 0L) throw IllegalArgumentException("所选文件为空")
}

/** 把静态图片或 GIF 直接发为 type=47 表情；失败明确报错，不退回普通图片气泡。 */
internal object EmojiType47Sender {
    private data class Chain(
            val serviceEntry: Method,
            val processPath: Method,
            val mgrSingleton: Method,
            val infoStorageGet: Method,
            val lookupByMd5: Method,
            val sendType47: Method
    )

    fun send(context: FeatureContext, talker: String, uri: Uri, verifyActive: () -> Unit) {
        check(ConvertRuntime.emojiEnabled(context)) { "图片转表情已关闭，请先在详情页开启" }
        require(talker.isNotBlank()) { "目标会话不可用" }
        val app = requireNotNull(context.appContext).applicationContext
        val owner = SelfAccount.wxid(app)
        check(owner.isNotBlank()) { "当前账号不可用，请稍后重试" }
        val chain = chain(context)
        val directory = File(app.cacheDir, "x-emoji-convert/${UUID.randomUUID()}")
        check(directory.mkdirs() || directory.isDirectory) { "无法创建临时目录" }
        try {
            val stickerFile = prepareOutgoingImage(app, uri, directory, verifyActive).first
            val service = if (Modifier.isStatic(chain.serviceEntry.modifiers)) null
                    else findServiceInstance(chain.serviceEntry.declaringClass, context.loader)
            check(service != null || Modifier.isStatic(chain.serviceEntry.modifiers)) { "表情服务未就绪，请稍后重试" }
            val emojiMgr = invoke(chain.serviceEntry, service)
            check(emojiMgr != null && chain.processPath.declaringClass.isInstance(emojiMgr) &&
                    chain.sendType47.declaringClass.isInstance(emojiMgr)) { "表情管理器实例不可用" }
            val md5 = invoke(chain.processPath, emojiMgr, app, stickerFile.absolutePath) as? String
            check(!md5.isNullOrBlank()) { "图片写入表情库失败，未发送任何消息" }
            VoiceHostSend.onHost {
                verifyActive()
                check(ConvertRuntime.emojiEnabled(context)) { "图片转表情已关闭" }
                check(owner == SelfAccount.wxid(app)) { "登录账号已变化，已取消发送" }
                val storageMgr = invoke(chain.mgrSingleton, null)
                check(storageMgr != null && chain.infoStorageGet.declaringClass.isInstance(storageMgr)) {
                    "表情存储服务未就绪"
                }
                val infoStorage = invoke(chain.infoStorageGet, storageMgr)
                check(infoStorage != null && chain.lookupByMd5.declaringClass.isInstance(infoStorage)) {
                    "表情存储实例不可用"
                }
                val emojiInfo = invoke(chain.lookupByMd5, infoStorage, md5)
                check(emojiInfo != null && chain.sendType47.parameterTypes[1].isInstance(emojiInfo)) {
                    "表情信息查询失败，未发送任何消息"
                }
                invoke(chain.sendType47, emojiMgr, talker, emojiInfo, null, null, 0)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    /** 生成实际用于发送的图片产物：静态图重编码缩放为 PNG，GIF 返回原文件副本。 */
    fun prepareOutgoingImage(
            context: android.content.Context,
            uri: Uri,
            directory: File,
            check: () -> Unit
    ): Pair<File, Boolean> {
        check(directory.mkdirs() || directory.isDirectory) { "无法创建临时目录" }
        val copied = File(directory, "source.img")
        copyConvertSource(context.contentResolver, uri, copied, ConvertPolicy.MAX_IMAGE_SOURCE_BYTES,
                "图片超过 20MB，请换一张更小的图片", check)
        val head = ByteArray(16)
        val read = copied.inputStream().use { it.read(head) }
        val kind = ConvertPolicy.imageKind(if (read >= 0) head.copyOf(read) else ByteArray(0))
        check(kind != ConvertPolicy.StickerKind.UNKNOWN) { "仅支持 JPG、PNG、WebP 或 GIF 图片" }
        check()
        return if (kind == ConvertPolicy.StickerKind.GIF) Pair(copied, true)
        else Pair(toStaticPng(copied, File(directory, "emoji.png")), false)
    }

    private fun chain(context: FeatureContext): Chain {
        fun method(id: String): Method = requireNotNull(context.target(id)) { "表情接口锚点缺失：$id" }
                .also { it.isAccessible = true }
        val serviceEntry = method("emoji_mgr_from_service")
        val processPath = method("emoji_process_path")
        val mgrSingleton = method("emoji_storage_mgr_singleton")
        val infoStorageGet = method("emoji_info_storage_get")
        val lookupByMd5 = method("emoji_lookup_by_md5")
        val sendType47 = method("emoji_type47_send")
        check(serviceEntry.parameterTypes.isEmpty() && serviceEntry.returnType != Void.TYPE) { "表情服务入口签名不匹配" }
        check(!Modifier.isStatic(processPath.modifiers) && processPath.parameterTypes.size == 2 &&
                processPath.parameterTypes[0].isAssignableFrom(android.content.Context::class.java) &&
                processPath.parameterTypes[1] == String::class.java && processPath.returnType == String::class.java) {
            "表情入库接口签名不匹配"
        }
        check(Modifier.isStatic(mgrSingleton.modifiers) && mgrSingleton.parameterTypes.isEmpty()) {
            "表情存储单例接口签名不匹配"
        }
        check(!Modifier.isStatic(infoStorageGet.modifiers) && infoStorageGet.parameterTypes.isEmpty()) {
            "表情库存储接口签名不匹配"
        }
        check(!Modifier.isStatic(lookupByMd5.modifiers) &&
                lookupByMd5.parameterTypes.contentEquals(arrayOf(String::class.java))) { "表情查询接口签名不匹配" }
        check(!Modifier.isStatic(sendType47.modifiers) && sendType47.parameterTypes.size == 5 &&
                sendType47.parameterTypes[0] == String::class.java &&
                sendType47.parameterTypes[4] == Int::class.javaPrimitiveType) { "表情发送接口签名不匹配" }
        return Chain(serviceEntry, processPath, mgrSingleton, infoStorageGet, lookupByMd5, sendType47)
    }

    private fun findServiceInstance(type: Class<*>, loader: ClassLoader): Any? {
        val locator = Reflect.classOf(WeChatSymbols.SERVICE_LOCATOR, loader)
        val getter = locator?.let { Reflect.methodUp(it, "v", Class::class.java) }
                ?.takeIf { Modifier.isStatic(it.modifiers) }
        val visited = HashSet<Class<*>>()
        fun search(current: Class<*>?): Any? {
            if (current == null || current == Any::class.java || !visited.add(current)) return null
            val value = runCatching { getter?.invoke(null, current) }.getOrNull()
                    ?: runCatching { WeChatSymbols.pluginService(loader, current) }.getOrNull()
            if (type.isInstance(value)) return value
            for (contract in current.interfaces) search(contract)?.let { return it }
            return search(current.superclass)
        }
        return search(type)
    }

    private fun invoke(method: Method, receiver: Any?, vararg args: Any?): Any? = try {
        method.invoke(receiver, *args)
    } catch (failure: InvocationTargetException) {
        val cause = failure.targetException ?: failure
        throw IllegalStateException("表情接口执行失败：${cause.message ?: cause.javaClass.simpleName}", cause)
    } catch (failure: IllegalAccessException) {
        throw IllegalStateException("无法访问表情接口", failure)
    }

    /** 静态图重编码为保透明的 PNG，最长边缩到上限内。 */
    private fun toStaticPng(source: File, target: File): File {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        require(width > 0 && height > 0) { "图片解码失败，文件可能已损坏" }
        require(width.toLong() * height.toLong() <= 100_000_000L) { "图片分辨率过大，暂不支持转换" }
        var sample = 1
        while (maxOf(width, height) / sample > 4096) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(source.absolutePath, options)
                ?: throw IllegalStateException("图片解码失败，文件可能已损坏")
        val (w, h) = ConvertPolicy.fitWithin(decoded.width, decoded.height, ConvertPolicy.MAX_STICKER_SIDE)
        val scaled = if (w == decoded.width && h == decoded.height) decoded
                else Bitmap.createScaledBitmap(decoded, w, h, true)
        try {
            target.outputStream().use { output ->
                check(scaled.compress(Bitmap.CompressFormat.PNG, 100, output)) { "图片编码 PNG 失败" }
            }
        } finally {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
        return target
    }
}
