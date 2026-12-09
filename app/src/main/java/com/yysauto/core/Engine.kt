package com.yysauto.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.yysauto.service.AutoAccessibilityService
import com.yysauto.service.Capture
import com.yysauto.util.Logs
import com.yysauto.util.Mode
import com.yysauto.util.Prefs.rhythm
import com.yysauto.vision.Gray
import com.yysauto.vision.Hit
import com.yysauto.vision.IconMatch
import com.yysauto.vision.Keywords
import com.yysauto.vision.Ocr
import com.yysauto.vision.Target
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * 刷取引擎。
 *
 * 御魂（队长/队员）走“认图”这一条路：
 *   战斗结束 → 认到胜利鼓 → 随机 0~1 秒点一下屏幕继续
 *           → 认到结算福袋 → 随机 0~4 秒再点一下 → 算一场完成
 * 认不到就只等，绝不乱点（之前就是乱点把界面点飞了）。
 *
 * 爬塔走原来的按钮识别：认到“挑战/开战”点进去，打完再认结算按钮。
 */
class Engine(private val ctx: Context) {

    /**
     * 两次“顺手做一次 OCR”之间至少隔这么久。
     * 全屏 OCR 比认图慢一个数量级，轮询里混着做会把整轮拖得一顿一顿的。
     */
    private val OCR_GAP_MS = 2_200L

    @Volatile
    var running = false
        private set

    @Volatile
    var done = 0
        private set

    var total = 0
        private set

    var mode: String = Mode.DEFAULT

    @Volatile
    var status: String = "待机"
        private set

    var onUpdate: (() -> Unit)? = null

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private var lastChallenge: Rect? = null
    private var nextRestAt = 0

    // 图标模板按当前画面尺寸缓存，换分辨率/旋转时重建；每个图标存多个尺度，适配不同手机
    private var tplWin: List<Gray> = emptyList()
    private var tplSettle: List<Gray> = emptyList()
    private var tplChallenge: List<Gray> = emptyList()
    private var tplEventChallenge: List<Gray> = emptyList()
    private var tplW = -1
    private var tplH = -1

    fun start(mode: String, total: Int) {
        if (running) return
        if (!AutoAccessibilityService.ready) {
            Logs.add("没开无障碍点击服务，无法开始")
            return
        }
        if (!Capture.running) {
            Logs.add("录屏没开，无法识别画面")
            return
        }
        this.mode = mode
        this.total = total.coerceAtLeast(1)
        this.done = 0
        this.status = "启动中"
        Tuning.rhythm = ctx.rhythm
        this.nextRestAt = Tuning.restEveryRounds.random()
        running = true
        notifyUpdate()

        val initialIdle = Random.nextLong(400, 1600)
        job = scope.launch {
            Logs.add("开始：${Mode.label(mode)} ${this@Engine.total} 次")
            delay(initialIdle)
            try {
                when (mode) {
                    Mode.EVENT -> loopEvent()
                    Mode.OROCHI_CAPTAIN -> loopOrochi(captain = true)
                    Mode.OROCHI_MEMBER -> loopOrochi(captain = false)
                }
                if (done >= total) finish("已刷完 $done 次")
            } catch (_: CancellationException) {
                // 手动停止，状态已在 stop() 里写过
            } catch (t: Throwable) {
                finish("异常：${t.message}")
            } finally {
                running = false
                job = null
                notifyUpdate()
            }
        }
    }

    /** 手动停止：立即打断当前的等待 */
    fun stop(reason: String? = null) {
        if (!running) return
        running = false
        status = reason ?: "手动停止"
        Logs.add(status)
        job?.cancel()
        job = null
        notifyUpdate()
    }

    /**
     * 内部终止（识别失败/超时）。不取消协程，所有等待循环都会因 running=false 自己退出。
     */
    private fun finish(reason: String) {
        running = false
        status = reason
        Logs.add(reason)
        notifyUpdate()
    }

    private fun notifyUpdate() {
        onUpdate?.invoke()
    }

    // ---------------- 当期爬塔 ----------------

    private suspend fun loopEvent() {
        var sinceRest = 0
        if (!awaitGameFrame()) {
            if (running) finish("等不到游戏横屏画面，已停止")
            return
        }
        while (running && done < total) {
            if (!startBattle()) {
                if (running) finish("开战没点进去，已停止")
                return
            }

            // 结算界面和御魂通用：认胜利鼓 → 点一下；认结算福袋 → 再点一下
            if (!winThenSettle(timeoutMs = 120_000)) {
                if (running) finish("等不到结算界面，已停止")
                return
            }

            done++
            sinceRest++
            notifyUpdate()
            Logs.add("第 $done/$total 次完成")
            Human.delay(Tuning.AFTER_SETTLE_GRACE_MS)
            maybeMidPause()

            if (done >= total) return

            // 需求 2：每刷完随机 20~30 场休息 1~4 分钟，然后自动继续
            if (sinceRest >= nextRestAt) {
                rest(Tuning.restDurationMs.random(), "连续刷了 $sinceRest 场，休息")
                sinceRest = 0
                nextRestAt = Tuning.restEveryRounds.random()
            }
        }
    }

    /**
     * 一场打完之后的那几下：
     *   认到胜利鼓 → 随机 0~1 秒 → 点一下屏幕继续
     *   认到结算福袋 → 随机 0~4 秒 → 再点一下
     *
     * 胜利界面有时一闪就过去了，所以两个图标一起盯着：
     * 鼓没认到没关系，只要福袋认到就点。
     */
    private suspend fun winThenSettle(timeoutMs: Long = Tuning.winTimeoutMs(mode)): Boolean {
        // 打完是两屏：先“点击屏幕继续”（胜利），再是带福袋的结算，各点一下。
        // 节奏要点：正常路径只做“抓帧 + 认图”；OCR 又慢又贵，做多了整轮会一顿一顿的，
        // 所以只在“盯着一直没动静”时才做一次，两次之间至少隔 OCR_GAP_MS。
        val deadline = System.currentTimeMillis() + timeoutMs
        val enteredAt = System.currentTimeMillis()
        var winDone = false
        var textTaps = 0
        var lastTextTap = 0L
        var lastOcr = enteredAt
        // 活动模式专用：是否“真的离开过活动页”。
        // 打完会回到活动页，所以“又看到挑战按钮”本身就意味着这场结束了 ——
        // 但必须要求先离开过，否则开战没点进去时会凭空记一场（假场次）。
        var leftEventPage = mode != Mode.EVENT
        var lastPageCheck = 0L
        status = "等胜利/结算"
        notifyUpdate()
        while (running && System.currentTimeMillis() < deadline) {
            val (win, bag) = findIcons()
            if (win != null && !winDone) {
                // 保险丝：如果这帧其实还在准备页，那“鼓”八成是装饰/头像认岔了。
                // 宁可多等一帧，也不能在准备页点一下、白记一场。
                if (looksLikePrepPage()) {
                    Logs.add("这帧像准备页，胜利图案先不信")
                    delay(400)
                    continue
                }
                Logs.add("认到胜利界面")
                status = "胜利→继续"
                notifyUpdate()
                Human.delay(Tuning.winClickMs)
                // 胜利界面：直接点鼓身上（鼓就是那屏的“继续”热区，也绝不会碰到队友头像）
                tap(win)
                winDone = true
                // 胜利屏切到结算屏一般一下就过，等太久反而拖慢整轮
                delay(500)
                continue
            }
            if (bag != null) {
                // 同理：准备页右下角那个“挑战”菱形，误认成福袋就会白记一场
                if (looksLikePrepPage()) {
                    Logs.add("这帧像准备页，结算图案先不信")
                    delay(400)
                    continue
                }
                Logs.add("认到结算界面")
                status = "结算→继续"
                notifyUpdate()
                Human.delay(Tuning.settleClickMs(mode))
                settleAndConfirm()
                // 队长还会弹“是否邀请队友继续进行战斗？”，点确定继续
                confirmTeamContinue()
                return true
            }

            val now = System.currentTimeMillis()

            // ---- 活动模式的“回到活动页就算打完”----
            //
            // 用户实测卡死现象：战斗打完、胜利屏点掉之后，画面直接回到契灵讨伐
            // 那种活动页，而这里认不到福袋、也没有“点击屏幕继续”了，于是一直
            // 空等到 120 秒超时，界面上就停在「胜利→继续」不动。
            //
            // 判据用“挑战按钮又出现了” —— 它是活动页独有的、且每期换皮也不变
            // （用户确认过图标模板是同一套），比认活动名、认背景可靠得多。
            // 前提是 leftEventPage：必须**先看到过非活动页**（=真的进过战斗），
            // 否则开战没成功时会立刻满足条件，凭空多记一场。
            if (mode == Mode.EVENT && now - lastPageCheck >= 900) {
                lastPageCheck = now
                if (findEventChallenge() != null) {
                    if (leftEventPage) {
                        Logs.add("已回到活动页，这场算完成")
                        return true
                    }
                } else {
                    leftEventPage = true
                }
            }

            if (now - lastOcr >= OCR_GAP_MS && now - enteredAt >= 3_000) {
                lastOcr = now
                val hits = rawHits()
                // 被误触开的资料面板：点旁边关掉，接着等
                if (hits.any { isProfileText(it.text) }) {
                    closeProfileIfAny(hits)
                    continue
                }
                // 回到活动页（文字版兜底）：模板万一对不上，靠页面上的固定词也能认出来。
                //
                // 这里必须排除“还看得见‘点击屏幕继续’”的情况：那句话只出现在
                // 胜利/结算屏上，有它就说明**还没打完**，不能算回到活动页。
                // 光靠 isEventPageText 是不够的 —— 结算界面上的道具名、背景字
                // 都可能被 OCR 拼出“挑战”之类，误判一次就白记一场。
                if (mode == Mode.EVENT && leftEventPage &&
                    promptHit(hits) == null && isEventPageText(hits)
                ) {
                    Logs.add("已回到活动页（按文字认到），这场算完成")
                    return true
                }
                // 有的活动打完直接回活动页，没有结算屏：看到准备页就当这场结束。
                // 这里必须用严格版：宽松版只要出现“挑战”两个字就算准备页，
                // 而结算界面右下角那行“点击屏幕继续”附近很容易被 OCR 拼出“挑战”，
                // 一误判就直接 return true，等于把**没结算的这场**当成打完了。
                if (winDone && isPrepPageStrict(hits)) {
                    Logs.add("打完直接回到准备页，这场算完成")
                    return true
                }
                // 兜底：那行“点击屏幕继续”就是打完的那屏。
                // 真机战斗里也偶尔会把别的字认成这样，所以要求：不在战斗界面 + 连续两次确认。
                //
                // 【重要】这里以前带了 !winDone 条件，结果是个死锁：
                // 胜利屏靠这句话点掉后 winDone 变 true，接着进结算屏，
                // 如果福袋没认到（底部被屏幕边缘切掉就会），这句话又被 !winDone 挡住，
                // 于是既不点也不退，一直挂到超时 —— 用户看到的就是“点完停在结算界面”。
                // 现在 winDone 之后照样允许靠这句话往下推。
                if (now - lastTextTap > 4_000) {
                    val prompt = promptHit(hits)
                    promptStreak = if (prompt != null) promptStreak + 1 else 0
                    if (prompt != null && promptStreak >= 2) {
                        textTaps++
                        promptStreak = 0
                        Logs.add("看到“${prompt.text}”，点它（第 $textTaps 次）")
                        status = if (textTaps <= 1) "胜利→继续" else "结算→继续"
                        notifyUpdate()
                        Human.delay(if (textTaps <= 1) Tuning.winClickMs else Tuning.settleClickMs(mode))
                        lastTextTap = now
                        if (textTaps <= 1) {
                            // 第一屏（胜利）：点一次就够，接着等结算。
                            // 渠道服这行字在右下角、官服在中间，位置不固定，
                            // 所以有识别框就直接点那行字本身，别用写死的区域。
                            Human.tapIn(prompt.rect, Capture.overlayRect)
                            winDone = true
                            continue
                        }
                        // 第二屏（结算）：点完要确认真的推进了
                        settleAndConfirm()
                        confirmTeamContinue()
                        return true
                    }
                }
            }
            delay(Tuning.pollMs.random().toLong())
        }
        return false
    }

    /**
     * 点结算并确认真的推进了：
     *   第 1 下点红框外面那一带；福袋还在就 OCR 看看是不是弹了提示，点提示；
     *   再不行就点安全区。三下都没推进也不再死等，按这场算完成，避免整轮停摆。
     *
     * 节奏要点：判断“推没推进”优先用认图（快），OCR 只在福袋还在的时候才做，
     * 否则每场白白多两次全屏 OCR，看起来就是一顿一顿的。
     */
    private suspend fun settleAndConfirm() {
        for (attempt in 0 until 3) {
            if (attempt == 0) {
                tapSettleZone()
            } else {
                // 【关键】补点之前必须重新确认“还停在结算页”。
                //
                // 以前这里是无条件点的，只要上一帧还认到福袋就继续点。问题是：
                //   · 福袋识别偶尔会抖动一下（背景、动画、掉帧都会影响分数）；
                //   · 结算页往往一下就过了，画面已经切回活动页；
                // 这时候再点 advanceZone，落点就压到游戏界面上了 ——
                // 用户实测被点开了「喂食小纸人」那种活动建筑，整轮直接卡住。
                // 现在只要看不到福袋、也看不到“点击屏幕继续”，就认为结算已经走了，
                // 立刻收手，一次多余的点都不发。
                val hits = runCatching { rawHits() }.getOrDefault(emptyList())
                if (hits.any { isProfileText(it.text) }) {
                    closeProfileIfAny(hits)
                    return
                }
                val prompt = promptHit(hits)
                val bagStill = findIcons().second != null
                if (prompt == null && !bagStill) {
                    // 结算页已经走了，这场就是完成了，别再点
                    return
                }
                if (prompt != null) Human.tapIn(prompt.rect, Capture.overlayRect)
                else Human.tapIn(Regions.advanceZone(), Capture.overlayRect)
                Logs.add("结算还没推进，换个位置再点（第 ${attempt + 1} 次）")
            }

            // 福袋消失 = 结算页走了，这就是成功，不用再 OCR
            if (waitBagGone(1_400)) return

            // 福袋还在：这时才值得花一次 OCR，看是不是弹了提示挡住
            val hits = runCatching { rawHits() }.getOrDefault(emptyList())
            if (hits.any { isProfileText(it.text) }) {
                closeProfileIfAny(hits)
                return
            }
            val prompt = promptHit(hits)
            if (prompt == null) {
                // 福袋没认到、也没提示：多半是认图的间隔，直接算推进
                return
            }
        }
        Logs.add("结算点了 3 次都没推进，先按这场算完成")
    }

    /** 盯着福袋看它什么时候消失（只认图，不 OCR） */
    private suspend fun waitBagGone(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val (_, bag) = findIcons()
            if (bag == null) return true
            delay(260)
        }
        return false
    }

    /** 连续几次看到“点击屏幕继续”，用来过滤战斗里的误识别 */
    private var promptStreak = 0

    /**
     * 找屏幕上那句“点击屏幕继续”。
     * 必须同时满足：整句几乎完整、不在战斗界面、在屏幕下半部分、字号像一句提示，
     * 否则战斗里随便一段文字都可能被认成它，点下去就出事了。
     */
    private fun promptHit(hits: List<Hit>): Hit? {
        if (hits.isEmpty()) return null
        if (isBattleFrame(hits)) return null
        val w = Regions.screenW
        val h = Regions.screenH
        return hits.filter { closeToContinue(it.text) }
            // 门槛别卡太死：渠道服那行“点击屏幕继续”在右下角，字号比官服小，
            // 用户截图里宽度只有屏幕的 7.8%，原来的 0.07 是贴着线过的，
            // 换台机器就可能认不到，直接漏掉这一屏。
            .filter { it.rect.width() >= w * 0.045f && it.rect.height() >= h * 0.010f }
            .filter { it.rect.centerY() >= h * 0.45f }
            .maxByOrNull { it.rect.width().toLong() * it.rect.height() }
    }

    /** 战斗界面的特征词：有这些就说明还在打，绝不点 */
    private fun isBattleFrame(hits: List<Hit>): Boolean = hits.any {
        val t = it.text.replace(" ", "")
        t == "自动" || t.contains("倍速") || t.contains("妖术") || t.contains("自动战斗") ||
            t.contains("鬼火")
    }

    /** 整句几乎就是“点击屏幕继续”，容错 1 个字 */
    private fun closeToContinue(label: String): Boolean {
        val t = label.replace(" ", "")
        if (t.length < 5 || t.length > 9) return false
        val targets = listOf("点击屏幕继续", "点击屏幕任意位置继续", "点击任意位置继续", "点击继续")
        return targets.any { if (t == it) true else distance(t, it) <= 1 }
    }

    private fun distance(a: String, b: String): Int {
        if (a == b) return 0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    /**
     * 兜底：点了结算区却还停在原页面（比如刚好点开道具详情弹窗），
     * 就再点一下它自己那句“点击屏幕继续”，把它推走。
     */
    private suspend fun tapContinuePromptIfAny() {
        delay(900)
        val p = promptHit(rawHits()) ?: return
        Logs.add("结算没推进，补点一下“${p.text}”")
        Human.tapIn(p.rect, Capture.overlayRect)
        delay(600)
    }

    /** 弹窗“是否邀请队友继续进行战斗？”→ 点“确定” */
    private suspend fun confirmTeamContinue(timeoutMs: Long = 10_000) {
        val end = System.currentTimeMillis() + timeoutMs
        var tapped = false
        while (running && System.currentTimeMillis() < end) {
            val hits = rawHits()
            if (hits.isEmpty()) {
                delay(600)
                continue
            }
            if (hits.none { Keywords.isContinueDialog(it.text) }) return
            if (!tapped) {
                val ok = hits.firstOrNull { Keywords.isConfirmButton(it.text) }
                if (ok != null) {
                    Logs.add("点掉“继续战斗”确认框")
                    Human.delay(Tuning.winClickMs)
                    tap(ok.rect)
                    tapped = true
                }
            }
            delay(700)
        }
    }

    // ---------------- 御魂（队长 / 队员） ----------------

    private suspend fun loopOrochi(captain: Boolean) {
        if (!awaitGameFrame()) {
            if (running) finish("等不到游戏横屏画面，已停止")
            return
        }
        while (running && done < total) {
            if (captain) {
                if (!startBattle()) {
                    if (running) finish("开战没点进去，已停止")
                    return
                }
            }

            // 胜利鼓 → 点一下；结算福袋 → 再点一下（鼓一闪而过也没关系）
            if (!winThenSettle()) {
                if (running) finish("等不到结算界面，已停止")
                return
            }

            done++
            notifyUpdate()
            Logs.add("第 $done/$total 次完成")
            Human.delay(Tuning.AFTER_SETTLE_GRACE_MS)
            maybeMidPause()

            if (done >= total) return

            // 需求 7：队长每次都有 0~1 分钟随机休息
            if (captain) rest(Tuning.captainRestMs.random(), "队长随机放松一下")
        }
    }

    // ---------------- 认图 ----------------

    private enum class Kind { WIN, SETTLE, CHALLENGE }

    /**
     * 准备（或复用）模板。
     *
     * 缓存键必须带上**宽**：只按高度判断的话，横屏转竖屏后高度没变（606 和 1280 都会
     * 触发一次，但旋转中间态可能高度不变、宽度变化），模板尺寸就和画面对不上，
     * 后面 ROI 夹取会算出非法区间直接崩。宽高都记，任何变化都重建。
     */
    private suspend fun ensureTemplates(bmp: Bitmap): Array<List<Gray>> = withContext(Dispatchers.Default) {
        if (tplW != bmp.width || tplH != bmp.height) {
            tplWin = IconMatch.prepareMulti(ctx, "icon_win.png", bmp.height, bmp.width)
            tplSettle = IconMatch.prepareMulti(ctx, "icon_settle.png", bmp.height, bmp.width)
            tplChallenge = IconMatch.prepareMulti(ctx, "icon_challenge.png", bmp.height, bmp.width)
            // 活动挑战按钮：官方每期换皮、玩家截图比例也不统一，
            // 用放宽的尺度组，避免「图标就在屏幕上却永远认不到」。
            tplEventChallenge = IconMatch.prepareMulti(
                ctx, "icon_event_challenge.png", bmp.height, bmp.width, wide = true
            )
            tplW = bmp.width
            tplH = bmp.height
            val n = tplWin.size
            if (n == 0) Logs.add("图标模板加载失败（assets 缺失？）")
            else Logs.add("图标模板就绪 ${bmp.width}x${bmp.height}（尺度 $n 档）")
        }
        arrayOf(tplWin, tplSettle, tplChallenge, tplEventChallenge)
    }

    /**
     * 取一帧。竖屏帧直接丢掉。
     *
     * 游戏是横屏的：转屏瞬间（或系统界面短暂回来时）会取到 606x1280 这种竖屏画面，
     * 用它做匹配 ROI 全错位，还可能把模板缩放算歪、把识别跑崩。等横屏帧就好。
     */
    private fun frames(): Bitmap? {
        val b = Capture.grabber.grab() ?: return null
        if (b.height > b.width) return null
        return b
    }

    /**
     * 等一帧横屏游戏画面。
     *
     * 用户点“开始”时，手机大概率还停在 OASX-M 自己的竖屏界面上，
     * 这时取的帧是竖的、认不到任何东西。以前直接拿这种帧去匹配，
     * ROI 会算出非法区间把整轮跑崩（表现就是“点了开始一动不动”）。
     * 现在先等用户切回游戏，再开始干活；等太久就明确告诉他。
     */
    private suspend fun awaitGameFrame(timeoutMs: Long = 60_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        var told = false
        while (running && System.currentTimeMillis() < end) {
            if (frames() != null) {
                if (told) Logs.add("已切到游戏画面，开始")
                return true
            }
            if (!told) {
                status = "等游戏画面"
                notifyUpdate()
                Logs.add("请切回游戏横屏画面")
                told = true
            }
            delay(700)
        }
        return false
    }

    /** 只认福袋，用来快速判断“这帧是不是结算界面”（比 findIcons 便宜） */
    private suspend fun findSettleBagFast(): Boolean = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext false
        val tpls = ensureTemplates(bmp)
        val small = IconMatch.downscale(IconMatch.toGray(bmp), 4)
        IconMatch.findMulti(small, tpls[1], Tuning.ROI_SETTLE, Tuning.ICON_THRESHOLD) != null
    }

    /**
     * 严格版准备页判据。
     *
     * 和 isPrepPage 的区别：**不接受**孤零零一个“挑战”。
     * 结算界面底部常驻“点击屏幕继续”，OCR 有时会把附近零碎字拼出含“挑战”的块，
     * 用宽松版就会把结算界面判成准备页，导致永远不点、卡死在结算画面。
     * 这里只有出现组队房间专属的字眼才算。
     */
    private fun isPrepPageStrict(hits: List<Hit>): Boolean {
        if (isBattleFrame(hits)) return false
        val texts = hits.map { it.text.replace(" ", "") }
        if (mode == Mode.EVENT) {
            return texts.any {
                it.contains("奖励预览") || it.contains("必定双倍") || it.contains("剩余次数")
            }
        }
        val strong = texts.count {
            it.contains("自动离开") || it.contains("自动开始") ||
                it.contains("自动挑战") || it.contains("协战队伍") ||
                it.contains("仅邀请") || it.contains("不公开")
        }
        return strong >= 1
    }

    /** 抓一帧，找胜利鼓 / 结算福袋（返回真实屏幕坐标） */
    private suspend fun findIcons(): Pair<Rect?, Rect?> = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext (null to null)
        val tpls = ensureTemplates(bmp)
        val gray = IconMatch.toGray(bmp)
        val small = IconMatch.downscale(gray, 4)
        val inv = 1f / (if (Capture.grabber.scale <= 0f) 1f else Capture.grabber.scale)
        fun rectOf(h: com.yysauto.vision.IconHit?): Rect? = h?.let {
            Rect(
                (it.rect.left * inv).toInt(),
                (it.rect.top * inv).toInt(),
                (it.rect.right * inv).toInt(),
                (it.rect.bottom * inv).toInt()
            )
        }
        val w = IconMatch.findMulti(small, tpls[0], Tuning.ROI_WIN, Tuning.ICON_THRESHOLD)
        val b = IconMatch.findMulti(small, tpls[1], Tuning.ROI_SETTLE, Tuning.ICON_THRESHOLD)
        rectOf(w) to rectOf(b)
    }

    /** 抓一帧，找活动页右下角那个“挑战”按钮（奶油色菱形） */
    private suspend fun findEventChallenge(): Rect? = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext null
        val tpls = ensureTemplates(bmp)
        val tpl = tpls.getOrNull(3) ?: return@withContext null
        val small = IconMatch.downscale(IconMatch.toGray(bmp), 4)
        // 搜索区按“短边”锚在右下角，换屏幕比例不会跑偏。
        val roi = Regions.eventChallengeSearchFrac()
        val hit = IconMatch.findMulti(small, tpl, roi, Tuning.ICON_THRESHOLD_EVENT) ?: return@withContext null
        val inv = 1f / (if (Capture.grabber.scale <= 0f) 1f else Capture.grabber.scale)
        Rect(
            (hit.rect.left * inv).toInt(),
            (hit.rect.top * inv).toInt(),
            (hit.rect.right * inv).toInt(),
            (hit.rect.bottom * inv).toInt()
        )
    }

    /**
     * 等某个图标出现。timeout 到就返回 null；
     * optional=true 表示“等不到也没关系”，只用于日志/流程兜底。
     */
    private suspend fun awaitIcon(kind: Kind, timeoutMs: Long, optional: Boolean = false): Rect? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var polls = 0
        while (running && System.currentTimeMillis() < deadline) {
            val (win, bag) = findIcons()
            val hit = if (kind == Kind.WIN) win else bag
            if (hit != null) {
                Logs.add(if (kind == Kind.WIN) "认到胜利界面" else "认到结算界面")
                return hit
            }
            polls++
            if (!optional && polls % 8 == 0) {
                status = if (kind == Kind.WIN) "等胜利" else "等结算"
                notifyUpdate()
            }
            delay(Tuning.pollMs.random().toLong())
        }
        return null
    }

    // ---------------- 文字识别（开战按钮 / 体力不足） ----------------

    private class Scored(val hit: Hit, val target: Target)

    private suspend fun scan(): List<Scored> = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext emptyList()
        val hits = runCatching { Ocr.scan(bmp, Capture.grabber.scale) }.getOrDefault(emptyList())
        val out = ArrayList<Scored>(hits.size)
        for (h in hits) {
            val t = Keywords.classify(h.text, mode) ?: continue
            out += Scored(h, t)
        }
        out
    }

    /**
     * 原始文字块，不套词表（给弹窗这类特殊判断用）。
     *
     * 【重要】必须把**自己悬浮面板**覆盖的区域剔除掉。
     *
     * 踩过的坑：面板上会滚动显示运行日志，里面就有「认到挑战按钮 1180,592」
     * 「没认到活动的挑战按钮」这类句子。OCR 读的是整屏，会把这些日志当成
     * 游戏界面上的字，于是「挑战」二字永远存在 —— 活动模式的
     * “回到活动页就算打完”判据直接被自己面板的日志点亮，
     * 表现就是：明明还停在结算界面，日志却写「已回到活动页，这场算完成」，
     * 提前收工，接着在结算屏上找开战按钮，当然找不到，于是停住。
     *
     * 面板是浮在游戏上的，不属于游戏画面，任何文字判断都不该看见它。
     */
    private suspend fun rawHits(): List<Hit> = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext emptyList()
        val all = runCatching { Ocr.scan(bmp, Capture.grabber.scale) }.getOrDefault(emptyList())
        val panel = Capture.overlayRect ?: return@withContext all
        // 稍微放大一圈，避免 OCR 框恰好压在面板边缘时漏掉
        val pad = (minOf(Regions.screenW, Regions.screenH) * 0.01f).toInt().coerceAtLeast(4)
        val guarded = Rect(
            panel.left - pad, panel.top - pad,
            panel.right + pad, panel.bottom + pad
        )
        all.filterNot { hit ->
            runCatching {
                guarded.intersects(
                    hit.rect.left, hit.rect.top, hit.rect.right, hit.rect.bottom
                )
            }.getOrDefault(false)
        }
    }

    private fun pick(list: List<Scored>, target: Target): Rect? {
        val region = Regions.forClick()
        return list.filter { it.target == target }
            .map { it.hit }
            .filter {
                runCatching {
                    region.intersects(it.rect.left, it.rect.top, it.rect.right, it.rect.bottom)
                }.getOrDefault(true)
            }
            // “开战/挑战”在右下角的菱形按钮上，左下角那个是“自动挑战”开关，绝不能点
            .filter {
                !(target == Target.CHALLENGE &&
                    Regions.isLeftBottom(it.rect.centerX(), it.rect.centerY()))
            }
            .map { it.rect }
            .sortedWith(
                if (target == Target.CHALLENGE) {
                    compareByDescending<Rect> { it.centerX() }.thenByDescending { it.centerY() }
                } else {
                    compareByDescending { it.width().toLong() * it.height() + it.centerY() }
                }
            )
            .firstOrNull()
    }

    /**
     * 点“挑战/开战”把战斗开起来。点完看看按钮还在不在，还在就再点一次。
     * 只点认出来的按钮，绝不盲点。
     */
    /**
     * 开战：
     *  · 爬塔（活动）—— 认右下角那个奶油色菱形的“挑战”图标，认到就点（不看颜色，活动页没有灰态）
     *  · 御魂 —— 按钮固定在右下角，先用文字确认准备页、再看是不是金色（灰的点不了）
     */
    private suspend fun startBattle(): Boolean =
        if (mode == Mode.EVENT) startBattleByIcon() else startBattleAtCorner()

    /**
     * 爬塔：认挑战图标 → 点 → 确认真的进战斗了。
     * 判据同样是“准备页特征整个消失”，不是“图标消失”（图标认不到时后者会瞬间误判）。
     */
    private suspend fun startBattleByIcon(): Boolean {
        var backTries = 0
        // 允许比 4 次多几次：中间会插“按返回关弹窗”的自救，不算普通重试
        for (attempt in 1..6) {
            if (!running) return false
            status = "找开战"
            notifyUpdate()
            // 第一次给足时间；重试时缩短，避免弹窗一直被当成“在等按钮”干等 40 秒
            val wait = if (attempt == 1) Tuning.CHALLENGE_TIMEOUT_MS else 12_000L
            val rect = awaitEventChallenge(wait)
            if (rect == null) {
                // 认不到图标：可能已经在战斗里了，也可能界面不对。
                // 只有确认“确实不在活动准备页”才当成功，别虚报。
                val hits = runCatching { rawHits() }.getOrDefault(emptyList())
                if (hits.isNotEmpty() && !isPrepPage(hits)) return true
                // 最常见的第三种原因：误触弹出了面板/弹窗，把整页盖住。
                // 用户实测被点开过「喂食小纸人」这种活动建筑 —— 它盖在页面上，
                // 挑战按钮虽然还露一角，但已经点不动了，脚本却只会“等不到就停”。
                // 这里按一次返回键把弹窗关掉再找，连续两次还不行才真放弃。
                if (backTries < 2) {
                    backTries++
                    Logs.add("没认到挑战按钮，先按返回关掉可能的弹窗（第 $backTries 次）")
                    runCatching { AutoAccessibilityService.back() }
                    delay(1_000)
                    continue
                }
                Logs.add("没认到活动的挑战按钮")
                return false
            }
            status = "开战"
            notifyUpdate()
            Human.delay(Tuning.preChallenge(mode))
            tap(rect)
            // 等按钮消失（连续两次，避免掉帧误判）
            val t0 = System.currentTimeMillis()
            var gone = 0
            while (running && System.currentTimeMillis() - t0 < 12_000) {
                delay(600)
                if (findEventChallenge() == null) {
                    if (++gone >= 2) return true
                } else {
                    gone = 0
                }
            }
            Logs.add("挑战没点进去，再点一次（第 $attempt 次）")
            // 点了没反应，最常见的原因还是有弹窗盖在上面（模态弹窗会吞掉点击）。
            // 同样按返回键关掉再重试，别傻点。
            if (backTries < 2) {
                backTries++
                Logs.add("按钮点了没反应，按返回关掉可能的弹窗（第 $backTries 次）")
                runCatching { AutoAccessibilityService.back() }
                delay(1_000)
            }
        }
        Logs.add("挑战点了 4 次还没进战斗，先停一下")
        return false
    }

    private suspend fun awaitEventChallenge(timeoutMs: Long): Rect? {
        val end = System.currentTimeMillis() + timeoutMs
        var lastOcr = System.currentTimeMillis()
        while (running && System.currentTimeMillis() < end) {
            findEventChallenge()?.let {
                Logs.add("认到挑战按钮 ${it.centerX()},${it.centerY()}")
                return it
            }
            // 模板认不到时的兜底：直接找右下角“挑战”两个字。
            //
            // 为什么要有这一层：活动每期换皮，玩家截图比例也不统一，
            // 模板对不上时如果只会等，就会一直干等到超时，看起来就是「毫无反应」。
            // 认字虽然慢一点（受 OCR_GAP_MS 限制），但「挑战」二字是稳定的，
            // 而且活动页右下角除了这个按钮不会有别的“挑战”。
            val now = System.currentTimeMillis()
            if (now - lastOcr >= OCR_GAP_MS) {
                lastOcr = now
                val hits = runCatching { rawHits() }.getOrDefault(emptyList())
                if (hits.isNotEmpty()) {
                    if (hits.any { isProfileText(it.text) }) {
                        closeProfileIfAny(hits)
                    } else {
                        val btn = findChallengeText(hits)
                        if (btn != null) {
                            Logs.add("按文字认到挑战按钮 ${btn.centerX()},${btn.centerY()}")
                            return btn
                        }
                    }
                }
            }
            delay(Tuning.pollMs.random().toLong())
        }
        return null
    }

    /**
     * 御魂开战（队长）。
     *
     * 踩过的坑（都是实机跑出来的）：
     *   1) 按钮坐标按 0.945/0.905 算，实测按钮在 0.90/0.885，落点整个偏到右下空白；
     *   2) 用“挑战图标消失”当开战成功的判据 —— 图标本来就认不到时，这个条件瞬间成立，
     *      于是**没进战斗也照样往下走**，接着在准备页把式神头像认成胜利鼓，白记一场；
     *   3) 点击没派发出去也往下走，连着空点三次。
     *
     * 现在：点之前必须“见过挑战按钮”（图标或“挑战”字样），点完必须看到**准备页真的没了**
     * 才算开战成功；既没见过按钮、也没验证到进战斗的，直接报失败，绝不虚报一场。
     */
    private suspend fun startBattleAtCorner(): Boolean {
        val giveUpAt = System.currentTimeMillis() + 150_000
        var attempt = 0
        var nudge = 0
        var sawButton = false
        while (running && System.currentTimeMillis() < giveUpAt) {
            attempt++
            status = "找开战"
            notifyUpdate()

            // ---- 1. 找按钮：模板认图 → 金色快判 → OCR 找“挑战”两个字 ----
            //
            // 优先“跟着图上真实位置走”。绝不按屏幕比例推算落点瞎点：
            // 换一台手机比例一变，推算出来的点就漂到按钮外面，用户看到的就是
            // 「一直在点，但从来不开战」。宁可多等一轮，也不乱点。
            val icon = findChallengeIcon()
            var target: Rect? = icon
            var goldFastPath = false
            var prepSeen = icon != null
            if (icon != null) {
                sawButton = true
                Logs.add("认到挑战图标 ${icon.centerX()},${icon.centerY()}")
            } else {
                // 模板没认到（换手机/换渲染最容易在这栽跟头），先改用颜色定位。
                // 颜色只认“金色”，与分辨率无关，跨机型成功率远高于模板。
                val byColor = findChallengeByColor()
                if (byColor != null) {
                    sawButton = true
                    prepSeen = true
                    target = byColor
                    Logs.add("按颜色定位到挑战按钮 ${byColor.centerX()},${byColor.centerY()}")
                } else if (challengeEnabled()) {
                    // 颜色也没定位到具体位置（可能被前景挡住），但右下角那块确实是亮金色 —— 按钮在、能点。
                    prepSeen = true
                    sawButton = true
                    goldFastPath = true
                    val (px, py) = Regions.challengePoint()
                    target = Regions.challengeTapBoxOf(px to py)
                    if (attempt == 1 || attempt % 10 == 0) {
                        Logs.add("认到右下角金色按钮，位置 $px,$py")
                    }
                } else {
                    val hits = rawHits()
                    if (hits.isEmpty()) {
                        delay(Tuning.pollMs.random().toLong())
                        continue
                    }
                    // 被误触开的资料面板：点旁边关掉
                    if (hits.any { isProfileText(it.text) }) {
                        closeProfileIfAny(hits)
                        continue
                    }
                    val btn = findChallengeText(hits)
                    if (btn != null) {
                        sawButton = true
                        prepSeen = true
                        target = btn
                        Logs.add("认到“挑战”字样 ${btn.centerX()},${btn.centerY()}")
                    } else if (isPrepPage(hits)) {
                        // 在准备页，但图标/金色/文字三样都没认到。
                        // 以前这里会“按换算出来的固定位置点一下”—— 那就是盲点：
                        // 位置一旦漂出去，点的是空地，界面毫无反应，脚本还照样往下走，
                        // 于是日志里刷满「认不到挑战按钮，按右下角固定位置点」而永远不开战。
                        // 现在改成：只等，不点。下一轮重新认。
                        prepSeen = true
                        target = null
                        if (attempt == 1 || attempt % 6 == 0) {
                            Logs.add("在准备页但没认到挑战按钮，等它出现（第 ${attempt} 次）")
                        }
                    } else {
                        // 没有按钮、也没有准备页的字：可能已经开打了
                        Logs.add("不在准备页，按已开战处理")
                        return true
                    }
                }
            }

            if (!prepSeen) {
                delay(Tuning.pollMs.random().toLong())
                continue
            }
            sawButton = true

            // 认不到落点就**不点**。以前这里会退回“按屏幕比例换算的位置”点一下，
            // 那正是卡死的原因：比例一不对，点的是空地，界面毫无变化，
            // 而脚本把它当成“点了没反应”，一轮一轮重复点同一个错地方。
            // 用户的要求是「认不到就一直等」，所以这里等下一轮重新认。
            if (target == null) {
                delay(Tuning.pollMs.random().toLong())
                continue
            }

            // ---- 2. 灰的按钮先别点 ----
            if (!awaitChallengeReady(Tuning.CHALLENGE_READY_TIMEOUT_MS)) {
                Logs.add("挑战一直是灰的，等下一轮再看")
                delay(1_200)
                continue
            }

            status = "开战"
            notifyUpdate()
            Human.delay(Tuning.preChallenge(mode))

            // 落点一律取自“图上认到的位置”，不做任何比例推算：
            //   金色快判 → target 本身就是按短边锚定的落点框，直接用
            //   icon / OCR 框 → 套一个上提的落点框（避开底部 x8 角标）
            val found = target!!
            val area = if (goldFastPath) found
            else Regions.challengeTapBoxOf(found.centerX() to found.centerY())
            if (nudge > 0) area.offset(0, -nudge * 8)
            val ok = Human.tapIn(area, Capture.overlayRect)
            if (!ok) {
                Logs.add("开战没点出去，重点一次（第 $attempt 次）")
                delay(500)
                continue
            }

            // ---- 3. 必须看到准备页真的消失，才算开战成功 ----
            if (awaitPrepGone(10_000)) {
                Logs.add("开战成功（准备页已离开）")
                return true
            }

            nudge = (nudge + 1) % 5
            Logs.add("点了没反应，挪一点再点（第 $attempt 次）")
            delay(Human.delayMs(400..1_000))
        }
        // 一次都没见过按钮：界面不对，别假装打了一场
        if (!sawButton) {
            Logs.add("一直没认到挑战按钮，检查是不是在组队房间")
            return false
        }
        Logs.add("点了很多次都没进战斗，先停一下")
        return false
    }

    /**
     * 找右下角那个“挑战”按钮的框。
     * 竖排的两个字 OCR 常常分两行认出来（“挑”一行、“战”一行），
     * 所以先把右下角区域里带“挑/战”的行并成一块。
     */
    private fun findChallengeText(hits: List<Hit>): Rect? {
        val w = Regions.screenW
        val h = Regions.screenH
        val near = hits.filter {
            it.rect.centerX() > w * 0.72f && it.rect.centerY() > h * 0.62f
        }
        // 整块就带“挑战”的，直接用
        near.firstOrNull {
            val t = it.text.replace(" ", "")
            t.contains("挑战") && !t.contains("次数") && !t.contains("自动")
        }?.let { return Rect(it.rect) }

        // 拆成单字的：把右下角所有含“挑”或“战”的框并起来
        val parts = near.filter {
            val t = it.text.replace(" ", "")
            t.contains("挑") || t.contains("战")
        }
        if (parts.isEmpty()) return null
        val merged = Rect(parts[0].rect)
        for (p in parts) merged.union(p.rect)
        // 并出来太大就不像按钮了
        return if (merged.width() < w * 0.16f && merged.height() < h * 0.30f) merged else null
    }

    /**
     * 等准备页真的离开（进战斗加载）。
     * 以“挑战按钮 / 准备页文字都不在了”为准，连续两次确认，避免掉帧误判。
     */
    private suspend fun awaitPrepGone(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        var gone = 0
        while (running && System.currentTimeMillis() < end) {
            delay(300)
            val stillPrep = findChallengeIcon() != null || isPrepPage(rawHits())
            if (!stillPrep) {
                if (++gone >= 2) return true
            } else {
                gone = 0
            }
        }
        return false
    }

    /**
     * 这一帧是不是还在准备页/房间。
     *
     * 只用来当“认到胜利鼓/福袋”的保险丝。所以判据要够硬，
     * 宁可漏判（不拦）也不要误判成准备页 —— 误判的后果是**永远不点**，
     * 卡在结算界面白等，比偶尔误点一下严重得多。
     *
     * 曾经的坑：结算界面底下常驻一行“点击屏幕继续”，OCR 还会把附近零碎字
     * 拼出含“挑战”的块，于是每次都被判成准备页，鼓和福袋全被否掉，
     * 表现就是「开战正常，然后永远卡在结算画面」（用户截图里那串
     * “这帧像准备页，结算图案先不信”就是这么来的）。
     */
    private suspend fun looksLikePrepPage(): Boolean {
        // 结算界面有福袋、有“点击屏幕继续”，这些是准备页绝对不会有的。
        // 先排除掉，后面才敢用文字判准备页。
        if (findSettleBagFast()) return false

        // 图标命中：最直接的准备页证据
        if (findChallengeIcon() != null) return true

        // 文字：用严格版判据（必须有房间专属字眼，不接受孤零零一个“挑战”）
        val hits = runCatching { rawHits() }.getOrDefault(emptyList())
        if (hits.isEmpty()) return false
        return isPrepPageStrict(hits)
    }

    /** 认右下角那个挑战菱形按钮 */
    private suspend fun findChallengeIcon(): Rect? = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext null
        val tpls = ensureTemplates(bmp)
        val tpl = tpls.getOrNull(2) ?: return@withContext null
        val small = IconMatch.downscale(IconMatch.toGray(bmp), 4)
        // 搜索区按“短边”锚在右下角，不写死画面百分比 —— 换屏幕比例不会跑偏。
        val roi = Regions.challengeSearchFrac()
        val hit = IconMatch.findMulti(small, tpl, roi, Tuning.ICON_THRESHOLD_STRICT)
            ?: return@withContext null
        val inv = 1f / (if (Capture.grabber.scale <= 0f) 1f else Capture.grabber.scale)
        Rect(
            (hit.rect.left * inv).toInt(),
            (hit.rect.top * inv).toInt(),
            (hit.rect.right * inv).toInt(),
            (hit.rect.bottom * inv).toInt()
        )
    }

    /** 等右下角挑战按钮从灰色变成亮的 */
    private suspend fun awaitChallengeReady(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        var warned = false
        while (running && System.currentTimeMillis() < end) {
            // 先用颜色定位判“亮不亮”：它能顺便确认按钮到底在不在，
            // 比固定取色框更抗机型差异（框可能因为刘海/比例偏移压到按钮边上）。
            if (findChallengeByColor() != null) return true
            if (challengeEnabled()) return true
            if (!warned) {
                status = "挑战是灰的，等它亮"
                notifyUpdate()
                Logs.add("挑战按钮是灰的，先不点")
                warned = true
            }
            delay(700)
        }
        return false
    }

    /**
     * 挑战按钮是不是亮的（金色/朱红 + 金字，能点）。
     *
     * 判据是“够纯的金色像素占比”。实测 111 帧（含真机 606 高截图 ×1、模拟器
     * 1280x720 ×110，覆盖战斗/结算/庭院/活动页/准备鼓）：
     *   真按钮 严格金色占比 = 0.105
     *   非按钮最高         = 0.020（结算界面）
     * 所以 0.06 这条线把两边彻底分开了，误报 0/110。
     *
     * 为什么必须用这个“严格”判据而不能用松的：组队房间背景是大面积紫/樱粉，
     * 准备鼓、庭院地砖都是暖色，松判据（r-b>45、b<115）在 16:9 下会把准备鼓
     * 判成 0.219 —— 比真按钮在旧坐标上的 0.163 还高，于是要么乱点、要么不点。
     * 收紧到 r-b>95、b<140 之后，暖色背景全被挡在外面。
     *
     * 注意：这里只判断“能不能点”。按钮**在哪儿**由模板识别给出（见 findChallengeIcon），
     * 不再用“屏宽百分比”或“屏高百分比”推算 —— 那两种写法换个屏幕比例就漂。
     */
    private suspend fun challengeEnabled(): Boolean = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext false
        val box = Regions.challengeBox()
        val scale = if (Capture.grabber.scale <= 0f) 1f else Capture.grabber.scale
        val l = (box.left * scale).toInt().coerceAtLeast(0)
        val t = (box.top * scale).toInt().coerceAtLeast(0)
        val r = (box.right * scale).toInt().coerceAtMost(bmp.width)
        val b = (box.bottom * scale).toInt().coerceAtMost(bmp.height)
        val w = r - l
        val h = b - t
        if (w < 8 || h < 8) return@withContext false
        val px = IntArray(w * h)
        runCatching { bmp.getPixels(px, 0, w, l, t, w, h) }
        var gold = 0
        for (c in px) {
            val rr = (c shr 16) and 0xFF
            val gg = (c shr 8) and 0xFF
            val bb = c and 0xFF
            // 金色/朱红：亮、暖、红远高于蓝。灰按钮这三条全不满足。
            if (rr > 150 && gg > 110 && bb < 140 && (rr - bb) > 95) gold++
        }
        gold.toFloat() / px.size.toFloat() >= 0.06f
    }

    /**
     * 用**颜色**在右下角找挑战按钮，返回真实屏幕坐标的中心点。
     *
     * 为什么还要这一套，明明已经有模板匹配了：
     *
     * 模板匹配靠的是“像素图案逐点对齐”，它对**缩放比例**极其敏感。实测把
     * 同一张真机截图（3040x1440）喂给现有流程，NCC 只有 0.867，而阈值是
     * 0.84 —— 只剩 0.027 的余量。换一台手机，字体渲染、GPU 抗锯齿、
     * 系统色彩映射都会让像素产生细微差别，这点余量很容易就被吃光，
     * 表现就是“同一套脚本，这台手机好好的，换台就认不到”。
     *
     * 颜色定位没有这个问题：它只问“这块区域里有多少像素是金色”，
     * 而“挑战按钮是金色”这件事与屏幕尺寸无关。实测同一张图缩成
     * 960x540 / 1280x720 / 1440x720 / 1600x720 / 1920x909 / 3040x1440
     * 六种分辨率，全部都能稳定找到，中心位置偏差不到 1% 短边。
     *
     * 做法：在右下角锚定区里扫金色像素，取**最靠右下**的那一团的中心。
     * 取最靠右下是因为按钮就贴在角上，而“自动挑战”等其它金色图标都在更左边。
     */
    private suspend fun findChallengeByColor(): Rect? = withContext(Dispatchers.Default) {
        val bmp = frames() ?: return@withContext null
        val scale = if (Capture.grabber.scale <= 0f) 1f else Capture.grabber.scale
        val zone = Regions.challengeColorZone()
        // 真实屏坐标 → 采集帧坐标
        val l = (zone.left * scale).toInt().coerceIn(0, bmp.width - 1)
        val t = (zone.top * scale).toInt().coerceIn(0, bmp.height - 1)
        val r = (zone.right * scale).toInt().coerceIn(l + 1, bmp.width)
        val b = (zone.bottom * scale).toInt().coerceIn(t + 1, bmp.height)
        val w = r - l
        val h = b - t
        if (w < 16 || h < 16) return@withContext null

        val px = IntArray(w * h)
        runCatching { bmp.getPixels(px, 0, w, l, t, w, h) }.getOrNull()
            ?: return@withContext null

        var sumX = 0L
        var sumY = 0L
        var count = 0
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = -1
        var maxY = -1
        for (i in px.indices) {
            val c = px[i]
            val rr = (c shr 16) and 0xFF
            val gg = (c shr 8) and 0xFF
            val bb = c and 0xFF
            if (rr > 150 && gg > 110 && bb < 140 && (rr - bb) > 95) {
                val x = i % w
                val y = i / w
                sumX += x
                sumY += y
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        // 金色像素太少：按钮是灰的，或者根本不在这个界面
        if (count < 60) return@withContext null
        // 金色区域必须够大，太碎说明是背景杂色
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        val shortPx = minOf(bmp.width, bmp.height).toFloat()
        if (bw < shortPx * 0.05f || bh < shortPx * 0.05f) return@withContext null

        // 采集中点 → 真实屏坐标
        val cx = ((l + (minX + maxX) / 2) / scale).toInt()
        // 稍微上提：按钮右下角那个“x8”道具角标点上去会弹道具详情把流程卡住。
        // 实测角标在金色块下方约 0.09s 处，上提 0.012s 后落点稳稳在本体上。
        val cy = ((t + (minY + maxY) / 2) / scale).toInt() -
            (shortPx * 0.012f / scale).toInt()
        val hw = (shortPx * 0.02f / scale).toInt().coerceAtLeast(4)
        val hh = (shortPx * 0.02f / scale).toInt().coerceAtLeast(4)
        Rect(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    /**
     * 活动准备页的固定字眼（文字版判据）。
     *
     * 只挑**每期都不会变的框架词**：组队、次数奖励、讨伐次数、队伍预设、挑战。
     * 活动名（契灵讨伐之类）每期都换，绝不能写进来，否则换一期就失效。
     *
     * 注意：调用点必须先确认是 EVENT 模式。「组队」「挑战」在御魂房间也有，
     * 但那边走的是另一条判断路径，不会走到这里。
     */
    private fun isEventPageText(hits: List<Hit>): Boolean {
        if (hits.isEmpty()) return false
        if (isBattleFrame(hits)) return false
        val texts = hits.map { it.text.replace(" ", "") }
        return texts.any {
            it.contains("组队") || it.contains("次数奖励") ||
                it.contains("讨伐次数") || it.contains("队伍预设") ||
                it.contains("挑战")
        }
    }

    /** 准备页特征：御魂看房间那几个固定字眼，爬塔看“奖励预览/剩余次数” */
    private fun isPrepPage(hits: List<Hit>): Boolean {
        // 战斗界面里的“目标/自动”绝不能被当成准备页，不然会一直对着战斗画面点
        if (isBattleFrame(hits)) return false
        val texts = hits.map { it.text.replace(" ", "") }
        if (mode == Mode.EVENT) {
            return texts.any {
                it.contains("奖励预览") || it.contains("必定双倍") ||
                    it.contains("剩余次数") || it.contains("挑战") || it.contains("倍率")
            }
        }
        // 御魂房间：右下角那个“挑战”就是最硬的证据
        if (findChallengeText(hits) != null) return true
        // 房间顶部/底部的固定字眼，出现一个就够。
        // 注意别放“御魂/悲鸣”这种战斗界面底部也常驻的词，会和 isBattleFrame 打架。
        val strong = texts.count {
            it.contains("自动离开") || it.contains("自动开始") ||
                it.contains("自动挑战") || it.contains("协战队伍") ||
                it.contains("仅邀请") || it.contains("公开")
        }
        // “目标/组队/准备”这种战斗里也可能有的字，至少要凑两个才算
        val weak = texts.count {
            it.contains("目标") || it.contains("组队") || it.contains("准备")
        }
        return strong >= 1 || weak >= 2
    }

    /**
     * 每场结束后 5% 概率“人走开一下”，多停 2~6 秒。
     * 对应 OASX 的 random_sleep_probability / random_delay(2.0, 6.0)。
     */
    private suspend fun maybeMidPause() {
        if (Random.nextDouble() >= Tuning.MID_PAUSE_CHANCE) return
        val ms = Human.delayMs(Tuning.MID_PAUSE_MS)
        Logs.add("随机停 ${ms / 1000} 秒")
        delay(ms)
    }

    /** 等待期间偶尔在有效区乱点一下（只在准备页，避免把战斗界面点乱） */
    private suspend fun maybeIdleTap(since: Long) {
        if (System.currentTimeMillis() - since < 5_000) return
        if (Random.nextDouble() > Tuning.IDLE_TAP_CHANCE) return
        Human.idleTap(Regions.forClick(), Capture.overlayRect)
        delay(Random.nextLong(120, 420))
    }

    private suspend fun tap(rect: Rect) {
        var ok = false
        for (attempt in 1..3) {
            ok = Human.tapIn(rect, Capture.overlayRect)
            if (ok) break
            delay(180L * attempt)
        }
        if (!ok) Logs.add("点击没派发出去，稍后自己再补一次")
        if (Random.nextDouble() < Tuning.EXTRA_TAP_CHANCE) {
            delay(120)
            Human.tapIn(rect, Capture.overlayRect)
        }
    }

    /** 底部中间那一条兜底落点 */
    private suspend fun tapZone() {
        val bar = Regions.continueBar()
        var ok = Human.tapIn(bar, Capture.overlayRect)
        if (!ok) ok = Human.idleTap(bar, Capture.overlayRect)
        if (!ok) Logs.add("继续没点出去，稍后重试")
    }

    /**
     * 万一还是点到了头像/详情这类面板，**点面板外面的空白**把它关掉。
     * 绝对不能用系统返回键：返回会退出房间/副本，一退就只能重开。
     * 特征词：发送消息 / 个人空间 / 友人帐 / 式神图鉴收集。
     */
    private suspend fun closeProfileIfAny(hits: List<Hit>? = null): Boolean {
        val items = hits ?: rawHits()
        if (items.isEmpty()) return false
        val panelHits = items.filter { isProfileText(it.text) }
        if (panelHits.isEmpty()) return false

        Logs.add("点到资料面板了，点旁边关掉")
        val panel = Rect(panelHits[0].rect)
        for (h in panelHits) panel.union(h.rect)
        // 面板本身比上面的文字大一圈，先放大再说
        val pad = (Regions.screenW * 0.10f).toInt().coerceAtLeast(40)
        panel.inset(-pad, -pad)

        for ((x, y) in aroundPanel(panel)) {
            Human.tapPoint(x, y)
            delay(520)
            if (rawHits().none { isProfileText(it.text) }) {
                Logs.add("资料面板关掉了")
                return true
            }
        }
        Logs.add("资料面板还开着，等下一轮再关")
        return false
    }

    private fun isProfileText(label: String): Boolean {
        val t = label.replace(" ", "")
        return t.contains("发送消息") || t.contains("个人空间") || t.contains("友人帐") ||
            t.contains("图鉴收集") || t.contains("加好友") || t.contains("添加好友") ||
            t.contains("私聊") || t.contains("举报") || t.contains("查看主页")
    }

    /**
     * 面板四周几个安全落点，按“离面板远、不压 HUD”的顺序给。
     * 点这些地方不会触发任何按钮，只会把浮层关掉。
     */
    private fun aroundPanel(panel: Rect): List<Pair<Int, Int>> {
        val area = Regions.forClick()
        val cy = panel.centerY().coerceIn(area.top + 12, area.bottom - 12)
        val cx = panel.centerX().coerceIn(area.left + 12, area.right - 12)
        val spots = listOf(
            (area.left + 12) to cy,
            (area.right - 12) to cy,
            cx to (area.top + 12),
            cx to (panel.top - 36),
            cx to (panel.bottom + 36)
        )
        return spots.filter { (x, y) ->
            area.contains(x, y) && !panel.contains(x, y) &&
                Regions.hudRects().none { it.contains(x, y) }
        }
    }

    /**
     * 结算界面点福袋下面那一带（奖励红框外面）。
     * 红框里是道具卡，点上去会弹道具详情，所以只在框外点。
     */
    private suspend fun tapSettleZone() {
        val zone = Regions.settleZone()
        var ok = Human.tapIn(zone, Capture.overlayRect)
        if (!ok) ok = Human.idleTap(zone, Capture.overlayRect)
        if (!ok) ok = Human.tapIn(Regions.advanceZone(), Capture.overlayRect)
        if (!ok) Logs.add("结算没点出去，稍后重试")
    }

    /** 有明确按钮时点按钮 */
    private suspend fun tapZoneOr(rect: Rect) {
        if (Regions.hudRects().any { it.intersects(rect.left, rect.top, rect.right, rect.bottom) }) {
            tapZone()
        } else {
            tap(rect)
        }
    }

    // ---------------- 休息 ----------------

    private suspend fun rest(ms: Long, why: String) {
        if (ms <= 0) return
        Logs.add("$why ${ms / 1000} 秒")
        val end = System.currentTimeMillis() + ms
        while (running && System.currentTimeMillis() < end) {
            status = "休息 ${((end - System.currentTimeMillis()) / 1000).coerceAtLeast(0)}s"
            notifyUpdate()
            delay(1_000)
        }
        if (running) {
            status = "继续"
            notifyUpdate()
            delay(Random.nextLong(500, 1_500))
        }
    }

    fun destroy() {
        job?.cancel()
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
