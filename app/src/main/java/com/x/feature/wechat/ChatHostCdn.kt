package com.x.feature.wechat

import android.os.SystemClock
import com.x.hook.HookManager
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 宿主正常 CDN 媒体缓存请求。 */
internal object ChatHostCdn {
    private const val CDN_CLASS = "com.tencent.mars.cdn.CdnManager"
    private const val REQUEST_CLASS = "com.tencent.mars.cdn.CdnManager\$C2CDownloadRequest"
    private const val CALLBACK_CLASS = "com.tencent.mars.cdn.CdnManager\$DownloadCallback"
    private const val STREAMING_CALLBACK_CLASS = "com.tencent.mars.cdn.CdnManager\$VideoStreamingCallback"
    private const val VIDEO_FILE_TYPE = 4

    @Volatile private var capturedManager: Any? = null

    /** 常驻挂钩 CdnManager 构造与下载入口，捕获宿主正在使用的实例。 */
    fun installCapture(loader: ClassLoader, hooks: HookManager) {
        val managerClass = try {
            Class.forName(CDN_CLASS, false, loader)
        } catch (_: Throwable) {
            return
        }
        val hooker = XposedInterface.Hooker { chain ->
            val self = chain.getThisObject()
            if (self != null) capturedManager = self
            chain.proceed()
        }
        managerClass.declaredConstructors.forEachIndexed { index, constructor ->
            hooks.optionalHook(constructor, hooker, "chat_cdn_ctor_$index")
        }
        managerClass.declaredMethods.filter { it.name == "startC2CDownload" }.forEachIndexed { index, method ->
            hooks.optionalHook(method, hooker, "chat_cdn_start_$index")
        }
    }

    fun downloadVideo(
            loader: ClassLoader,
            url: String,
            aesKey: String,
            fileParam: String,
            target: File,
            expectedBytes: Long,
            timeoutMs: Long,
            check: () -> Unit,
            probe: (String) -> Unit = {}
    ) {
        check()
        if (url.isBlank()) {
            throw ChatMediaException(ChatMediaFailure.INCOMPLETE, "宿主视频缓存参数不完整")
        }
        val managerClass = try {
            Class.forName(CDN_CLASS, false, loader)
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主普通视频缓存服务尚未就绪", error)
        }
        val manager = resolveManager(loader, managerClass) ?: run {
            probe("CDN_NO_MGR")
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主普通视频缓存服务尚未就绪")
        }
        val requestClass = try {
            Class.forName(REQUEST_CLASS, false, loader)
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主视频缓存请求结构尚未适配", error)
        }
        val callbackClass = try {
            Class.forName(CALLBACK_CLASS, false, loader)
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主视频缓存回调尚未适配", error)
        }
        val streamingCallbackClass = runCatching {
            Class.forName(STREAMING_CALLBACK_CLASS, false, loader)
        }.getOrNull()
        val fail = AtomicReference<String?>(null)
        val finished = CountDownLatch(1)
        val interfaces = if (streamingCallbackClass != null) arrayOf(callbackClass, streamingCallbackClass) else arrayOf(callbackClass)
        val callback = Proxy.newProxyInstance(loader, interfaces) { proxy, method, args ->
            when (method.name) {
                "onC2CDownloadCompleted" -> {
                    val errorCode = runCatching {
                        val result = args?.getOrNull(1) ?: return@runCatching null
                        var type: Class<*>? = result.javaClass
                        while (type != null) {
                            val field = runCatching { type.getDeclaredField("errorCode") }.getOrNull()
                            if (field != null) {
                                field.isAccessible = true
                                return@runCatching field.get(result) as? Number
                            }
                            type = type.superclass
                        }
                        null
                    }.getOrNull()?.toInt() ?: -1
                    if (errorCode == 0) {
                        if (target.isFile && target.length() > 0L) fail.set(null)
                        else fail.set("缓存完成但目标文件未落盘")
                    } else {
                        probe("CDN_ERR")
                        fail.set("缓存失败：errorCode=$errorCode")
                    }
                    finished.countDown()
                }
                "onDownloadCanceled", "onCanceled" -> {
                    fail.set("缓存已取消")
                    finished.countDown()
                }
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                "equals" -> return@newProxyInstance proxy === args?.firstOrNull()
                "toString" -> return@newProxyInstance "ChatHostCdn"
            }
            defaultReturn(method)
        }
        try {
            val request = requestClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val fileKey = "fk_dl_${Math.abs(url.hashCode())}_${System.currentTimeMillis()}"
            set(request, "setFileKey", fileKey)
            set(request, "setFileid", url)
            set(request, "setAeskey", aesKey)
            set(request, "setFileType", VIDEO_FILE_TYPE)
            if (!set(request, "setSavePath2", target.absolutePath)) {
                set(request, "setSavePath", target.absolutePath)
            }
            set(request, "setBizid", 1)
            set(request, "setApptype", 1)
            if (fileParam.isNotBlank()) {
                set(request, "setMsgExtra", fileParam)
            }
            val build = requestClass.declaredMethods.firstOrNull {
                it.name == "build" && it.parameterTypes.isEmpty()
            } ?: requestClass.methods.firstOrNull {
                it.name == "build" && it.parameterTypes.isEmpty()
            }
            if (build != null) {
                build.isAccessible = true
                build.invoke(request)
            }
            val methods = managerClass.methods.toList() + managerClass.declaredMethods.toList()
            fun find(name: String, count: Int): Method? = methods.firstOrNull {
                it.name == name && it.parameterTypes.size == count &&
                        it.parameterTypes[0].isInstance(request)
            }
            val direct = find("startC2CDownload", 2)?.takeIf {
                it.parameterTypes[1].isAssignableFrom(callbackClass)
            }
            val streaming = if (direct == null) streamingCallbackClass?.let { streamingClass ->
                find("startVideoStreamingDownload", 4)?.takeIf {
                    it.parameterTypes[1].isAssignableFrom(streamingClass) &&
                            it.parameterTypes[2].isAssignableFrom(callbackClass)
                } ?: find("startHttpVideoStreamingDownload", 4)?.takeIf {
                    it.parameterTypes[1].isAssignableFrom(streamingClass) &&
                            it.parameterTypes[2].isAssignableFrom(callbackClass)
                }
            } else null
            val entry = direct ?: streaming
                    ?: throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主视频缓存入口尚未适配")
            entry.isAccessible = true
            val result: Any? = if (entry === direct) {
                entry.invoke(manager, request, callback)
            } else {
                entry.invoke(manager, request, callback, callback, 0)
            }
            val accepted = when {
                entry.returnType == Void.TYPE || entry.returnType == java.lang.Void.TYPE -> true
                result is Boolean -> result
                result is Number -> result.toLong() >= 0L
                else -> false
            }
            if (!accepted) {
                probe("CDN_REJECT")
                throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主未接受视频缓存请求")
            }
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (finished.count > 0L) {
                check()
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) {
                    probe("CDN_TIMEOUT")
                    throw ChatMediaException(ChatMediaFailure.TIMEOUT, "视频缓存超时，已停止等待")
                }
                if (finished.await(minOf(remaining, 250L), TimeUnit.MILLISECONDS)) break
            }
            fail.get()?.let { throw ChatMediaException(ChatMediaFailure.INCOMPLETE, it) }
            if (!target.isFile || target.length() <= 0L) {
                throw ChatMediaException(ChatMediaFailure.INCOMPLETE, "视频缓存文件未生成")
            }
            if (expectedBytes > 0L && target.length() < expectedBytes) {
                throw ChatMediaException(ChatMediaFailure.INCOMPLETE, "视频缓存文件未完整")
            }
            probe("CDN_OK")
        } catch (error: ChatMediaException) {
            throw error
        } catch (error: Throwable) {
            throw ChatMediaException(ChatMediaFailure.CHANNEL, "宿主普通视频缓存请求失败", error)
        }
    }

    private fun resolveManager(loader: ClassLoader, managerClass: Class<*>): Any? {
        capturedManager?.takeIf { managerClass.isInstance(it) }?.let { return it }
        val staticGet = runCatching {
            val mars = Class.forName("com.tencent.mars.MarsContext", false, loader)
            val get = mars.getDeclaredMethod("getManager", Class::class.java).apply { isAccessible = true }
            get.invoke(null, managerClass)
        }.getOrNull()
        if (managerClass.isInstance(staticGet)) return staticGet
        val viaContext = runCatching {
            val mars = Class.forName("com.tencent.mars.MarsContext", false, loader)
            val getContext = mars.getDeclaredMethod("getContext").apply { isAccessible = true }
            val context = getContext.invoke(null) ?: return@runCatching null
            val get = context.javaClass.getMethod("getManager", Class::class.java).apply { isAccessible = true }
            get.invoke(context, managerClass)
        }.getOrNull()
        if (managerClass.isInstance(viaContext)) return viaContext
        val legacy = runCatching {
            val mars = Class.forName("com.tencent.mars.Mars2", false, loader)
            val getContext = mars.getDeclaredMethod("getContext").apply { isAccessible = true }
            val context = getContext.invoke(null) ?: return@runCatching null
            val get = context.javaClass.getMethod("getManager", Class::class.java).apply { isAccessible = true }
            get.invoke(context, managerClass)
        }.getOrNull()
        if (managerClass.isInstance(legacy)) return legacy
        for (field in managerClass.declaredFields) {
            if (!Modifier.isStatic(field.modifiers) || !managerClass.isAssignableFrom(field.type)) continue
            field.isAccessible = true
            val value = runCatching { field.get(null) }.getOrNull()
            if (managerClass.isInstance(value)) return value
        }
        return null
    }

    private fun set(target: Any, name: String, value: Any?): Boolean {
        val method = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == 1
        } ?: target.javaClass.declaredMethods.firstOrNull {
            it.name == name && it.parameterTypes.size == 1
        } ?: return false
        method.isAccessible = true
        val converted = when (method.parameterTypes[0]) {
            Long::class.javaPrimitiveType, Long::class.javaObjectType -> (value as? Number)?.toLong()
            Int::class.javaPrimitiveType, Int::class.javaObjectType -> (value as? Number)?.toInt()
            Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> value as? Boolean
            else -> value
        }
        method.invoke(target, converted)
        return true
    }

    private fun defaultReturn(method: Method): Any? = when (method.returnType) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        else -> null
    }
}
