package com.yysauto.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import androidx.appcompat.view.ContextThemeWrapper
import com.yysauto.R
import com.yysauto.core.Engine
import com.yysauto.core.Rhythm
import com.yysauto.core.Tuning
import com.yysauto.databinding.OverlayBallBinding
import com.yysauto.databinding.OverlayPanelBinding
import com.yysauto.service.Capture
import com.yysauto.util.Logs
import com.yysauto.util.Mode
import com.yysauto.util.Prefs.count
import com.yysauto.util.Prefs.mode
import com.yysauto.util.Prefs.rhythm

/**
 * 悬浮控制：平时只有一个半透明小球（可拖动、点一下展开），
 * 展开后才是面板（模式 + 次数 + 开始/停止 + 状态），点“收起成球”缩回去。
 *
 * 球和面板是两个独立的悬浮窗，各自尺寸固定，避免改窗口大小时被系统重排到别的位置。
 * 它们占的位置会登记成“禁止点击区”，脚本不会点到自己。
 */
class Overlay private constructor(private val appCtx: Context) {

    private val wm = appCtx.getSystemService(WindowManager::class.java)
    private val metrics = appCtx.resources.displayMetrics

    /** 浮窗固定走黑夜配色（参考 PS 界面的深灰），不跟着 App 的白天/黑夜变 */
    private val themed: Context = ContextThemeWrapper(appCtx, R.style.Theme_OASXM)

    private val inflater: LayoutInflater = LayoutInflater.from(themed)
    private val ballBinding: OverlayBallBinding = OverlayBallBinding.inflate(inflater)
    private val panelBinding: OverlayPanelBinding = OverlayPanelBinding.inflate(inflater)

    private val ballParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // 默认贴右边中部，避开左下角的“自动”那一块
        x = (metrics.widthPixels - dp(72)).coerceAtLeast(dp(8))
        y = (metrics.heightPixels * 0.30f).toInt()
    }

    private val panelParams = WindowManager.LayoutParams(
        dp(232),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(8)
        y = dp(40)
    }

    private val engine = Engine(appCtx)
    private lateinit var drag: DragHelper
    private var collapsed = true
    private var listener: ((List<String>) -> Unit)? = null

    private fun dp(v: Int): Int = (v * metrics.density).toInt()

    /** 当前真实屏幕尺寸（横屏时是 长x宽，跟着转屏走） */
    private fun realMetrics(): android.util.DisplayMetrics {
        val dm = android.util.DisplayMetrics()
        runCatching { wm.defaultDisplay.getRealMetrics(dm) }
        if (dm.widthPixels == 0) {
            dm.setTo(metrics)
        }
        return dm
    }

    /** 把球拉回屏幕内（转屏后老坐标可能跑到屏幕外） */
    private fun clampBall() {
        if (collapsed.not()) return
        if (ballBinding.root.parent == null) return
        val dm = realMetrics()
        val maxX = (dm.widthPixels - ballBinding.root.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - ballBinding.root.height).coerceAtLeast(0)
        val nx = ballParams.x.coerceIn(0, maxX)
        val ny = ballParams.y.coerceIn(0, maxY)
        if (nx != ballParams.x || ny != ballParams.y) {
            ballParams.x = nx
            ballParams.y = ny
            runCatching { wm.updateViewLayout(ballBinding.root, ballParams) }
        }
    }

    fun attach() {
        bind()
        bindBall()
        showBall()
        refresh()
    }

    fun detach() {
        listener?.let { Logs.unlisten(it) }
        listener = null
        runCatching { wm.removeView(ballBinding.root) }
        runCatching { wm.removeView(panelBinding.root) }
        Capture.overlayRect = null
        engine.destroy()
    }

    // ---------------- 球 / 面板 切换 ----------------

    private fun showBall() {
        collapsed = true
        runCatching { wm.removeView(panelBinding.root) }
        if (ballBinding.root.parent == null) {
            runCatching { wm.addView(ballBinding.root, ballParams) }
        }
        ballBinding.root.post { publishRect(ballBinding.root) }
    }

    private fun showPanel() {
        collapsed = false
        runCatching { wm.removeView(ballBinding.root) }
        if (panelBinding.root.parent == null) {
            runCatching { wm.addView(panelBinding.root, panelParams) }
        }
        panelBinding.root.post { publishRect(panelBinding.root) }
    }

    /** 把当前窗口在屏幕上的真实位置登记为“别点我”区域 */
    private fun publishRect(v: View) {
        if (!v.isAttachedToWindow) {
            Capture.overlayRect = null
            return
        }
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        Capture.overlayRect = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    // ---------------- 球的交互：拖 / 点 ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun bindBall() {
        ballBinding.ball.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var dragging = false

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX
                        downY = e.rawY
                        startX = ballParams.x
                        startY = ballParams.y
                        dragging = false
                        ballBinding.ball.alpha = 0.9f
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (!dragging &&
                            (kotlin.math.abs(dx) > dp(8) || kotlin.math.abs(dy) > dp(8))
                        ) dragging = true
                        if (dragging) {
                            val maxX = (metrics.widthPixels - ballBinding.root.width).coerceAtLeast(0)
                            val maxY = (metrics.heightPixels - ballBinding.root.height).coerceAtLeast(0)
                            ballParams.x = (startX + dx.toInt()).coerceIn(0, maxX)
                            ballParams.y = (startY + dy.toInt()).coerceIn(0, maxY)
                            runCatching { wm.updateViewLayout(ballBinding.root, ballParams) }
                            publishRect(ballBinding.root)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        ballBinding.ball.alpha = 0.62f
                        if (!dragging && e.actionMasked == MotionEvent.ACTION_UP) {
                            showPanel()
                        } else {
                            publishRect(ballBinding.root)
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    // ---------------- 面板交互 ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun bind() {
        panelBinding.edtCount.setText(appCtx.count.toString())
        setMode(appCtx.mode)

        panelBinding.tabEvent.setOnClickListener { setMode(Mode.EVENT) }
        panelBinding.tabCaptain.setOnClickListener { setMode(Mode.OROCHI_CAPTAIN) }
        panelBinding.tabMember.setOnClickListener { setMode(Mode.OROCHI_MEMBER) }

        panelBinding.btnStart.setOnClickListener {
            val n = panelBinding.edtCount.text.toString().toIntOrNull() ?: 30
            appCtx.count = n
            engine.start(appCtx.mode, n)
            refresh()
        }
        panelBinding.btnStop.setOnClickListener {
            engine.stop()
            refresh()
        }

        panelBinding.edtCount.setOnFocusChangeListener { _, hasFocus -> setEditable(hasFocus) }
        panelBinding.edtCount.setOnClickListener { setEditable(true) }
        panelBinding.btnMinus.setOnClickListener { bump(-1) }
        panelBinding.btnPlus.setOnClickListener { bump(1) }
        panelBinding.edtCount.setOnEditorActionListener { _, _, _ ->
            panelBinding.root.requestFocus()
            setEditable(false)
            true
        }

        panelBinding.btnFold.setOnClickListener { showBall() }

        bindPace()

        panelBinding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            publishRect(panelBinding.root)
        }

        engine.onUpdate = { panelBinding.root.post { refresh() } }

        val logListener: (List<String>) -> Unit = { lines ->
            panelBinding.root.post {
                panelBinding.txtLog.text = lines.takeLast(40).joinToString("\n")
                panelBinding.logWrap.post { panelBinding.logWrap.fullScroll(View.FOCUS_DOWN) }
            }
        }
        listener = logListener
        Logs.listen(logListener)

        // 面板整块都能拖着走：标题栏、状态、日志、空白处都行。
        // 输入框和按钮不挂拖动，否则想点一下会被当成拖。
        drag = DragHelper()
        listOf(
            panelBinding.header,
            panelBinding.title,
            panelBinding.txtStatus,
            panelBinding.txtPace,
            panelBinding.logWrap,
            panelBinding.txtLog,
            panelBinding.body,
            panelBinding.paceBody,
            panelBinding.lblPre,
            panelBinding.lblWin,
            panelBinding.lblSettle,
            panelBinding.lblRest,
            panelBinding.lblEvery
        ).forEach { drag.attach(it) }
    }

    /**
     * 把面板拖到屏幕任意位置。
     *
     * 和普通拖动不同的两点：
     *   1) 拖动时面板半透明一点，松手恢复，能看出“我正在搬它”；
     *   2) 松手后夹回屏幕内，横屏竖屏切换也不会丢到屏幕外。
     */
    private inner class DragHelper {
        private var downX = 0f
        private var downY = 0f
        private var fromX = 0
        private var fromY = 0
        private var active = false

        fun attach(v: View) {
            v.setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX
                        downY = e.rawY
                        fromX = panelParams.x
                        fromY = panelParams.y
                        active = false
                        // 必须吃下 DOWN，否则后面的 MOVE/UP 根本不会发过来
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (!active && (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6))) {
                            active = true
                            panelBinding.root.alpha = 0.85f
                        }
                        if (active) moveTo(fromX + dx.toInt(), fromY + dy.toInt())
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (active) {
                            panelBinding.root.alpha = 1f
                            clampPanel()
                        } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                            // 没拖动就是一次普通点击，得替它补上，不然按钮和输入框会失灵
                            view.performClick()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    /** 真实移动到某个坐标，允许临时超出屏幕（拖动中手感跟手），松手再拉回来 */
    private fun moveTo(x: Int, y: Int) {
        panelParams.x = x
        panelParams.y = y
        runCatching { wm.updateViewLayout(panelBinding.root, panelParams) }
        publishRect(panelBinding.root)
    }

    /** 松手后保证整个面板还在屏幕里，至少露得出来 */
    private fun clampPanel() {
        val dm = realMetrics()
        val w = panelBinding.root.width
        val h = panelBinding.root.height
        val maxX = (dm.widthPixels - w).coerceAtLeast(0)
        val maxY = (dm.heightPixels - h).coerceAtLeast(0)
        moveTo(panelParams.x.coerceIn(0, maxX), panelParams.y.coerceIn(0, maxY))
    }

    /** 面板高度会变（切节奏页/日志变长），变完再夹一次，别让底下的按钮跑到屏幕外 */
    private fun reclamp() {
        panelBinding.root.post { if (!collapsed) clampPanel() }
    }

    private fun bump(delta: Int) {
        if (engine.running) return
        val cur = panelBinding.edtCount.text.toString().toIntOrNull() ?: 30
        val next = (cur + delta).coerceIn(1, 999)
        panelBinding.edtCount.setText(next.toString())
        appCtx.count = next
    }

    /**
     * 悬浮窗平时是“不抢焦点”的，点游戏才算点游戏。
     * 节奏页里有输入框，得临时变成可聚焦窗口，否则点输入框没反应、还会穿透到游戏。
     */
    private fun setPanelFocusable(on: Boolean, target: EditText?) {
        val want = if (on) {
            panelParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            panelParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (want != panelParams.flags) {
            panelParams.flags = want
            panelParams.softInputMode = if (on) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            }
            runCatching { wm.updateViewLayout(panelBinding.root, panelParams) }
        }
        val imm = appCtx.getSystemService(InputMethodManager::class.java)
        if (on) {
            if (target != null) {
                target.requestFocus()
                target.setSelection(target.text.length)
                imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            target?.clearFocus()
            panelBinding.edtCount.clearFocus()
            panelBinding.root.clearFocus()
            imm?.hideSoftInputFromWindow(panelBinding.root.windowToken, 0)
        }
    }

    private fun setEditable(on: Boolean) =
        setPanelFocusable(on, if (on) panelBinding.edtCount else null)

    // ---------------- 节奏设置 ----------------

    /** 用户在输入框里填的数字（秒 / 场），填多少就是多少，不设上限 */
    private var draft: Rhythm = Rhythm.DEFAULT

    /** 代码正在回填输入框，别再触发一次写回，否则会自己套自己 */
    private var rendering = false

    private fun restIsCaptainStyle(): Boolean = appCtx.mode != Mode.EVENT

    private fun bindPace() {
        draft = appCtx.rhythm
        panelBinding.btnPace.setOnClickListener { togglePace() }
        panelBinding.btnPaceDone.setOnClickListener {
            commitPace()
            togglePace()
        }
        panelBinding.preFast.setOnClickListener { applyPreset(Rhythm.FAST) }
        panelBinding.preDefault.setOnClickListener { applyPreset(Rhythm.DEFAULT) }
        panelBinding.preSlow.setOnClickListener { applyPreset(Rhythm.SLOW) }

        watch(panelBinding.edtPreLo, 0, false)
        watch(panelBinding.edtPreHi, 0, true)
        watch(panelBinding.edtWinLo, 1, false)
        watch(panelBinding.edtWinHi, 1, true)
        watch(panelBinding.edtSettleLo, 2, false)
        watch(panelBinding.edtSettleHi, 2, true)
        watch(panelBinding.edtRestLo, 3, false)
        watch(panelBinding.edtRestHi, 3, true)
        watch(panelBinding.edtEveryLo, 4, false)
        watch(panelBinding.edtEveryHi, 4, true)

        renderPace()
    }

    /**
     * 每改一个数字就立刻存一次，边打字边生效。
     * 输到一半（空框 / 只输入了一个数字）也不会把已有值弄丢，读不出整数就跳过。
     */
    private fun watch(box: EditText, row: Int, upper: Boolean) {
        box.setOnFocusChangeListener { _, has ->
            setPanelFocusable(has, if (has) box else null)
        }
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (rendering) return
                val v = s?.toString()?.trim()?.toIntOrNull() ?: return
                draft = apply(row, upper, v, draft)
                panelBinding.txtPace.text = draft.summary(appCtx.mode)
                persist()
                paintPresets()
            }
        })
    }

    /** 把一个数字写进对应字段；只挡两种非填错：负数和超过 24 小时（会整数溢出） */
    private fun apply(row: Int, upper: Boolean, v: Int, r: Rhythm): Rhythm {
        val n = v.coerceIn(0, Rhythm.MAX_SEC)
        return when (row) {
            0 -> if (upper) r.copy(preMax = n) else r.copy(preMin = n)
            1 -> if (upper) r.copy(winMax = n) else r.copy(winMin = n)
            2 -> if (upper) r.copy(settleMax = n) else r.copy(settleMin = n)
            3 -> if (restIsCaptainStyle()) {
                if (upper) r.copy(captainRestMax = n) else r.copy(captainRestMin = n)
            } else {
                if (upper) r.copy(restMax = n) else r.copy(restMin = n)
            }
            else -> {
                // 场次至少 1 场，0 场会变成每场都休息
                val k = n.coerceAtLeast(1)
                if (upper) r.copy(restEveryMax = k) else r.copy(restEveryMin = k)
            }
        }
    }

    private fun persist() {
        appCtx.rhythm = draft
        Tuning.rhythm = draft
    }

    private fun commitPace() {
        persist()
        Logs.add("节奏已更新：${draft.summary(appCtx.mode)}")
        refresh()
    }

    private fun togglePace() {
        // 节奏是跑之前的设置，跑到一半不让改，省得自己跟自己打架
        if (engine.running && panelBinding.paceBody.visibility != View.VISIBLE) {
            Logs.add("先停止再调节奏")
            return
        }
        val open = panelBinding.paceBody.visibility != View.VISIBLE
        panelBinding.paceBody.visibility = if (open) View.VISIBLE else View.GONE
        panelBinding.body.visibility = if (open) View.GONE else View.VISIBLE
        panelBinding.btnPace.text = if (open) "返回" else "节奏"
        if (open) {
            draft = appCtx.rhythm
            // 节奏页全是输入框，窗口得能拿焦点，不然点上去会穿透到游戏
            setPanelFocusable(true, null)
        } else {
            setPanelFocusable(false, null)
        }
        renderPace()
        // 高度会变（换页/日志变长），重新夹一次，别让底下的按钮跑到屏幕外
        panelBinding.root.post {
            publishRect(panelBinding.root)
            reclamp()
        }
    }

    private fun applyPreset(r: Rhythm) {
        draft = r
        persist()
        renderPace()
    }

    private fun renderPace() {
        val event = appCtx.mode == Mode.EVENT
        rendering = true
        panelBinding.edtPreLo.setText(draft.preMin.toString())
        panelBinding.edtPreHi.setText(draft.preMax.toString())
        panelBinding.edtWinLo.setText(draft.winMin.toString())
        panelBinding.edtWinHi.setText(draft.winMax.toString())
        panelBinding.edtSettleLo.setText(draft.settleMin.toString())
        panelBinding.edtSettleHi.setText(draft.settleMax.toString())
        panelBinding.edtRestLo.setText(
            (if (event) draft.restMin else draft.captainRestMin).toString()
        )
        panelBinding.edtRestHi.setText(
            (if (event) draft.restMax else draft.captainRestMax).toString()
        )
        panelBinding.edtEveryLo.setText(draft.restEveryMin.toString())
        panelBinding.edtEveryHi.setText(draft.restEveryMax.toString())
        rendering = false

        panelBinding.lblRest.text = if (event) "每次休息" else "场间休息"
        panelBinding.rowEvery.visibility = if (event) View.VISIBLE else View.GONE
        panelBinding.txtPace.text = draft.summary(appCtx.mode)
        paintPresets()
    }

    private fun paintPresets() {
        val act = Palette.of(themed, R.attr.cText)
        val dim = Palette.of(themed, R.attr.cDim)
        panelBinding.preFast.setTextColor(if (draft == Rhythm.FAST) act else dim)
        panelBinding.preDefault.setTextColor(if (draft == Rhythm.DEFAULT) act else dim)
        panelBinding.preSlow.setTextColor(if (draft == Rhythm.SLOW) act else dim)
    }
    private fun setMode(mode: String) {
        panelBinding.root.post {
            appCtx.mode = mode
            renderPace()
            val active = R.drawable.bg_chip_active
            val normal = R.drawable.bg_chip
            val act = Palette.of(themed, R.attr.cText)
            val dim = Palette.of(themed, R.attr.cDim)
            panelBinding.tabEvent.background = themed.getDrawable(if (mode == Mode.EVENT) active else normal)
            panelBinding.tabCaptain.background = themed.getDrawable(if (mode == Mode.OROCHI_CAPTAIN) active else normal)
            panelBinding.tabMember.background = themed.getDrawable(if (mode == Mode.OROCHI_MEMBER) active else normal)
            panelBinding.tabEvent.setTextColor(if (mode == Mode.EVENT) act else dim)
            panelBinding.tabCaptain.setTextColor(if (mode == Mode.OROCHI_CAPTAIN) act else dim)
            panelBinding.tabMember.setTextColor(if (mode == Mode.OROCHI_MEMBER) act else dim)
            engine.mode = mode
        }
    }

    private fun refresh() {
        val run = engine.running
        panelBinding.btnStart.visibility = if (run) View.GONE else View.VISIBLE
        panelBinding.btnStop.visibility = if (run) View.VISIBLE else View.GONE
        panelBinding.edtCount.isEnabled = !run
        panelBinding.tabEvent.isEnabled = !run
        panelBinding.tabCaptain.isEnabled = !run
        panelBinding.tabMember.isEnabled = !run
        panelBinding.txtStatus.text = if (run) "${engine.done}/${engine.total} · ${engine.status}"
        else engine.status
        panelBinding.txtStatus.setTextColor(
            Palette.of(themed, if (run) R.attr.cOk else R.attr.cDim)
        )
        // 球面是 OASX-M 图标；跑起来才在图标上叠进度数字
        ballBinding.txtBall.visibility = if (run) View.VISIBLE else View.GONE
        ballBinding.imgBall.visibility = if (run) View.GONE else View.VISIBLE
        ballBinding.txtBall.text = if (run) "${engine.done}/${engine.total}" else ""
        ballBinding.ball.background = themed.getDrawable(
            if (run) R.drawable.bg_ball_active else R.drawable.bg_ball
        )
        if (panelBinding.txtLog.text.isNullOrEmpty()) {
            panelBinding.txtLog.text = Logs.snapshot().takeLast(40).joinToString("\n")
        }
        panelBinding.txtPace.text = Tuning.rhythm.summary(engine.mode)
        clampBall()
        runCatching { publishRect(if (collapsed) ballBinding.root else panelBinding.root) }
    }

    companion object {
        private var current: Overlay? = null

        fun show(ctx: Context): Boolean {
            if (current != null) return true
            val o = Overlay(ctx.applicationContext)
            return runCatching { o.attach() }.isSuccess.also { ok -> if (ok) current = o }
        }

        fun hide() {
            current?.detach()
            current = null
        }

        fun exists(): Boolean = current != null

        fun engineStatus(): String = current?.engine?.status ?: "待机"
    }
}
