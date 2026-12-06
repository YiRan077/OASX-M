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
            // 中下部那排队友头像：点开就是个人资料，一开就卡住
            avatarZone()
        )
    }

    /**
     * 右下角“挑战”菱形按钮。
     *
     * 为什么不用百分比：不同手机屏幕比例不一样（16:9 / 19:9 / 21:9），
     * 阴阳师的 UI 是**贴着右下角、按屏幕高度缩放**的，所以按钮中心到右边缘的距离
     * 应该用“屏幕高”来量，而不是用“屏幕宽”的百分比。写死百分比在老手机上对、
     * 在新手机上就偏出去（实测 3040x1440 那台偏了 45px，于是怎么点都不开战）。
     *
     * 实测基准（1280x606 的截图，对应 3040x1440）：
     *   菱形金色描边 x 1117..1211、y 497..595，中心 (1164, 546)
     *   距右边 = 1280-1164 = 116 = 0.1914 × 屏幕高
     *   纵向   = 546 / 606 = 0.9010 × 屏幕高
     * 换成“距右 0.1914H、距上 0.901H”之后，任何比例的手机都贴着右下角落在按钮上。
     */
    private const val BTN_FROM_RIGHT_H = 0.1914f
    private const val BTN_FROM_TOP_H = 0.9010f

    fun challengePoint(): Pair<Int, Int> {
        sync()
        // 短边 = 游戏 UI 的缩放基准。横屏时短边是高度（正常情况）；
        // 万一真拿到竖屏尺寸（转屏瞬间），用短边算才不至于把按钮算到屏幕外面去。
        val short = minOf(screenW, screenH)
        val x = (screenW - short * BTN_FROM_RIGHT_H).toInt()
        val y = (screenH * BTN_FROM_TOP_H).toInt()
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
        val cx = (screenW - short * BTN_FROM_RIGHT_H).toInt()
        val cy = (screenH * BTN_FROM_TOP_H).toInt()
        val hw = (short * 0.078f).toInt()
        val hh = (short * 0.081f).toInt()
        return Rect(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    /**
     * 胜利界面点哪儿：底部那行“点击屏幕继续”一带。
     * 千万别点屏幕中间 —— 那里是队友头像，点开会弹个人资料，流程就卡住了。
     */
    fun continueBar(): Rect {
        sync()
        return Rect(
            (screenW * 0.32f).toInt(),
            (screenH * 0.88f).toInt(),
            (screenW * 0.68f).toInt(),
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
        return Rect(
            (screenW * 0.24f).toInt(),
            (screenH * 0.86f).toInt(),
            (screenW * 0.93f).toInt(),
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
        return Rect(
            (screenW * 0.20f).toInt(),
            (screenH * 0.85f).toInt(),
            (screenW * 0.84f).toInt(),
            (screenH * 0.965f).toInt()
        )
    }
}

