package com.x.feature.wechat

import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.x.config.ConfigSource
import com.x.config.XConfig
import com.x.config.XSettings
import com.x.core.XLog
import com.x.diagnostics.XDiagnostics
import com.x.feature.Feature
import com.x.feature.FeatureContext
import com.x.feature.FeatureRegistry
import com.x.feature.FeatureSpec
import java.util.concurrent.atomic.AtomicBoolean

/** 一键已读：后台逐个调用原生会话已读入口并清理微信系统通知。 */
class QuickMarkReadFeature : Feature {
    override val spec: FeatureSpec = FeatureRegistry.find("quick_mark_read")!!

    @Volatile private var context: FeatureContext? = null
    private val running = AtomicBoolean(false)
    @Volatile private var conversationStorage: Any? = null

    override fun install(context: FeatureContext) {
        this.context = context
        context.markPureRegistration()
        context.hooks.onRollback { running.set(false); conversationStorage = null }
    }

    /** 立即执行一次全部已读；由加号菜单或详情页显式触发。 */
    fun runNow() {
        val ctx = context
        val app = ctx?.appContext
        if (ctx == null || app == null) {
            XLog.w("X/QuickRead", "一键已读上下文未就绪")
            return
        }
        if (!running.compareAndSet(false, true)) {
            UiSupport.toast(app, "正在全部已读，请稍候")
            return
        }
        Thread({
            var succeeded = 0
            var message = "没有未读会话"
            try {
                val talkers = HostWriteApi(ctx).unreadConversationUsernames()
                when {
                    talkers == null -> message = "会话数据库未就绪"
                    talkers.isEmpty() -> message = "没有未读会话"
                    else -> {
                        val method = ctx.target("conversation_mark_read")
                        val storage = conversationStorage ?: method?.declaringClass?.let {
                            ServiceStorageLocator.locate(ctx, it)
                        }?.also { conversationStorage = it }
                        if (method == null || storage == null) {
                            message = "原生已读入口未就绪"
                        } else {
                            for (talker in talkers) {
                                val ok = runCatching {
                                    method.invoke(storage, talker) as? Boolean == true
                                }.onFailure {
                                    XLog.w("X/QuickRead", "会话已读调用失败：${XLog.errorType(it)}")
                                }.getOrDefault(false)
                                if (ok) succeeded++
                            }
                            if (succeeded > 0) cancelNotifications(app)
                            message = QuickMarkReadPlan.resultMessage(succeeded)
                        }
                    }
                }
            } catch (error: Throwable) {
                XLog.w("X/QuickRead", "全部已读失败：${XLog.errorType(error)}")
                message = "全部已读失败"
            } finally {
                running.set(false)
            }
            val toastText = message
            Handler(Looper.getMainLooper()).post {
                UiSupport.toast(app, toastText)
                if (succeeded > 0) XDiagnostics.hit(ctx.diagnostics, spec.id)
            }
        }, "x-quick-mark-read").start()
    }

    private fun cancelNotifications(app: Context) {
        runCatching {
            (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancelAll()
        }.onFailure { XLog.w("X/QuickRead", "清理通知失败：${XLog.errorType(it)}") }
    }
}

/** 一键已读的纯逻辑口径。 */
internal object QuickMarkReadPlan {
    const val UNREAD_SQL =
            "SELECT username FROM rconversation WHERE IFNULL(unReadCount,0)>0 OR IFNULL(unReadMuteCount,0)>0 OR IFNULL(atCount,0)>0"

    fun resultMessage(succeeded: Int): String =
            if (succeeded > 0) "已读 $succeeded 个会话" else "没有未读会话"

    /** 加号菜单「全部已读」入口是否显示并可执行：模块总闸、主开关与入口子开关同时开启。 */
    fun menuEntryVisible(config: ConfigSource): Boolean =
            FeatureSwitch.on(config, XConfig.KEY_QUICK_MARK_READ, XConfig.DEFAULT_QUICK_MARK_READ) &&
                    config.getBoolean(XSettings.KEY_QUICK_MARK_READ_MENU, XSettings.DEFAULT_QUICK_MARK_READ_MENU)

    /** 排在「收付款」之后的模块菜单项顺序：全部已读在前，模块设置在后，二者独立控制。 */
    fun menuIds(quickReadVisible: Boolean, moduleSettingsVisible: Boolean): List<Int> = buildList {
        if (quickReadVisible) add(PlusMenuInjector.QUICK_READ_ITEM_ID)
        if (moduleSettingsVisible) add(PlusMenuInjector.ITEM_ID)
    }
}
