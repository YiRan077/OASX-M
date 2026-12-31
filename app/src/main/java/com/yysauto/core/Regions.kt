package com.yysauto.core

import android.graphics.Rect

/**
 * 允许点击的“有效区域”。默认避开顶部状态/悬浮窗带和底部手势带。
 * 每次取区域前都会 [sync] 一下，保证横竖屏/不同分辨率下比例算对。
 */
object Regions {

    @Volatile
    var screenW: Int = 1080

    @Volatile
    var screenH: Int = 1920

    fun update(w: Int, h: Int) {
        screenW = w
        screenH = h
    }

    /**
     * 跟当前取帧尺寸对齐（真机横竖屏切换时，服务不一定能及时收到配置变化）。
     * 真实屏尺寸 = 采集尺寸 / scale。
     */
    fun sync() {
        val g = com.yysauto.service.Capture.grabber
        val s = g.scale
        if (s <= 0f || g.width <= 0 || g.height <= 0) return
        val w = (g.width / s).toInt()
        val h = (g.height / s).toInt()
        if (w > 0 && h > 0 && (w != screenW || h != screenH)) update(w, h)
    }

    /** 有效区域：横向几乎全宽，纵向避开头尾边缘，防止误触系统栏 */
    fun forClick(): Rect {
        sync()
        val top = (screenH * 0.16f).toInt()
        val bottom = (screenH * 0.97f).toInt()
        return Rect((screenW * 0.02f).toInt(), top, (screenW * 0.98f).toInt(), bottom)
    }

    /**
     * 左下角那一块（自动/自动挑战/语音/聊天/倍速/式神录）。
     * 用户明确说过这里是禁区：点这里会改战斗设置，脚本千万不要碰。
     */
    fun isLeftBottom(x: Int, y: Int): Boolean {
        sync()
        return x < screenW * 0.20f && y > screenH * 0.50f
    }

    /** 禁止点击区域（游戏界面上的固定功能按钮） */
    fun hudRects(): List<Rect> {
        sync()
        return listOf(
            // 左下角整块：自动/语音/表情/倍速/阵容
            Rect(0, (screenH * 0.52f).toInt(), (screenW * 0.155f).toInt(), screenH),
            // 底部中间聊天/表情条
            Rect(
                (screenW * 0.30f).toInt(), (screenH * 0.88f).toInt(),
                (screenW * 0.68f).toInt(), (screenH * 0.97f).toInt()
            ),
            // 右下角阵容、式神头像
            Rect(
                (screenW * 0.84f).toInt(), (screenH * 0.56f).toInt(),
                (screenW * 0.99f).toInt(), (screenH * 0.96f).toInt()
            ),
            // 活动页底部功能栏：阵容 / 五倍 / 自动 / 喂食小纸人（以及左边的阴阳术、队伍预设等）
            eventActionBar(),
            // 中下部那排队友头像：点开就是个人资料，一开就卡住
            avatarZone()
        )
    }

    /**
     * 活动页底部功能栏的禁区。
     *
     * 用户实测：结算界面的盲点区以前一直盖到 x=0.84W，而活动页底栏正好在
     * 屏幕右下角，结算页一消失、落点就压到「阵容 / 五倍 / 自动 / 纸人」上，
     * 于是莫名其妙打开阵容准备页、五倍勾玉确认框或者喂食小纸人。
     *
     * 按短边锚定，取两种布局的保守并集。安可合战 1280×606 的“牌札加成”
     * 已到离右约 0.83s、离底约 0.20s，旧的 0.70s × 0.18s 漏掉了它。
     * 这是给盲点用的禁区；活动挑战只点经识别、重新确认过的按钮内侧。
     */
    fun eventActionBar(): Rect {
        sync()
        val short = minOf(screenW, screenH)
        val left = (screenW - short * 0.93f).toInt().coerceIn(0, screenW)
        val top = (screenH - short * 0.26f).toInt().coerceIn(0, screenH)
        val right = (screenW - short * 0.24f).toInt().coerceIn(left, screenW)
        return Rect(left, top, right, screenH)
    }

    /**
     * 右下角“挑战”菱形按钮（御魂组队房间）。
     *
     * **一律以“短边”为基准、从右下角量起。** 玩游戏横竖屏比例千差万别
     * （16:9 / 18:9 / 19.5:9 / 21:9），阴阳师的 UI 是**贴着右下角、按短边等比缩放**的，
     * 所以任何“距右边 = 0.19 × 屏宽”“y = 0.90 × 屏高”这种写法都只在某一种比例上成立：
     *   · 按屏宽百分比：16:9 对、19:9 偏左；
     *   · 按屏高百分比：19:9 对、16:9 偏下。
     * 这两种写法之前都试过，换一台手机就得重新调，属于死路。
     *
     * 改成“距右 k×短边、距下 k×短边”之后，短边就是 UI 的缩放基准，
     * 屏幕再长再宽，按钮到两条边的像素距离都只跟短边有关，**天然跨比例**。
     *
     * 实测基准（1280x606 的真机截图，短边 606）：
     *   菱形金色描边 bbox (1182,496)-(1276,595)，95x94，宽高比 1.01
     *   中心 (1229,542)，距右 51px = 0.0842s，距下 64px = 0.1056s
     */
    private const val BTN_FROM_RIGHT_S = 0.0842f
    private const val BTN_FROM_BOTTOM_S = 0.1056f

    /** 挑战按钮的尺寸（相对短边），实测 95x94 / 606 ≈ 0.157 */
    private const val BTN_HALF_W_S = 0.0800f
    private const val BTN_HALF_H_S = 0.0800f

    fun challengePoint(): Pair<Int, Int> {
        sync()
        // 短边 = 游戏 UI 的缩放基准。横屏时短边是高度（正常情况）；
        // 万一真拿到竖屏尺寸（转屏瞬间），用短边算才不至于把按钮算到屏幕外面去。
        val short = minOf(screenW, screenH)
        val x = (screenW - short * BTN_FROM_RIGHT_S).toInt()
        val y = (screenH - short * BTN_FROM_BOTTOM_S).toInt()
        return x to y
    }

    /**
     * 点挑战按钮的落点框：菱形上半部，落点在里面高斯随机。
     * 特意上提一点，避开底部那个“x8”道具角标（点角标会弹道具详情把流程卡住）。
     */
    fun challengeTapBox(): Rect = challengeTapBoxOf(challengePoint())

    fun challengeTapBoxOf(center: Pair<Int, Int>): Rect {
        sync()
        val short = minOf(screenW, screenH)
        val hw = (short * 0.045f).toInt().coerceAtLeast(8)
        val hh = (short * 0.045f).toInt().coerceAtLeast(8)
        val cx = center.first
        val cy = center.second - (short * 0.020f).toInt()
        return Rect(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    /** 挑战按钮的取色框（判断灰/亮），覆盖整个菱形 */
    fun challengeBox(): Rect {
        sync()
        val short = minOf(screenW, screenH)
        val cx = (screenW - short * BTN_FROM_RIGHT_S).toInt()
        val cy = (screenH - short * BTN_FROM_BOTTOM_S).toInt()
        val hw = (short * BTN_HALF_W_S).toInt().coerceAtLeast(6)
        val hh = (short * BTN_HALF_H_S).toInt().coerceAtLeast(6)
        return Rect(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    /**
     * 挑战按钮的**搜索区**（给图标匹配用），返回相对坐标。
     *
     * 这里必须按短边算，不能写死 0.78/0.72 这种画面比例：
     * 画面比例一变，同样的分数就框到别的地方去了。实测 1280x606 上按钮占
     * y 0.82~0.98，而 1280x720 上同一个按钮占 y 0.815~0.972 —— 只有在
     * “短边百分比”这套坐标里两者才重合。写死 0.72 起搜会在 720 高时
     * 把按钮上半截切出搜索区，NCC 直接掉到认不到。
     */
    fun challengeSearchFrac(): android.graphics.RectF {
        sync()
        val short = minOf(screenW, screenH).toFloat().coerceAtLeast(1f)
        val w = screenW.toFloat().coerceAtLeast(1f)
        val h = screenH.toFloat().coerceAtLeast(1f)
        // 从右下角量 0.26s × 0.30s 的方块，足够罩住按钮本体（按钮 0.157s 见方）
        val left = ((w - short * 0.26f) / w).coerceIn(0f, 1f)
        val top = ((h - short * 0.30f) / h).coerceIn(0f, 1f)
        return android.graphics.RectF(left, top, 1f, 1f)
    }

    /**
     * 挑战按钮的**找色区**（给“颜色定位”用），返回真实屏幕 Rect。
     *
     * 比模板匹配稳的地方：颜色只依赖“金色”这个物理特征，跟屏幕尺寸、
     * 刘海比例、渲染缩放全都无关。实测把同一张 3040x1440 截图缩成
     * 960x540 / 1280x720 / 1440x720 / 1600x720 / 1920x909 / 3040x1440
     * 六种分辨率，金色块全都能找到，中心距右边 0.070~0.088·短边、
     * 距下边 0.099~0.106·短边，非常稳定。
     *
     * 区域取右下角 0.30s × 0.34s 的方块：足够罩住按钮（0.157s 见方），
     * 又不会把左边“自动挑战”“阵容”那一排金色图标圈进来。
     */
    fun challengeColorZone(): Rect {
        sync()
        val short = minOf(screenW, screenH)
        return Rect(
            (screenW - short * 0.30f).toInt().coerceIn(0, screenW),
            (screenH - short * 0.34f).toInt().coerceIn(0, screenH),
            screenW,
            screenH
        )
    }

    /**
     * 活动页挑战纸面不一定贴着物理屏幕右沿。安可合战 1280×606 上，
     * 模板左上角约 (1076,468)，旧搜索从 x≈1098 开始，整个模板无法对齐。
     * ROI 限制的是模板左上角，不是按钮中心，必须给左边留出按钮半宽与侧边留白。
     */
    fun eventChallengeSearchFrac(w: Int, h: Int): android.graphics.RectF {
        val short = minOf(w, h).toFloat()
        return android.graphics.RectF(1f - short * 0.42f / w, 1f - short * 0.34f / h, 1f, 1f)
    }

    /** 搜得稍宽，点击候选的中心仍必须在挑战热区，不认左侧功能栏或下方消耗图标。 */
    fun isEventChallengeCenter(x: Int, y: Int, w: Int, h: Int): Boolean {
        val short = minOf(w, h).toFloat()
        return (w - x).toFloat() in short * 0.035f..short * 0.34f &&
            (h - y).toFloat() in short * 0.065f..short * 0.26f
    }

    /** 御魂单刷的“组队”和“挑战”是两颗菱形，只在右侧那颗附近比对。 */
    fun soloOrochiChallengeSearchFrac(w: Int, h: Int): android.graphics.RectF =
        android.graphics.RectF(1f - minOf(w, h) * 0.26f / w, 0.72f, 1f, 1f)

    fun isSoloOrochiChallengeCenter(x: Int, y: Int, w: Int, h: Int): Boolean =
        isEventChallengeCenter(x, y, w, h) && w - x <= minOf(w, h) * 0.20f

    /**
     * 胜利界面点哪儿：底部那行“点击屏幕继续”一带。
     * 千万别点屏幕中间 —— 那里是队友头像，点开会弹个人资料，流程就卡住了。
     */
    fun continueBar(): Rect {
        sync()
        val bar = eventActionBar()
        return Rect(
            (screenW * 0.32f).toInt(),
            (screenH * 0.88f).toInt(),
            minOf((screenW * 0.68f).toInt(), bar.left - barLeftPad()),
            (screenH * 0.97f).toInt()
        )
    }

    /**
     * “点击屏幕继续”的安全落点区：**底部那一条**，横向放宽到接近全宽。
     *
     * 这里踩过坑：以前用的是屏幕正中一块（x 26%~74%，y 42%~84%），
     * 而御魂胜利/结算界面的队友头像正好排在那里，兜底乱点三下两下就把
     * 队友资料点出来了。现在只在“点击屏幕继续”那行字所在的下方带里点，
     * 避开中间的头像区和左侧的自动/阵容键。
     *
     * 右侧以前只到 0.78W，但真机上那行“点击屏幕继续”经常排在最右下
     * （用户截图里在 x≈82%、y≈95%），点在 0.78W 就点空了。这句提示的意思是
     * 整屏可点，点哪儿都行，所以放宽到 0.93W；避开最右边是因为那里偶尔有
     * 分享/关闭小按钮，点上去会弹窗。
     */
    fun advanceZone(): Rect {
        sync()
        val bar = eventActionBar()
        return Rect(
            (screenW * 0.24f).toInt(),
            (screenH * 0.86f).toInt(),
            minOf((screenW * 0.93f).toInt(), bar.left - barLeftPad()),
            (screenH * 0.965f).toInt()
        )
    }

    /**
     * 队友头像带：屏幕中下部那一排头像。点上去会弹个人资料把流程卡死，
     * 所以任何“随手点一下”都要躲开这里。
     */
    fun avatarZone(): Rect {
        sync()
        return Rect(
            (screenW * 0.16f).toInt(),
            (screenH * 0.40f).toInt(),
            (screenW * 0.84f).toInt(),
            (screenH * 0.845f).toInt()
        )
    }

    /**
     * 结算界面点哪儿：**奖励格子红框外面**那一条（框底以下到“点击屏幕继续”那行之间）。
     * 框里全是道具卡，点上去会弹道具详情把流程卡住，所以只在框外点。
     */
    fun settleZone(): Rect {
        sync()
        val bar = eventActionBar()
        return Rect(
            (screenW * 0.20f).toInt(),
            (screenH * 0.85f).toInt(),
            minOf((screenW * 0.84f).toInt(), bar.left - barLeftPad()),
            (screenH * 0.965f).toInt()
        )
    }

    /** 盲点区离底栏再留一点空隙，避免落在图标的边缘热区上 */
    private fun barLeftPad(): Int =
        (minOf(screenW, screenH) * 0.01f).toInt().coerceAtLeast(6)
}
