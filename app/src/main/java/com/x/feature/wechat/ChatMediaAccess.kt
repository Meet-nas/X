package com.x.feature.wechat

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Looper
import android.os.SystemClock
import com.x.adapt.wechat.WeChatSymbols
import com.x.core.Reflect
import com.x.core.XLog
import com.x.feature.FeatureContext
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 普通聊天完整媒体的本地优先访问与按需准备。 */
internal class ChatMediaAccess(
        private val context: FeatureContext,
        private val directory: File,
        private val trace: ChatForwardTrace? = null
) {
    private val loader = context.loader
    private val imageStorage by lazy { context.target("chat_image_storage") }
    private val receivers = HashMap<Class<*>, Any>()
    private var imageOwner: Class<*>? = null
    private val files = ChatMediaFiles(directory) { context.target("chat_media_input") }
    private val imageDecoder = ChatImageDecoder(directory, ::readableImage) { source, output ->
        val method = target("chat_image_convert", "宿主普通图片完整转换尚未适配")
        ChatHostImageDecoder.convert(method, receiver(method), source, output)
    }

    fun image(info: ChatBinding.MessageInfo, progress: (String) -> Unit, check: () -> Unit): File = diagnosed("image", info.type) {
        check()
        if (!ChatMediaPolicy.plainImageType(info.type)) fail(ChatMediaFailure.TYPE,
                "图片扩展类型尚未确认，不会降为静态图片", ChatForwardTrace.Detail.IMAGE_EXTENDED_TYPE)
        validateIdentity(info)
        val body = ChatBinding.stripSenderPrefix(info.content)
        if (ChatMediaPolicy.livePhotoSpec(body, null) != null) {
            fail(ChatMediaFailure.TYPE, "聊天实况照片不能按静态图片转发", ChatForwardTrace.Detail.IMAGE_LIVE_NUMBER)
        }
        val source = awaitCompleteImage(info, "source-image-${info.msgId}", progress,
                "正在准备完整图片，可取消等待", IMAGE_WAIT_MS, check)
        var converted: File? = null
        try {
            val image = imageDecoder.prepare(source.file, check)
            converted = image.takeIf { it != source.file }
            check()
            val fresh = imageStates(info).firstOrNull { it.localId == source.state.localId }
            val freshRejection = fresh?.let {
                ChatMediaPolicy.imageMetadataRejection(body, it.extra)
            }
            if (fresh == null || fresh.total != source.state.total ||
                    freshRejection != null) {
                fail(ChatMediaFailure.INCOMPLETE, "图片完整状态在读取期间发生变化", freshRejection)
            }
            return@diagnosed image
        } catch (error: Throwable) {
            converted?.delete()
            throw error
        }
    }

    /** 读取聊天实况照片的图片与动态片段配对。 */
    fun livePhoto(info: ChatBinding.MessageInfo, progress: (String) -> Unit, check: () -> Unit): LivePhotoMedia = diagnosed("image", info.type) {
        check()
        if (!ChatMediaPolicy.plainImageType(info.type)) fail(ChatMediaFailure.TYPE,
                "图片扩展类型尚未确认，不会降为静态图片", ChatForwardTrace.Detail.IMAGE_EXTENDED_TYPE)
        validateIdentity(info)
        val body = ChatBinding.stripSenderPrefix(info.content)
        val spec = ChatMediaPolicy.livePhotoSpec(body, null)
                ?: fail(ChatMediaFailure.TYPE, "聊天实况照片配对信息不完整，不会降为静态图片")
        trace?.probe("LIVE_SPEC_OK")
        val source = awaitCompleteImage(info, "source-live-image-${info.msgId}", progress,
                "正在准备完整实况照片，可取消等待", LIVE_WAIT_MS, check, allowLive = true)
        trace?.at(ChatForwardTrace.Stage.IMAGE)
        val image = imageDecoder.prepare(source.file, check)
        val video = liveVideo(info, progress, check)
        val imageMeta = imageMeta(image)
        if (imageMeta.first <= 0 || imageMeta.second <= 0) {
            fail(ChatMediaFailure.FORMAT, "实况封面图片无法读取", ChatForwardTrace.Detail.IMAGE_OUTPUT_BOUNDS)
        }
        val videoMeta = videoMeta(video)
        if (videoMeta.first <= 0L || videoMeta.second <= 0 || videoMeta.third <= 0) {
            fail(ChatMediaFailure.FORMAT, "实况动态片段元数据无效")
        }
        if (spec.durationMs > 0L && kotlin.math.abs(videoMeta.first - spec.durationMs) > 1000L) {
            fail(ChatMediaFailure.INCOMPLETE, "实况动态片段时长与原消息不一致")
        }
        check()
        val fresh = imageStates(info).firstOrNull { it.localId == source.state.localId }
        if (fresh == null || fresh.total != source.state.total) {
            fail(ChatMediaFailure.INCOMPLETE, "实况图片完整状态在读取期间发生变化")
        }
        LivePhotoMedia(image, video, spec, imageMeta.first, imageMeta.second,
                videoMeta.first, videoMeta.second, videoMeta.third)
    }

    private data class ImageSource(val state: ChatImageRecordSnapshot, val file: File)

    private fun awaitCompleteImage(
            info: ChatBinding.MessageInfo,
            fileName: String,
            progress: (String) -> Unit,
            progressMessage: String,
            waitMs: Long,
            check: () -> Unit,
            allowLive: Boolean = false
    ): ImageSource {
        val closed = AtomicBoolean(false)
        try {
            val imageBody = ChatBinding.stripSenderPrefix(info.content)
            val overallDeadline = SystemClock.elapsedRealtime() + waitMs
            val hardFailures = HashMap<Long, Int>()
            val callbackFailed = AtomicBoolean(false)
            var activeRow: ChatImageRecordSnapshot? = null
            var activeDeadline = 0L
            var lastRowId = -1L
            var nextLocalScan = 0L
            var lastDownloadFailure: ChatMediaException? = null
            while (true) {
                check()
                val states = imageStates(info)
                val base = states.first()
                val rejection = states.firstNotNullOfOrNull {
                    ChatMediaPolicy.imageMetadataRejection(imageBody, it.extra, allowLive = allowLive)
                }
                if (rejection != null) {
                    fail(ChatMediaFailure.TYPE, ChatMediaPolicy.imageRejectionMessage(rejection), rejection)
                }
                val ordered = preferredImageStates(states)
                val now = SystemClock.elapsedRealtime()
                if (now >= nextLocalScan) {
                    nextLocalScan = now + LOCAL_SCAN_MS
                    val bestPath = imageBestPath(info)
                    val accounts = imageAccounts()
                    for (state in ordered) {
                        val paths = LinkedHashSet<String>()
                        if (!bestPath.isNullOrBlank()) paths.add(bestPath)
                        for (token in state.candidatePaths()) {
                            val resolved = resolveImageFiles(token, accounts)
                            if (resolved.isEmpty()) paths.add(token) else resolved.forEach { paths.add(it.absolutePath) }
                        }
                        for (path in paths) {
                            try {
                                val file = files.read(path, "${fileName}-${state.localId}", check)
                                val complete = if (file.parentFile == directory) {
                                    ChatMediaPolicy.materializedImageComplete(file.length(), state.total, state.downloaded)
                                } else {
                                    state.total > 0L && file.length() >= state.total
                                }
                                if (complete) {
                                    trace?.probe("IMG_VFS_HIT")
                                    return ImageSource(state, file)
                                }
                            } catch (error: ChatMediaException) {
                                if (error.failure !in setOf(ChatMediaFailure.PATH, ChatMediaFailure.INCOMPLETE, ChatMediaFailure.FORMAT)) throw error
                            }
                        }
                    }
                }
                val active = activeRow
                if (active != null && (callbackFailed.get() || now >= activeDeadline)) {
                    if (callbackFailed.get()) {
                        trace?.probe("IMG_CB_ERROR")
                        hardFailures[active.localId] = (hardFailures[active.localId] ?: 0) + 1
                        lastDownloadFailure = ChatMediaException(ChatMediaFailure.INCOMPLETE, "宿主图片下载任务返回失败")
                    }
                    activeRow = null
                }
                if (activeRow == null) {
                    val available = ordered.filter { (hardFailures[it.localId] ?: 0) < MAX_ROW_FAILURES }
                    if (available.isEmpty()) {
                        throw lastDownloadFailure ?: ChatMediaException(ChatMediaFailure.INCOMPLETE, "完整图片下载未完成，已停止等待")
                    }
                    val next = available.firstOrNull { it.localId != lastRowId } ?: available.first()
                    if (Looper.myLooper() == Looper.getMainLooper()) fail(ChatMediaFailure.CHANNEL, "图片准备需要后台任务")
                    check()
                    progress(progressMessage)
                    check()
                    try {
                        callbackFailed.set(false)
                        val code = requestImage(next, base, info, closed) { callbackFailed.set(true) }
                        trace?.probe(if (code != null && code < 0) "IMG_SUBMIT_DUP" else "IMG_SUBMIT_OK")
                        activeRow = next
                        lastRowId = next.localId
                        activeDeadline = now + ROW_IMAGE_WAIT_MS
                    } catch (error: ChatMediaException) {
                        trace?.probe("IMG_SUBMIT_REJECT")
                        hardFailures[next.localId] = (hardFailures[next.localId] ?: 0) + 1
                        lastDownloadFailure = error
                    }
                }
                if (SystemClock.elapsedRealtime() >= overallDeadline) {
                    fail(ChatMediaFailure.TIMEOUT, "完整图片准备超时，已停止等待；微信下载可能仍在继续")
                }
                try {
                    Thread.sleep(POLL_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException("已取消媒体等待，微信下载可能仍在继续")
                }
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        } finally {
            closed.set(true)
        }
    }

    private fun preferredImageStates(states: List<ChatImageRecordSnapshot>): List<ChatImageRecordSnapshot> {
        val base = states.first()
        if (base.hdId <= 0L) return states
        val hd = states.firstOrNull { it.localId == base.hdId } ?: return states
        return listOf(hd) + states.filter { it.localId != hd.localId }
    }

    private fun imageAccounts(): List<File> {
        val filesDir = context.appContext?.applicationContext?.filesDir ?: return emptyList()
        val microMsg = File(filesDir.parentFile, "MicroMsg")
        return microMsg.listFiles()
                ?.filter { it.isDirectory && it.name.length == 32 }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
    }

    private fun resolveImageFiles(name: String, accounts: List<File>): List<File> {
        val token = name.trim()
        if (token.isEmpty() || token.startsWith("SERVERID://", true)) return emptyList()
        if (token.startsWith("/")) return listOf(File(token))
        if (token.length < 4) return emptyList()
        val relative = "image2/${token.take(2)}/${token.substring(2, 4)}/$token"
        return accounts.map { File(it, relative) }
    }

    private fun imageBestPath(info: ChatBinding.MessageInfo): String? {
        val method = context.target("chat_image_path") ?: return null
        if (method.parameterTypes.size != 1) return null
        return runCatching {
            method.isAccessible = true
            (method.invoke(receiver(method), info.raw) as? String)
                    ?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("SERVERID://", true) }
        }.getOrNull()
    }

    fun video(info: ChatBinding.MessageInfo, progress: (String) -> Unit, check: () -> Unit): File = diagnosed("video", info.type) {
        check()
        if (info.type != 43 && info.type != 62) fail(ChatMediaFailure.TYPE, "不支持此视频类型")
        validateIdentity(info)
        val token = info.imgPath.orEmpty().trim()
        if (token.isBlank()) fail(ChatMediaFailure.IDENTITY, "视频文件标识不可用")
        trace?.at(ChatForwardTrace.Stage.VIDEO_RECORD)
        val state = videoState(info, token)
        val recordComplete = ChatMediaPolicy.videoRecordComplete(state.total, state.downloaded, state.uploaded)
        val file: File
        if (recordComplete) {
            check()
            progress("正在读取完整本地视频")
            trace?.at(ChatForwardTrace.Stage.VIDEO_PATH)
            var local: File? = null
            try {
                local = readVideoPath(info, token, check)
            } catch (error: ChatMediaException) {
                if (error.failure !in setOf(ChatMediaFailure.PATH, ChatMediaFailure.INCOMPLETE, ChatMediaFailure.FORMAT)) throw error
                trace?.probe("VIDEO_LOCAL_FAIL")
            }
            file = local ?: cacheVideo(info, state, progress, check)
        } else {
            file = cacheVideo(info, state, progress, check)
        }
        trace?.at(ChatForwardTrace.Stage.VIDEO_FORMAT)
        verifyVideo(file)
        check()
        trace?.at(ChatForwardTrace.Stage.VIDEO_RECHECK)
        if (recordComplete) {
            val fresh = videoState(info, token)
            if (fresh.total != state.total) {
                fail(ChatMediaFailure.INCOMPLETE, "视频完整状态在读取期间发生变化")
            }
        }
        file
    }

    private fun verifyVideo(source: File) {
        if (!source.isFile || source.length() <= 0L) fail(ChatMediaFailure.INCOMPLETE, "完整视频文件不存在")
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") {
                fail(ChatMediaFailure.FORMAT, "文件不包含可读取的视频")
            }
        } catch (error: ChatMediaException) {
            throw error
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.FORMAT, "完整视频格式无法读取", error)
        } finally { retriever.release() }
    }

    fun videoThumb(source: File, messageId: Long, check: () -> Unit): File? {
        check()
        require(source.isFile && source.canRead() && source.length() > 0L) { "视频副本不可用" }
        val retriever = MediaMetadataRetriever()
        var frame: Bitmap? = null
        val target = File(directory, "video-$messageId.jpg")
        try {
            retriever.setDataSource(source.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            require(width > 0 && height > 0) { "无法读取视频画面尺寸" }
            val ratio = (720f / maxOf(width, height)).coerceAtMost(1f)
            frame = retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    (width * ratio).toInt().coerceAtLeast(1), (height * ratio).toInt().coerceAtLeast(1))
                    ?: return null
            check()
            require(directory.isDirectory || directory.mkdirs()) { "无法创建视频封面目录" }
            target.outputStream().buffered().use { output ->
                require(frame.compress(Bitmap.CompressFormat.JPEG, 85, output)) { "视频封面生成失败" }
            }
            check()
            return target
        } catch (error: Throwable) {
            target.delete()
            throw error
        } finally {
            frame?.recycle()
            retriever.release()
        }
    }

    private fun readableImage(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private data class ImageRecordEntry(val state: ChatImageRecordSnapshot, val native: Any)

    private fun imageState(info: ChatBinding.MessageInfo): ChatImageRecordSnapshot = imageRecordEntry(info).state

    private fun imageRecordEntry(info: ChatBinding.MessageInfo): ImageRecordEntry {
        val candidates = ArrayList<Pair<Method, Array<Any?>>>(3)
        if (info.msgSvrId > 0L) {
            context.target("chat_image_record_svr")?.takeIf { it.parameterTypes.size == 2 }
                    ?.let { candidates.add(it to arrayOf(info.talker.orEmpty(), info.msgSvrId)) }
        }
        context.target("chat_image_record_msg")?.takeIf { it.parameterTypes.size == 1 }
                ?.let { candidates.add(it to arrayOf(info.raw)) }
        context.target("chat_image_record")?.takeIf { it.parameterTypes.size == 2 }
                ?.let { candidates.add(it to arrayOf(info.talker.orEmpty(), info.msgId)) }
        if (candidates.isEmpty()) fail(ChatMediaFailure.CHANNEL, "聊天图片原记录读取尚未适配")
        var lastError: Throwable? = null
        var sawMismatch = false
        for ((method, args) in candidates) {
            imageOwner = method.declaringClass
            val value = try {
                method.isAccessible = true
                method.invoke(receiver(method), *args)
            } catch (error: Throwable) {
                lastError = error
                continue
            } ?: continue
            val state = try {
                ChatImageRecordSnapshot.read(value, method.returnType)
            } catch (error: Throwable) {
                lastError = error
                continue
            }
            if (ChatMediaPolicy.imageRecordMatches(
                            info.msgId, info.msgSvrId, info.talker.orEmpty(),
                            state.localId, state.messageId, state.svrId, state.talker)) {
                return ImageRecordEntry(state, value)
            }
            sawMismatch = true
        }
        if (!sawMismatch && lastError != null) {
            throw ChatMediaException(ChatMediaFailure.RECORD, "宿主媒体记录或路径接口调用失败", lastError)
        }
        fail(ChatMediaFailure.IDENTITY, "图片原记录与当前消息不匹配")
    }

    private fun imageStates(info: ChatBinding.MessageInfo): List<ChatImageRecordSnapshot> {
        val base = imageState(info)
        if (base.hdId <= 0L) return listOf(base)
        val query = target("chat_image_by_id", "聊天高清图片关联记录尚未适配")
        val native = call(query, base.hdId) ?: return listOf(base)
        val hd = try {
            ChatImageRecordSnapshot.read(native, query.returnType)
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.RECORD, "高清图片原记录字段读取尚未适配", error)
        }
        if (hd.localId != base.hdId) {
            fail(ChatMediaFailure.IDENTITY, "高清图片关联原记录与当前消息不匹配")
        }
        return if (hd.localId == base.localId) listOf(base) else listOf(base, hd)
    }

    private data class VideoState(
            val total: Long, val downloaded: Long, val uploaded: Long,
            val record: ContentValues, val reserved4: String
    )

    private fun videoState(info: ChatBinding.MessageInfo, token: String): VideoState {
        val native = call(target("chat_video_info", "聊天视频原记录读取尚未适配"), token)
                ?: fail(ChatMediaFailure.RECORD, "视频原记录不存在")
        val conversion = target("chat_video_values", "聊天视频原记录转换尚未适配")
        if (!conversion.declaringClass.isInstance(native)) fail(ChatMediaFailure.RECORD, "视频原记录类型已变化")
        val state = try {
            conversion.isAccessible = true
            conversion.invoke(native) as? ContentValues
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.RECORD, "视频原记录转换失败", error)
        } ?: fail(ChatMediaFailure.RECORD, "视频原记录转换结果为空")
        if (listOf("msglocalid", "filename", "totallen", "filenowsize", "netoffset").any { !state.containsKey(it) }) {
            fail(ChatMediaFailure.RECORD, "视频原记录缺少完整性字段")
        }
        fun number(key: String): Long = ChatMediaPolicy.recordLong(state.get(key))
                ?: fail(ChatMediaFailure.RECORD, "视频原记录完整性字段为空或格式无效")
        val messageId = number("msglocalid")
        val filename = state.get("filename") as? String
                ?: fail(ChatMediaFailure.RECORD, "视频原记录文件标识为空或格式无效")
        val result = VideoState(number("totallen"), number("filenowsize"), number("netoffset"), state,
                (state.getAsString("reserved4") ?: "").ifBlank { videoReserved4(native) })
        if (!ChatMediaPolicy.sameMessage(info.msgId, messageId, token, filename)) {
            fail(ChatMediaFailure.IDENTITY, "视频原记录与当前消息不匹配")
        }
        return result
    }

    private fun readVideoPath(
            info: ChatBinding.MessageInfo,
            token: String,
            check: () -> Unit
    ): File {
        val candidates = LinkedHashSet<String>()
        val msgPath = context.target("chat_video_path_msg")
        if (msgPath != null && msgPath.parameterTypes.size == 2) {
            val receiver = runCatching { receiver(msgPath) }.getOrNull()
            if (receiver != null || Modifier.isStatic(msgPath.modifiers)) {
                for (flag in listOf(false, true)) {
                    val value = runCatching {
                        msgPath.isAccessible = true
                        msgPath.invoke(receiver, info.raw, flag) as? String
                    }.getOrNull()?.trim()
                    if (!value.isNullOrEmpty()) candidates.add(value)
                }
            }
        }
        val legacy = context.target("chat_video_path")
        if (legacy != null && legacy.parameterTypes.contentEquals(arrayOf(String::class.java))) {
            val value = runCatching {
                legacy.isAccessible = true
                legacy.invoke(receiver(legacy), token) as? String
            }.getOrNull()?.trim()
            if (!value.isNullOrEmpty()) candidates.add(value)
        }
        if (candidates.isEmpty()) fail(ChatMediaFailure.PATH, "聊天视频路径为空")
        var lastError: ChatMediaException? = null
        candidates.forEachIndexed { index, path ->
            try {
                val file = files.read(path, "source-video-${info.msgId}-$index.mp4", check)
                verifyVideo(file)
                return file
            } catch (error: ChatMediaException) {
                if (error.failure !in setOf(ChatMediaFailure.PATH, ChatMediaFailure.INCOMPLETE, ChatMediaFailure.FORMAT)) throw error
                lastError = error
            }
        }
        throw lastError ?: ChatMediaException(ChatMediaFailure.PATH, "本地视频路径均不可读")
    }

    private fun cacheVideo(
            info: ChatBinding.MessageInfo,
            state: VideoState,
            progress: (String) -> Unit,
            check: () -> Unit
    ): File {
        if (Looper.myLooper() == Looper.getMainLooper()) fail(ChatMediaFailure.CHANNEL, "视频缓存需要后台任务")
        if (!directory.isDirectory && !directory.mkdirs()) fail(ChatMediaFailure.PATH, "视频缓存目录不可写")
        val finalFile = File(directory, "cached-video-${info.msgId}.mp4")
        val target = File(directory, "cached-video-${info.msgId}.mp4.tmp")
        target.delete()
        finalFile.delete()
        check()
        progress("正在缓存完整视频，可取消等待")
        check()
        val spec = ChatMediaPolicy.videoCacheSpec(state.reserved4,
                RepeatLogic.contentOf(info), state.record.getAsString("videomd5"))
        var failure: ChatMediaException? = null
        if (spec != null) {
            try {
                ChatHostCdn.downloadVideo(loader, spec.url, spec.aesKey, spec.fileParam, target, state.total, VIDEO_WAIT_MS, check) { key ->
                    trace?.probe(key)
                }
                if (state.total > 0L && target.length() < state.total) fail(ChatMediaFailure.INCOMPLETE, "视频缓存文件未完整")
                if (!target.renameTo(finalFile)) fail(ChatMediaFailure.PATH, "视频缓存文件不能保存")
                return finalFile
            } catch (error: ChatMediaException) {
                target.delete()
                failure = error
            } catch (error: Throwable) {
                target.delete()
                failure = ChatMediaException(ChatMediaFailure.CHANNEL, "宿主普通视频缓存请求失败", error)
            }
        } else {
            trace?.probe("CDN_SPEC_NONE")
        }
        check()
        trace?.at(ChatForwardTrace.Stage.VIDEO_PATH)
        try {
            val local = readVideoPath(info, info.imgPath.orEmpty().trim(), check)
            if (local.isFile && (state.total <= 0L || local.length() >= state.total)) return local
        } catch (error: ChatMediaException) {
            if (failure == null) failure = error
        }
        throw failure ?: ChatMediaException(ChatMediaFailure.RECORD, "视频缓存参数不完整")
    }

    private fun requestImage(
            state: ChatImageRecordSnapshot,
            base: ChatImageRecordSnapshot,
            info: ChatBinding.MessageInfo,
            closed: AtomicBoolean,
            onError: () -> Unit
    ): Int? {
        val submit = target("chat_image_download", "普通图片正常下载通道尚未适配")
        val serviceMethod = context.target("chat_image_download_service")
        val singleton = serviceMethod?.let { method ->
            runCatching {
                method.isAccessible = true
                method.invoke(if (Modifier.isStatic(method.modifiers)) null else receiver(method))
            }.getOrNull()
        }?.takeIf { submit.declaringClass.isInstance(it) }
        val service = singleton ?: runCatching {
            submit.declaringClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        }.getOrNull()
                ?: fail(ChatMediaFailure.CHANNEL, "普通图片下载服务尚未就绪")
        if (!submit.declaringClass.isInstance(service)) fail(ChatMediaFailure.CHANNEL, "普通图片下载服务结构已变化")
        val params = submit.parameterTypes
        if (params.size != 8 || !params[5].isInterface) fail(ChatMediaFailure.CHANNEL, "普通图片下载参数尚未适配")
        try {
            val identity = state.downloadIdentity(
                    params[1],
                    talker = state.talker.ifBlank { base.talker }.ifBlank { info.talker.orEmpty() },
                    messageId = info.msgId
            )
            val listener = Proxy.newProxyInstance(loader, arrayOf(params[5])) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "ChatImagePreparation"
                    else -> {
                        if (args != null && args.size >= 10) {
                            val errType = (args[6] as? Number)?.toInt() ?: 0
                            val errCode = (args[7] as? Number)?.toInt() ?: 0
                            if (errType != 0 || errCode != 0) onError()
                        }
                        if (closed.get() && method.returnType == java.lang.Void.TYPE) return@newProxyInstance null
                        when (method.returnType) {
                            java.lang.Boolean.TYPE -> false
                            java.lang.Integer.TYPE -> 0
                            java.lang.Long.TYPE -> 0L
                            else -> null
                        }
                    }
                }
            }
            submit.isAccessible = true
            val result = (submit.invoke(service, state.localId, identity, 0, null, 0, listener, 0, true) as? Number)?.toInt()
            if (result == null || (result < 0 && result !in -4..-2)) {
                fail(ChatMediaFailure.CHANNEL, "微信未接受本次完整图片准备请求")
            }
            return result
        } catch (error: ChatMediaException) {
            throw error
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "普通图片正常下载请求失败", error)
        }
    }

    private fun validateIdentity(info: ChatBinding.MessageInfo) {
        if (info.msgId <= 0L || info.talker.isNullOrBlank()) fail(ChatMediaFailure.IDENTITY, "媒体消息身份不完整")
    }

    private fun target(id: String, missing: String): Method = context.target(id) ?: fail(ChatMediaFailure.CHANNEL, missing)

    private fun call(method: Method, vararg args: Any?): Any? = try {
        method.isAccessible = true
        method.invoke(receiver(method), *args)
    } catch (error: ChatMediaException) {
        throw error
    } catch (error: Throwable) {
        throw ChatMediaException(ChatMediaFailure.RECORD, "宿主媒体记录或路径接口调用失败", error)
    }

    private fun receiver(method: Method): Any? {
        if (Modifier.isStatic(method.modifiers)) return null
        val owner = method.declaringClass
        if (owner == imageOwner) {
            imageStorage?.takeIf { Modifier.isStatic(it.modifiers) && it.parameterTypes.isEmpty() && owner.isAssignableFrom(it.returnType) }
                    ?.let { getter ->
                        getter.isAccessible = true
                        getter.invoke(null)?.takeIf(owner::isInstance)?.let { receivers[owner] = it }
                    }
        }
        return findService(owner) ?: fail(ChatMediaFailure.CHANNEL, "聊天媒体服务尚未就绪")
    }

    private fun findService(type: Class<*>): Any? {
        receivers[type]?.let { return it }
        val locator = Reflect.classOf(WeChatSymbols.SERVICE_LOCATOR, loader)
        val get = locator?.let { Reflect.methodUp(it, "v", Class::class.java) }?.takeIf { Modifier.isStatic(it.modifiers) }
        val visited = HashSet<Class<*>>()
        fun find(current: Class<*>?): Any? {
            if (current == null || current == Any::class.java || !visited.add(current)) return null
            val value = runCatching { get?.invoke(null, current) }.getOrNull()
                    ?: runCatching { WeChatSymbols.pluginService(loader, current) }.getOrNull()
            if (type.isInstance(value)) return value
            for (contract in current.interfaces) find(contract)?.let { return it }
            return find(current.superclass)
        }
        return find(type)?.also { receivers[type] = it }
    }

    private fun <T> diagnosed(kind: String, type: Int, action: () -> T): T = try {
        action()
    } catch (error: ChatMediaException) {
        if (trace != null) trace.media(kind.uppercase(java.util.Locale.ROOT), type, error.failure, error.cause ?: error, error.detail)
        else XLog.w("X/ChatMedia", "kind=$kind type=$type stage=${error.failure}${error.detail?.let { " detail=$it" }.orEmpty()}")
        throw error
    }

    private fun fail(failure: ChatMediaFailure, message: String, detail: ChatForwardTrace.Detail? = null): Nothing =
            throw ChatMediaException(failure, message, detail = detail)

    private fun imageMeta(source: File): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        return bounds.outWidth to bounds.outHeight
    }

    private fun videoMeta(source: File): Triple<Long, Int, Int> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            return Triple(duration, width, height)
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.FORMAT, "实况动态片段元数据无法读取", error)
        } finally { retriever.release() }
    }

    data class LivePhotoMedia(
            val image: File,
            val video: File,
            val spec: ChatMediaPolicy.LivePhotoSpec,
            val imageWidth: Int,
            val imageHeight: Int,
            val durationMs: Long,
            val videoWidth: Int,
            val videoHeight: Int
    )

    /** 走宿主原生实况媒体对象取动态片段路径，缺失时通过宿主原生下载补齐。 */
    private fun liveVideo(
            info: ChatBinding.MessageInfo,
            progress: (String) -> Unit,
            check: () -> Unit
    ): File {
        trace?.at(ChatForwardTrace.Stage.VIDEO_RECORD)
        if (Looper.myLooper() == Looper.getMainLooper()) fail(ChatMediaFailure.CHANNEL, "实况动态片段准备需要后台任务")
        val factory = target("chat_live_media_factory", "聊天实况媒体配对入口尚未适配")
        if (factory.parameterTypes.size != 2) fail(ChatMediaFailure.CHANNEL, "聊天实况媒体配对参数尚未适配")
        val entry = imageRecordEntry(info)
        val factoryOwner = factory.declaringClass
        val factoryInstance: Any? = if (Modifier.isStatic(factory.modifiers)) null else {
            factoryOwner.declaredFields.firstOrNull {
                Modifier.isStatic(it.modifiers) && it.type == factoryOwner
            }?.let { field -> runCatching { field.isAccessible = true; field.get(null) }.getOrNull() }
                    ?: receiver(factory)
        }
        val mediaInfo = try {
            factory.isAccessible = true
            factory.invoke(factoryInstance, info.raw, entry.native)
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.RECORD, "宿主实况媒体配对工厂调用失败", error)
        } ?: fail(ChatMediaFailure.RECORD, "宿主实况媒体配对结果为空")

        readLiveVideo(liveVideoPaths(mediaInfo, info.msgId), info.msgId, check)?.let {
            trace?.probe("LIVE_NATIVE_HIT")
            return it
        }
        trace?.probe("LIVE_NATIVE_MISS")
        progress("正在下载完整实况动态片段，可取消等待")
        downloadNativeLiveVideo(mediaInfo, check)
        check()
        val deadline = SystemClock.elapsedRealtime() + LIVE_READ_RETRY_MS
        while (true) {
            readLiveVideo(liveVideoPaths(mediaInfo, info.msgId), info.msgId, check)?.let { return it }
            if (SystemClock.elapsedRealtime() >= deadline) {
                fail(ChatMediaFailure.INCOMPLETE, "实况动态片段下载后仍不可读")
            }
            try {
                Thread.sleep(POLL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("已取消实况动态片段等待")
            }
        }
    }

    private fun liveVideoPaths(mediaInfo: Any, msgId: Long): List<String> {
        val paths = LinkedHashSet<String>()
        for (method in mediaInfo.javaClass.methods) {
            if (Modifier.isStatic(method.modifiers) || method.parameterTypes.isNotEmpty() ||
                    method.returnType != String::class.java || method.name == "getClass") continue
            val value = runCatching {
                method.isAccessible = true
                (method.invoke(mediaInfo) as? String)?.trim()
            }.getOrNull() ?: continue
            if (value.isNotEmpty() && value != msgId.toString()) paths.add(value)
        }
        return paths.toList()
    }

    private fun readLiveVideo(paths: List<String>, msgId: Long, check: () -> Unit): File? {
        for ((index, path) in paths.withIndex()) {
            check()
            try {
                val file = files.read(path, "source-live-video-$msgId-$index.mp4", check)
                verifyVideo(file)
                return file
            } catch (error: ChatMediaException) {
                if (error.failure !in setOf(ChatMediaFailure.PATH, ChatMediaFailure.INCOMPLETE, ChatMediaFailure.FORMAT)) {
                    throw error
                }
            }
        }
        return null
    }

    private fun isLiveDownloadParams(value: Any): Boolean {
        var type: Class<*>? = value.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || !field.type.isEnum) continue
                field.isAccessible = true
                val enumValue = runCatching { field.get(value) as? Enum<*> }.getOrNull() ?: continue
                if (enumValue.name.endsWith("Live")) return true
            }
            type = type.superclass
        }
        return false
    }

    private fun downloadNativeLiveVideo(mediaInfo: Any, check: () -> Unit) {
        var liveParams: Any? = null
        for (method in mediaInfo.javaClass.methods) {
            if (Modifier.isStatic(method.modifiers) || method.parameterTypes.isNotEmpty() ||
                    method.returnType == Void.TYPE || method.returnType == String::class.java || method.name == "getClass") continue
            val value = runCatching {
                method.isAccessible = true
                method.invoke(mediaInfo)
            }.getOrNull() ?: continue
            if (isLiveDownloadParams(value)) {
                liveParams = value
                break
            }
        }
        val params = liveParams ?: fail(ChatMediaFailure.CHANNEL, "实况动态片段下载参数未找到")
        val downloadMethod = target("chat_live_download_exec", "实况动态片段下载接口尚未适配")
        if (Modifier.isStatic(downloadMethod.modifiers) || downloadMethod.parameterTypes.size != 2 ||
                !downloadMethod.parameterTypes[0].isInstance(params)) {
            fail(ChatMediaFailure.CHANNEL, "实况动态片段下载参数尚未适配")
        }
        val service = receiver(downloadMethod)
        val continuationClass = Class.forName("kotlin.coroutines.Continuation", false, params.javaClass.classLoader)

        val emptyContextClass = Class.forName("kotlin.coroutines.EmptyCoroutineContext", false, params.javaClass.classLoader)
        val emptyContext = emptyContextClass.getField("INSTANCE").get(null)
        val latch = CountDownLatch(1)
        val continuation = Proxy.newProxyInstance(continuationClass.classLoader, arrayOf(continuationClass)) { proxy, method, args ->
            when (method.name) {
                "getContext" -> emptyContext
                "resumeWith" -> {
                    latch.countDown()
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "ChatLiveDownloadContinuation"
                else -> null
            }
        }
        trace?.probe("LIVE_NATIVE_DL")
        try {
            downloadMethod.isAccessible = true
            downloadMethod.invoke(service, params, continuation)
        } catch (error: Throwable) {
            val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException ?: error
            if (cause is CancellationException) throw cause
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "实况动态片段下载调用失败", cause)
        }
        val deadline = SystemClock.elapsedRealtime() + LIVE_DOWNLOAD_WAIT_MS
        while (latch.count > 0L) {
            check()
            if (latch.await(POLL_MS, TimeUnit.MILLISECONDS)) break
            if (SystemClock.elapsedRealtime() >= deadline) {
                fail(ChatMediaFailure.TIMEOUT, "实况动态片段下载超时，微信下载可能仍在继续")
            }
        }
        check()
    }

    private companion object {
        const val IMAGE_WAIT_MS = 45_000L
        const val VIDEO_WAIT_MS = 60_000L
        const val LIVE_WAIT_MS = 60_000L
        const val LIVE_DOWNLOAD_WAIT_MS = 45_000L
        const val LIVE_READ_RETRY_MS = 5_000L
        const val ROW_IMAGE_WAIT_MS = 12_000L
        const val LOCAL_SCAN_MS = 1_000L
        const val MAX_ROW_FAILURES = 2
        const val POLL_MS = 250L
    }
}

/** 从视频记录对象读取包含 CDN 参数的原始字段，不依赖完整状态转换的置位标志。 */
internal fun videoReserved4(native: Any): String {
    val methods = (native.javaClass.declaredMethods.toList() + native.javaClass.methods.toList())
            .distinctBy { it.name + it.parameterTypes.joinToString(",") { type -> type.name } }
    for (method in methods) {
        if (Modifier.isStatic(method.modifiers) || method.parameterTypes.isNotEmpty()) continue
        if (method.returnType != String::class.java || method.name == "toString") continue
        val value = runCatching {
            method.isAccessible = true
            method.invoke(native) as? String
        }.getOrNull() ?: continue
        if (value.contains("cdnvideourl", true) || value.contains("cdnrawvideourl", true) ||
                value.contains("tpvideourl", true) || value.contains("videomsg", true)) return value
    }
    return ""
}
