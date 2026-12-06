package com.yysauto.core

/**
 * 用户可调的节奏参数（悬浮面板上的“节奏”页）。
 *
 * 每一项都是一个**区间**：脚本每次在这个区间里随机取一个值，所以就算你设成
 * “0~0”，也不会出现两场之间一模一样的时间差。
 *
 * 存的是秒（界面直观），脚本用的是毫秒。
 */
data class Rhythm(
    /** 开战（挑战）前等待 */
    val preMin: Int,
    val preMax: Int,
    /** 胜利界面（鼓）出现到点击之间的等待 */
    val winMin: Int,
    val winMax: Int,
    /** 结算界面（福袋）出现到点击之间的等待 */
    val settleMin: Int,
    val settleMax: Int,
    /** 御魂队长：每场打完后歇多久 */
    val captainRestMin: Int,
    val captainRestMax: Int,
    /** 爬塔：每刷几场休息一次 */
    val restEveryMin: Int,
    val restEveryMax: Int,
    /** 爬塔：一次休息多久 */
    val restMin: Int,
    val restMax: Int
) {

    fun preMs(): IntRange = ms(preMin, preMax)
    fun winMs(): IntRange = ms(winMin, winMax)
    fun settleMs(mode: String): IntRange = ms(settleMin, settleMax)
    fun captainRestMs(): LongRange = secRange(captainRestMin, captainRestMax)
    fun restEvery(): IntRange = intRange(restEveryMin, restEveryMax, 1, 100_000)
    fun restMs(): LongRange = secRange(restMin, restMax)

    /** 界面上给人看的摘要 */
    fun summary(mode: String): String {
        val settle = "$settleMin~$settleMax"
        val rest = when (mode) {
            com.yysauto.util.Mode.EVENT ->
                "每 $restEveryMin~$restEveryMax 场歇 $restMin~$restMax 秒"
            com.yysauto.util.Mode.OROCHI_MEMBER -> "队员不休息（只等队友）"
            else -> "场间歇 $captainRestMin~$captainRestMax 秒"
        }
        return "开战 $preMin~$preMax 秒 · 胜利 $winMin~$winMax 秒 · 结算 $settle 秒\n$rest"
    }

    // ---- 内部小工具：区间反了就自动交换，负数当 0 ----

    private fun secRange(a: Int, b: Int): LongRange {
        val lo = secToMs(a)
        val hi = secToMs(b)
        return minOf(lo, hi)..maxOf(lo, hi)
    }

    private fun ms(a: Int, b: Int): IntRange {
        val lo = secToMs(a).toInt()
        val hi = secToMs(b).toInt()
        return minOf(lo, hi)..maxOf(lo, hi)
    }

    /**
     * 秒 → 毫秒。用户填多少就是多少，只做两件必要的兜底：
     * 负数当 0；超大值夹到 24 小时（再大乘 1000 会整数溢出）。
     */
    private fun secToMs(sec: Int): Long = sec.coerceIn(0, MAX_SEC).toLong() * 1000L

    private fun intRange(a: Int, b: Int, min: Int, max: Int): IntRange {
        val lo = a.coerceIn(min, max)
        val hi = b.coerceIn(min, max)
        return minOf(lo, hi)..maxOf(lo, hi)
    }

    companion object {
        /** 24 小时。纯粹是防空值/防溢出，正常用不到 */
        const val MAX_SEC = 86_400

        /** 默认值 = 原来的固定行为，装上就是这个手感 */
        val DEFAULT = Rhythm(
            preMin = 0, preMax = 3,
            winMin = 0, winMax = 1,
            settleMin = 0, settleMax = 4,
            captainRestMin = 0, captainRestMax = 20,
            restEveryMin = 20, restEveryMax = 30,
            restMin = 60, restMax = 240
        )

        /** 队友在等、想连贯刷：几乎不停 */
        val FAST = DEFAULT.copy(
            preMin = 0, preMax = 1,
            winMin = 0, winMax = 1,
            settleMin = 0, settleMax = 2,
            captainRestMin = 0, captainRestMax = 2,
            restEveryMin = 40, restEveryMax = 60,
            restMin = 10, restMax = 30
        )

        /** 稳妥一点，间隔拉长 */
        val SLOW = DEFAULT.copy(
            preMin = 1, preMax = 4,
            winMin = 0, winMax = 2,
            settleMin = 1, settleMax = 5,
            captainRestMin = 5, captainRestMax = 30,
            restEveryMin = 15, restEveryMax = 25,
            restMin = 120, restMax = 300
        )
    }
}
