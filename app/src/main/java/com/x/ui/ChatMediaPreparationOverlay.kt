package com.x.ui

import android.app.Activity
import android.os.Looper
import android.view.View
import androidx.compose.runtime.*
import com.x.ui.components.XDialogForm
import com.x.ui.components.XDialogSingleAction
import com.x.ui.components.XProgressCard
import top.yukonga.miuix.kmp.window.WindowDialog

/** 聊天媒体准备的进度与取消入口。 */
internal object ChatMediaPreparationOverlay {
    interface Handle {
        fun update(stage: String)
        fun close()
    }

    private class Session(val mount: OverlayMount, onCancel: () -> Unit) : Handle {
        var show by mutableStateOf(true)
        var stage by mutableStateOf("正在准备完整媒体")
        var rendered = false
        private var finishing = false
        private var cancellation: (() -> Unit)? = onCancel
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { cancel(); finish() }
        }

        override fun update(stage: String) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                mount.activity.runOnUiThread { update(stage) }
                return
            }
            if (!show || finishing) return
            this.stage = stage
        }

        override fun close() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                mount.activity.runOnUiThread { close() }
                return
            }
            show = false
            cancellation = null
        }

        fun cancel() {
            val action = cancellation
            close()
            action?.invoke()
        }

        fun finish() {
            if (finishing) return
            finishing = true
            mount.postAfterDetach {
                mount.container.removeOnAttachStateChangeListener(attachment)
                mount.detach()
                com.x.diagnostics.AdaptationCheck.retryPending()
            }
        }
    }

    fun show(activity: Activity, onCancel: () -> Unit): Handle {
        check(Looper.myLooper() == Looper.getMainLooper()) { "媒体准备窗口须在界面线程打开" }
        check(!activity.isFinishing && !activity.isDestroyed) { "聊天页面已关闭，请重新操作" }
        val mount = requireNotNull(OverlayMount.create(activity)) { "无法显示媒体准备进度" }
        val session = Session(mount, onCancel)
        try {
            mount.container.addOnAttachStateChangeListener(session.attachment)
            mount.attach()
            mount.setThemedContent(activity) {
                DisposableEffect(session) {
                    onDispose { session.cancel(); session.finish() }
                }
                SideEffect {
                    if (session.show) session.rendered = true
                    else if (!session.rendered) session.finish()
                }
                WindowDialog(show = session.show, title = "准备转朋友圈",
                        onDismissRequest = session::cancel, onDismissFinished = session::finish) {
                    XDialogForm(actions = {
                        XDialogSingleAction("取消", onClick = session::cancel)
                    }) {
                        XProgressCard(session.stage,
                                description = "仅准备本次内容，完成后进入微信编辑页；不会自动发布。")
                    }
                }
            }
        } catch (failure: Throwable) {
            session.close()
            session.finish()
            throw failure
        }
        return session
    }
}
