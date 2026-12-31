package com.yysauto.core

import android.graphics.RectF
import com.yysauto.util.Mode

/**
 * 全部可调参数集中在这里。按需求“去掉繁杂设置”，界面上只需要模式 + 次数。
 */
object Tuning {

    /**
     * 当前生效的节奏设置。启动时由 Engine 从 Prefs 读进来，
     * 面板改了也会立刻写这里，跑着的时候改也能对上（下一次取值就生效）。
     */
    @Volatile
    var rhythm: Rhythm = Rhythm.DEFAULT

    /** 挑战前随机等待（毫秒） */
    fun preChallenge(mode: String): IntRange = rhythm.preMs()

    /** 胜利界面（鼓）出现后，点“继续”之前的随机等待 */
    val winClickMs: IntRange
        get() = rhythm.winMs()

    /** 结算界面（福袋）出现后，点“继续”之前的随机等待 */
    fun settleClickMs(mode: String): IntRange = rhythm.settleMs(mode)

    /** 每刷多少场休息一次（默认 20~30 场，可调） */
    val restEveryRounds: IntRange
        get() = rhythm.restEvery()

    /** 一次休息多久（默认 1~4 分钟，可调） */
    val restDurationMs: LongRange
        get() = rhythm.restMs()

    /** 队长每次战斗后的随机休息（默认 0~20 秒，可调） */
    val captainRestMs: LongRange
        get() = rhythm.captainRestMs()

    /** 识图轮询间隔（毫秒），随机化避免固定帧率特征 */
    val pollMs = 320..880

    /** 等胜利界面（鼓）的上限：队员要等队友打完，给足时间 */
    fun winTimeoutMs(mode: String): Long = when (mode) {
        Mode.OROCHI_MEMBER -> 360_000L
        Mode.OROCHI_CAPTAIN -> 240_000L
        else -> 150_000L
    }

    /** 胜利界面点掉之后，等结算界面（福袋）的上限 */
    const val BAG_TIMEOUT_MS = 45_000L

    /** 爬塔：战斗结束到结算按钮出现的等待上限 */
    const val SETTLE_TIMEOUT_MS = 150_000L

    /** 开战按钮出现等待上限 */
    const val CHALLENGE_TIMEOUT_MS = 40_000L

    /** 等“挑战”按钮由灰变亮的上限（没队友/没准备好时会一直是灰的） */
    const val CHALLENGE_READY_TIMEOUT_MS = 180_000L

    /**
     * 图标相似度阈值：同界面实测 ~1.0，其它界面最高 0.57，
     * 所以 0.72 太松了 —— 准备页的式神头像、装饰花纹都能混进来。
     * 收到 0.80：仍然给真图标留足余量，但把闲杂图案挡在外面。
     */
    const val ICON_THRESHOLD = 0.80f

    /** 右下角挑战按钮要求更严，避免把式神头像认成按钮 */
    const val ICON_THRESHOLD_STRICT = 0.84f

    /**
     * 活动页（爬塔）挑战按钮的阈值，比别处松一点。
     *
     * 原因：这个模板只能从玩家截图上裁，而不同截图的分辨率、压缩、
     * 缩放算法都不一样，同一张图重新采样一次，NCC 就会掉几个点。
     * 实测用户的活动页截图上，正确位置的分数是 **0.784**，
     * 按 0.80 的通用阈值就差一点点认不到（日志里表现为
     * 「按文字认到挑战按钮」—— 是 OCR 兜底救回来的）。
     *
     * 敢放松的依据是**区分度极大**：同一帧里正确位置 0.784，
     * 第二名只有 0.324，差了 0.46。再加上活动页的搜索区只有右下角
     * 一小块（0.30s × 0.34s），“组队”那种同样是奶油色的按钮离得也远，
     * 所以 0.72 这条线既不会漏，也不会认错。
     */
    const val ICON_THRESHOLD_EVENT = 0.72f

    /** 御魂单刷专用模板，只作右下角的额外兜底，不降低活动模板阈值。 */
    const val ICON_THRESHOLD_SOLO_OROCHI = 0.80f

    /** 胜利鼓图标大概出现的位置（相对坐标） */
    val ROI_WIN = RectF(0.16f, 0.02f, 0.74f, 0.46f)

    /** 结算福袋图标大概出现的位置 */
    /**
     * 结算福袋可能出现的位置。
     *
     * 渠道服和官服的排版不一样：官服福袋基本居中，渠道服会偏到右下，
     * 原来右边界 0.76 会把靠右的福袋整个排除在搜索范围外，直接认不到。
     * 现在放宽到 0.94，纵向也放宽一点（福袋贴底时上半部分才在画面里）。
     */
    val ROI_SETTLE = RectF(0.18f, 0.30f, 0.94f, 0.99f)

    /** 右下角“挑战”菱形按钮：只认贴边那一小块 */
    /**
     * 【已废弃】右下角“挑战”按钮的搜索区。
     *
     * 不要再用写死画面百分比的做法：屏幕比例一变，同样的百分比就框到别处。
     * 现在统一由 Regions 按**短边**锚定：
     *   · 御魂房间 → Regions.challengeSearchFrac()
     *   · 活动爬塔 → Regions.eventChallengeSearchFrac()
     * 两个函数都保证任何屏幕比例下搜索区都贴着右下角按钮。
     */
    @Deprecated("改用 Regions.challengeSearchFrac() / eventChallengeSearchFrac()")
    val ROI_CHALLENGE = RectF(0.78f, 0.72f, 1.0f, 1.0f)

    /** 【已废弃】活动页“挑战”按钮搜索区，见 [ROI_CHALLENGE] 的说明 */
    @Deprecated("改用 Regions.eventChallengeSearchFrac()")
    val ROI_EVENT_CHALLENGE = RectF(0.80f, 0.72f, 1.0f, 1.0f)

    /** 单次点击的按压时长（毫秒），真人一般在 40~120 */
    val pressMs = 40..120

    /**
     * 故意不再做“多按一下”的手抖。
     *
     * 以前点完按钮会再以 6% 概率补点同一位置。活动页按钮点下去常常会立刻
     * 切界面（进准备页、进战斗），这一下补点就落到新界面的别处；用户实测
     * 点到过活动页底栏的「阵容 / 五倍 / 自动 / 喂食小纸人」。宁可少一点
     * 拟人随机，也不能在切屏瞬间乱点。
     */
    @Deprecated("切屏后补点会误触新界面，已停用")
    const val EXTRA_TAP_CHANCE = 0.0
    const val EXTRA_PAUSE_CHANCE = 0.10
    val MICRO_PAUSE_MS = 380..1900

    /**
     * 参考 OASX 的 `random_sleep_probability` / `random_delay(2.0, 6.0)`：
     * 每场结束有 5% 概率“人走开了一下”，多停 2~6 秒再继续。
     */
    const val MID_PAUSE_CHANCE = 0.05
    val MID_PAUSE_MS = 2_000..6_000

    /** 等开战按钮时偶尔顺手点一下（只在准备页，不会点到战斗里） */
    const val IDLE_TAP_CHANCE = 0.10

    /** 连续多少次识别不到目标就认为卡住 */
    const val STUCK_OCR_ROUNDS = 90

    /** 结算后等界面刷新的兜底（随机，别每次都一样） */
    val AFTER_SETTLE_GRACE_MS = 800..2_200
}
