package com.yysauto.core

import android.graphics.Rect
import com.yysauto.service.AutoAccessibilityService
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * “像人”的输入：三角分布的重心等待、按钮区域内的随机落点、随机按压时长。
 *
 * 防检测原理：真人点击不会有两次完全相同的坐标/间隔，这里保证
 *   1) 每次等待都落在区间内的随机值，而且分布偏向中间而不是均匀；
 *   2) 落点是按钮有效区内的随机点，永远不会是正中心；
 *   3) 按压时长随机；
 *   4) 偶发的多余停顿，打乱固定节拍。
 * （不再做“点完再补一下”：切屏瞬间补点会落到新界面的按钮上。）
 */
object Human {

    /**
     * 随机毫秒。参考 OASX 的 `random_normal_distribution_int`：取 3 个均匀随机数求平均，
     * 结果天然接近正态分布（落在区间两头的概率小、中间多），比纯均匀更像人。
     */
    fun delayMs(range: IntRange): Long {
        val a = range.first
        val b = range.last
        if (b <= a) return a.toLong()
        val u = (Random.nextDouble() + Random.nextDouble() + Random.nextDouble()) / 3.0
        return (a + (b - a) * u).roundToInt().toLong()
    }

    suspend fun delay(range: IntRange) {
        val base = delayMs(range)
        val extra = if (range.last - range.first > 600 && Random.nextDouble() < Tuning.EXTRA_PAUSE_CHANCE) {
            Tuning.MICRO_PAUSE_MS.let { it.first + Random.nextInt(it.last - it.first + 1) }.toLong()
        } else 0L
        AutoAccessibilityService.sleep(base + extra)
    }

    fun pressMs(): Long = Tuning.pressMs.let { it.first + Random.nextInt(it.last - it.first + 1) }.toLong()

    /** 区域内的随机点：先向内缩 14%，再以高斯偏移落点，最后夹回有效区 */
    fun pointIn(rect: Rect, avoid: Rect? = null, respectHud: Boolean = false): Pair<Int, Int> {
        if (rect.width() <= 2 || rect.height() <= 2) {
            return rect.centerX() to rect.centerY()
        }
        val insetX = (rect.width() * 0.14f).roundToInt().coerceAtLeast(1)
        val insetY = (rect.height() * 0.14f).roundToInt().coerceAtLeast(1)
        val l = rect.left + insetX
        val r = rect.right - insetX
        val t = rect.top + insetY
        val b = rect.bottom - insetY
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val sx = (r - l) / 4.5f
        val sy = (b - t) / 4.5f

        var best = rect.centerX() to rect.centerY()
        var fallback = best
        repeat(10) {
            val x = (cx + Random.nextGaussian() * sx + Random.nextInt(-2, 3)).roundToInt().coerceIn(l, r)
            val y = (cy + Random.nextGaussian() * sy + Random.nextInt(-2, 3)).roundToInt().coerceIn(t, b)
            best = x to y
            val onOverlay = avoid != null && avoid.contains(x, y)
            if (!onOverlay) fallback = best
            if (onOverlay) return@repeat
            // 随机补点不要落到“自动/阵容/聊天”这些功能按钮上；
            // 但按钮是明确认出来的时候（respectHud=false）就照点，别躲开自己。
            if (!respectHud || Regions.hudRects().none { it.contains(x, y) }) return best
        }
        return fallback
    }

    private fun Random.nextGaussian(): Float {
        // Box-Muller，截断到 ±2.2σ，避免落点飞到按钮边角
        var u1 = Random.nextDouble()
        if (u1 < 1e-7) u1 = 1e-7
        val u2 = Random.nextDouble()
        val g = Math.sqrt(-2.0 * Math.log(u1)) * Math.cos(2.0 * Math.PI * u2)
        return g.toFloat().coerceIn(-2.2f, 2.2f)
    }

    /**
     * 在有效区内随机点一下：有效区 = 识别到的按钮框 ∩ 模式允许区域，
     * 并避开悬浮窗自身占位。
     */
    /**
     * 在有效区内随机点一下：有效区 = 识别到的按钮框 ∩ 模式允许区域，
     * 并避开悬浮窗自身占位。respectHud=true 时还会躲开游戏常驻功能键。
     */
    suspend fun tapIn(rect: Rect, avoid: Rect? = null, respectHud: Boolean = false): Boolean {
        val aim = clampToRegion(Rect(rect), avoid)
        val (x, y) = pointIn(aim, avoid, respectHud)
        return AutoAccessibilityService.click(x, y, pressMs())
    }

    /** 直接点一个坐标（带 ±3px 抖动），用于固定位置的按钮 */
    suspend fun tapPoint(x: Int, y: Int): Boolean {
        val jx = x + Random.nextInt(-3, 4)
        val jy = y + Random.nextInt(-3, 4)
        return AutoAccessibilityService.click(jx, jy, pressMs())
    }

    /**
     * 有效区里的“顺手乱点”：均匀取点，避开悬浮窗和游戏 HUD 按钮。
     * 用于等待期间补点，既像真人又不会点开自动/阵容。
     */
    suspend fun idleTap(rect: Rect, avoid: Rect? = null): Boolean {
        repeat(24) {
            if (rect.width() <= 4 || rect.height() <= 4) return false
            val x = Random.nextInt(rect.left + 2, rect.right - 1)
            val y = Random.nextInt(rect.top + 2, rect.bottom - 1)
            if (avoid != null && avoid.contains(x, y)) return@repeat
            if (Regions.hudRects().any { it.contains(x, y) }) return@repeat
            return AutoAccessibilityService.click(x, y, pressMs())
        }
        return false
    }

    private fun clampToRegion(rect: Rect, avoid: Rect?): Rect {
        val out = Rect(rect)
        if (out.intersect(Regions.forClick())) {
            if (avoid != null && avoid.contains(out.centerX(), out.centerY())) {
                // 按钮被悬浮窗压住：贴着悬浮窗下沿往下挪
                val dy = avoid.bottom + 24 - out.top
                if (dy > 0) out.offset(0, dy)
            }
            return out
        }
        // 识别框落在允许区外（例如贴边），把中心拉回区域内
        val region = Regions.forClick()
        val cx = out.centerX().coerceIn(region.left + 8, region.right - 8)
        val cy = out.centerY().coerceIn(region.top + 8, region.bottom - 8)
        return Rect(cx - out.width() / 2, cy - out.height() / 2, cx + out.width() / 2, cy + out.height() / 2)
    }
}
