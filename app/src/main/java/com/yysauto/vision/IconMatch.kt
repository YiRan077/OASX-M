package com.yysauto.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.sqrt

/** 灰度帧，像素值 0..255 */
class Gray(val w: Int, val h: Int, val px: FloatArray)

/** 一张图的命中结果：屏幕坐标 + 相似度 */
data class IconHit(val rect: Rect, val score: Float)

/**
 * 图标识别：给一张小图标（从参考截图里裁出来的按钮/标志），在画面里找它。
 *
 * 用的是缩到 1/4 的灰度图 + 归一化互相关（NCC），先积分图快速算方差，
 * 平坦背景直接跳过，所以整屏扫一遍几十毫秒，手机上也跑得动。
 *
 * 阴阳师的“胜利”“结算”这类界面没有可读文字，只能认图，这也是它的做法。
 */
object IconMatch {

    private const val DIV = 4           // 匹配在 1/4 分辨率上做
    private const val REF_H = 720f      // 模板是在 720 高度的截图上裁的
    private const val FLAT_STD = 11f    // 灰度标准差低于它的窗口直接跳过

    /** 全屏截图 → 灰度 */
    fun toGray(bmp: Bitmap): Gray {
        val w = bmp.width
        val h = bmp.height
        val ints = IntArray(w * h)
        runCatching { bmp.getPixels(ints, 0, w, 0, 0, w, h) }
        val px = FloatArray(w * h)
        for (i in ints.indices) {
            val c = ints[i]
            px[i] = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        }
        return Gray(w, h, px)
    }

    /** 按 div 倍区域内平均降采样 */
    fun downscale(g: Gray, div: Int): Gray {
        val w = g.w / div
        val h = g.h / div
        val out = FloatArray(w * h)
        val inv = 1f / (div * div)
        for (y in 0 until h) {
            val sy = y * div
            for (x in 0 until w) {
                var s = 0f
                for (dy in 0 until div) {
                    var idx = (sy + dy) * g.w + x * div
                    for (dx in 0 until div) {
                        s += g.px[idx]
                        idx++
                    }
                }
                out[y * w + x] = s * inv
            }
        }
        return Gray(w, h, out)
    }

    /**
     * 读 assets 里的模板，并按当前画面高度缩放（游戏 UI 跟着屏幕高度走）。
     * 返回 1/DIV 尺度的灰度模板，和 find() 的输入同尺度。
     */
    fun prepare(ctx: Context, asset: String, frameH: Int): Gray? {
        val bmp = runCatching {
            ctx.assets.open(asset).use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return null
        val k = (frameH / REF_H).coerceIn(0.45f, 1.9f)
        val w = (bmp.width * k).toInt().coerceIn(8, 2048)
        val h = (bmp.height * k).toInt().coerceIn(8, 2048)
        val scaled = if (w == bmp.width && h == bmp.height) bmp
        else Bitmap.createScaledBitmap(bmp, w, h, true)
        return downscale(toGray(scaled), DIV)
    }

    /**
     * 默认的三档尺度。
     * 三档覆盖 ±20%，对已经按 720 基准校准过的模板够用。
     */
    private val SCALES_DEFAULT = floatArrayOf(0.82f, 1.0f, 1.2f)

    /**
     * 放宽的尺度组，给「来源不确定」的模板用。
     *
     * 为什么要这个：模板是从玩家截图里裁的，而那些截图的缩放比例各不相同。
     * 一旦模板的绝对像素尺寸和 App 的 720 基准对不上，三档 ±20% 就会全部落空，
     * 表现就是「明明图标就在屏幕上，却永远认不到」。
     * 放到 0.60~1.55（约 2.6 倍范围）之后，基准偏个四五成也还能兜住。
     * 代价只是多算几次 NCC，而活动页的搜索区很小，完全扛得住。
     */
    private val SCALES_WIDE = floatArrayOf(0.60f, 0.75f, 0.90f, 1.0f, 1.05f, 1.25f, 1.55f)

    /**
     * 多尺度准备：同一张模板按几个比例各做一份。
     *
     * 缩放基准必须用**短边**，不能用高度。游戏是横屏的，横屏时高度是短边，
     * 一旦转屏中途取到一帧竖屏画面（606x1280），按高度算就会把模板放大到
     * 1280/720≈1.78 倍，塞进 151 宽的 1/4 帧里放不下，ROI 夹取区间反转直接抛异常。
     * 用 min(宽,高) 之后，横竖屏算出来的缩放完全一致。
     *
     * @param wide 传 true 用 [SCALES_WIDE] 的宽范围，适合来源比例不确定的模板。
     */
    fun prepareMulti(
        ctx: Context,
        asset: String,
        frameH: Int,
        frameW: Int = 0,
        wide: Boolean = false,
    ): List<Gray> {
        val bmp = runCatching {
            ctx.assets.open(asset).use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return emptyList()
        val shortSide = if (frameW > 0) minOf(frameW, frameH) else frameH
        val base = (shortSide / REF_H).coerceIn(0.45f, 1.9f)
        val scales = if (wide) SCALES_WIDE else SCALES_DEFAULT
        val out = ArrayList<Gray>(scales.size)
        for (f in scales) {
            val k = base * f
            val w = (bmp.width * k).toInt().coerceIn(8, 2048)
            val h = (bmp.height * k).toInt().coerceIn(8, 2048)
            val scaled = if (w == bmp.width && h == bmp.height) bmp
            else Bitmap.createScaledBitmap(bmp, w, h, true)
            // 缩到 1/4 后必须够大，否则 find() 里 tw<6 会直接返回，白算
            val g = downscale(toGray(scaled), DIV)
            if (g.w >= 6 && g.h >= 6) out += g
        }
        return out
    }

    /**
     * 多尺度查找：每份模板各找一次，取分数最高的那个。
     * 比画面还大的模板直接跳过 —— 转屏或换分辨率时缓存可能还没重建，
     * 这时硬找会算出非法区间（曾经直接抛异常把整轮跑崩）。
     */
    fun findMulti(frame: Gray, tpls: List<Gray>, roiFrac: RectF, threshold: Float): IconHit? {
        if (tpls.isEmpty()) return null
        var best: IconHit? = null
        for (t in tpls) {
            if (t.w + 2 > frame.w || t.h + 2 > frame.h) continue
            val hit = runCatching { find(frame, t, roiFrac, -1f) }.getOrNull() ?: continue
            if (best == null || hit.score > best!!.score) best = hit
        }
        return if (best != null && best!!.score >= threshold) best else null
    }

    /**
     * 在 frame 的 roiFrac（相对坐标 0..1）里找模板，返回真实屏幕坐标的框。
     */
    fun find(frame: Gray, tpl: Gray, roiFrac: RectF, threshold: Float): IconHit? {
        val tw = tpl.w
        val th = tpl.h
        // 尺寸不匹配立刻放弃，绝不能往下走。
        // 曾经这里只判 frame.w < tw，于是 frame.w-tw 为负/很小时，下面的
        // coerceIn(l+1, frame.w-tw) 会抛
        // "Cannot coerce value to an empty range: maximum 102 is less than minimum 103"，
        // 整轮直接中断 —— 表现就是「点开始后一动不动」。日志实测 maxL=102、l+1=103。
        if (tw < 6 || th < 6) return null
        if (frame.w - tw < 2 || frame.h - th < 2) return null

        // 模板去均值
        val tz = FloatArray(tw * th)
        var tsum = 0f
        for (i in tz.indices) tsum += tpl.px[i]
        val tmean = tsum / tz.size
        var tn = 0f
        for (i in tz.indices) {
            val v = tpl.px[i] - tmean
            tz[i] = v
            tn += v * v
        }
        tn = sqrt(tn)
        if (tn < 1e-3f) return null

        // 帧和模板尺寸已经在上面的守卫里校验过，这里直接算区间
        val maxL = frame.w - tw
        val maxT = frame.h - th
        val l = (roiFrac.left * frame.w).toInt().coerceIn(0, maxL)
        val t = (roiFrac.top * frame.h).toInt().coerceIn(0, maxT)
        val r = (roiFrac.right * frame.w).toInt().coerceIn(l + 1, maxL)
        val b = (roiFrac.bottom * frame.h).toInt().coerceIn(t + 1, maxT)
        if (r <= l || b <= t) return null

        // 积分图：O(1) 求窗口均值/方差，先筛掉大片平坦背景
        val iw = frame.w + 1
        val sum1 = FloatArray(iw * (frame.h + 1))
        val sum2 = FloatArray(iw * (frame.h + 1))
        for (y in 0 until frame.h) {
            var rs1 = 0f
            var rs2 = 0f
            val rowOff = y * frame.w
            for (x in 0 until frame.w) {
                val v = frame.px[rowOff + x]
                rs1 += v
                rs2 += v * v
                val i = (y + 1) * iw + (x + 1)
                sum1[i] = sum1[i - iw] + rs1
                sum2[i] = sum2[i - iw] + rs2
            }
        }
        fun area(s: FloatArray, x0: Int, y0: Int, x1: Int, y1: Int): Float =
            s[y1 * iw + x1] - s[y0 * iw + x1] - s[y1 * iw + x0] + s[y0 * iw + x0]

        val n = (tw * th).toFloat()
        val minVar = (FLAT_STD * FLAT_STD) * n

        var best = -2f
        var bx = 0
        var by = 0
        for (y in t..b) {
            for (x in l..r) {
                val s1 = area(sum1, x, y, x + tw, y + th)
                val s2 = area(sum2, x, y, x + tw, y + th)
                val mean = s1 / n
                val varr = s2 - s1 * mean
                if (varr < minVar) continue
                var dot = 0f
                var k = 0
                for (yy in 0 until th) {
                    var idx = (y + yy) * frame.w + x
                    for (xx in 0 until tw) {
                        dot += frame.px[idx] * tz[k]
                        idx++
                        k++
                    }
                }
                val score = dot / (sqrt(varr) * tn)
                if (score > best) {
                    best = score
                    bx = x
                    by = y
                }
            }
        }
        if (best < threshold) return null
        val d = DIV.toFloat()
        return IconHit(
            Rect(
                (bx * d).toInt(),
                (by * d).toInt(),
                ((bx + tw) * d).toInt(),
                ((by + th) * d).toInt()
            ),
            best
        )
    }
}
