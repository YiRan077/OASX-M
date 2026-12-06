package com.yysauto.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.GestureResultCallback
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.yysauto.util.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 只负责“手指”：把坐标变成系统级触摸事件。阴阳师是 Unity 渲染，
 * 没有可读控件节点，所以点击走 dispatchGesture，和真人手指同一条输入通道。
 */
class AutoAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
        Logs.add("点击服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: AutoAccessibilityService? = null
            private set

        val ready: Boolean get() = instance != null

        /** 手势串行执行，两次之间留缝，避免把按下/抬起插进上一次手势里导致“指针卡住” */
        private val gate = Mutex()

        @Volatile
        private var lastEndAt = 0L

        /** 点一下，pressMs 为按压时长；返回是否已经派发完成 */
        suspend fun click(x: Int, y: Int, pressMs: Long): Boolean {
            if (pressMs <= 0) return false

            val ok = gate.withLock {
                val gap = MIN_GAP_MS - (SystemClock.uptimeMillis() - lastEndAt)
                if (gap > 0) delay(gap)
                val r = withContext(Dispatchers.Main) {
                    val svc = instance ?: return@withContext false
                    withTimeoutOrNull(DISPATCH_TIMEOUT_MS) {
                        dispatchTap(svc, x, y, pressMs)
                    } ?: false
                }
                lastEndAt = SystemClock.uptimeMillis()
                r
            }
            return ok
        }

        private suspend fun dispatchTap(
            svc: AccessibilityService,
            x: Int,
            y: Int,
            pressMs: Long
        ): Boolean = suspendCancellableCoroutine { cont ->
            // 参考 OASX 的 random_line_segments：手指落下时会有一两像素的滑动，
            // 这里给路径随机 1~4px 的位移，纯点会走成 0 长度路径，个别 ROM 反而收不干净指针。
            val dx = (1 + kotlin.random.Random.nextInt(4)).toFloat()
            val dy = (1 + kotlin.random.Random.nextInt(4)).toFloat()
            val path = Path().apply {
                moveTo(x.toFloat(), y.toFloat())
                lineTo(x + dx, y + dy)
            }
            val stroke = GestureDescription.StrokeDescription(
                path,
                0,
                pressMs.coerceIn(40L, 160L)
            )
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = svc.dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(desc: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(desc: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) cont.resume(false)
        }

        fun sleep(ms: Long) {
            if (ms <= 0) return
            Thread.sleep(ms)
        }

        /** 系统返回键（用来关掉误触弹出的面板/弹窗） */
        fun back(): Boolean {
            val svc = instance ?: return false
            return runCatching { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                .getOrDefault(false)
        }

        private const val MIN_GAP_MS = 110L
        private const val DISPATCH_TIMEOUT_MS = 2_000L
    }
}
