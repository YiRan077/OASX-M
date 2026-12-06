package com.yysauto.vision

import com.yysauto.util.Mode

enum class Target { CHALLENGE, SETTLE, FATAL }

/**
 * 按钮词表。游戏文案微调时改这里即可，不用动逻辑。
 * 匹配规则：包含 + 短词容错（允许 1 个字识别错，例如“结算”识别成“结箅”）。
 */
object Keywords {

    private val challenge = listOf(
        "挑战", "开战", "开始战斗", "再次挑战", "立刻挑战", "立即挑战", "出发", "出战", "进入战斗",
        // 活动爬塔会有一步“式神准备”，那个“准备”按钮也是开战
        "准备", "准备战斗", "开始挑战"
    )

    /**
     * 结算按钮。注意别放“确定/确认/完成/继续”这种到处都有的词，
     * 之前就是它在战斗里被误认，导致没到结算就点了一下。
     */
    private val settle = listOf(
        "结算", "再次挑战", "继续挑战", "下一场"
    )

    private val fatal = listOf(
        "体力不足", "体力耗尽", "挑战次数不足", "次数不足", "道具不足", "勾玉不足"
    )

    fun allowed(mode: String): List<Target> = when (mode) {
        // 队员只靠认图（胜利鼓/结算福袋），文字只用来抓“体力不足”
        Mode.OROCHI_MEMBER -> listOf(Target.FATAL)
        else -> listOf(Target.FATAL, Target.SETTLE, Target.CHALLENGE)
    }

    /** 该模式下用来找按钮的词表 */
    fun wordsFor(target: Target, mode: String): List<String> = when (target) {
        Target.CHALLENGE -> challenge
        Target.SETTLE -> settle
        Target.FATAL -> fatal
    }

    fun match(label: String, target: Target, mode: String): Boolean {
        val text = label.replace(" ", "")
        // “自动挑战/挑战次数/无法挑战”这些也含“挑战”，但不是开战按钮，必须排除
        if (target == Target.CHALLENGE && decoy.any { text.contains(it) }) return false
        return wordsFor(target, mode).any { word -> fuzzy(text, word) }
    }

    /** 命中时返回对应 Target，按 fatal → settle → challenge 优先 */
    fun classify(label: String, mode: String): Target? {
        for (t in allowed(mode)) if (match(label, t, mode)) return t
        return null
    }

    /** 含这些词的都不是按钮本身 */
    private val decoy = listOf("自动", "次数", "不可", "无法", "剩余", "消耗", "上限", "已达", "奖励")

    /** 队长结算后那个“是否邀请队友继续进行战斗？”的弹窗 */
    private val continueDialog = listOf("邀请队友", "继续进行战斗", "继续战斗", "是否邀请")

    /** 弹窗里的确认按钮 */
    fun isContinueDialog(label: String): Boolean {
        val text = label.replace(" ", "")
        return continueDialog.any { text.contains(it) }
    }

    fun isConfirmButton(label: String): Boolean {
        val text = label.replace(" ", "")
        return text == "确定" || text == "确认" || text == "確認"
    }

    /** 允许出现在“挑战”前面的修饰词（“再次挑战”这类按钮是真按钮） */
    private val okPrefix = setOf("再次", "立即", "立刻", "继续", "马上", "点击", "前往", "免费")

    private fun fuzzy(text: String, word: String): Boolean {
        if (text == word) return true
        if (word.length >= 3) {
            if (text.contains(word)) return true
            if (text.length >= word.length - 1) return distance(text.take(word.length), word) <= 1
            return false
        }
        // 两字词（挑战/开战/结算…）：不接受“自动挑战”这种前缀，只接受白名单前缀
        if (text.length == 2) return distance(text, word) <= 1
        if (text.endsWith(word) && text.length <= 4) return text.dropLast(word.length) in okPrefix
        return false
    }

    private fun distance(a: String, b: String): Int {
        if (a == b) return 0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(
                    dp[j] + 1,
                    dp[j - 1] + 1,
                    prev + if (a[i - 1] == b[j - 1]) 0 else 1
                )
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
