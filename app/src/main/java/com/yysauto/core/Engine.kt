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

    /**
     * 最近一次开战时，是否真的确认过“已经离开活动页”（挑战按钮消失/已点准备）。
     * 这是 winThenSettle 判断“是不是打完回来了”的起点，绝不能凭“模板认不到”就置真。
     */
    private var eventBattleVerified = false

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
            when (winThenSettle(timeoutMs = 120_000)) {
                RoundOutcome.COMPLETE -> {}
                RoundOutcome.NOT_STARTED -> {
                    // 战斗根本没开起来（比如停在阵容准备页又退回来了）：
                    // 回到循环开头重新开战，绝不能把这一轮记成完成。
                    if (!running) return
                    continue
                }
                RoundOutcome.FAILED -> {
                    if (running) finish("等不到结算界面，已停止")
                    return
                }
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
    private suspend fun winThenSettle(timeoutMs: Long = Tuning.winTimeoutMs(mode)): RoundOutcome {
        // 打完是两屏：先“点击屏幕继续”（胜利），再是带福袋的结算，各点一下。
        // 节奏要点：正常路径只做“抓帧 + 认图”；OCR 又慢又贵，做多了整轮会一顿一顿的，
        // 所以只在“盯着一直没动静”时才做一次，两次之间至少隔 OCR_GAP_MS。
        val deadline = System.currentTimeMillis() + timeoutMs
        val enteredAt = System.currentTimeMillis()
        var winDone = false
        var textTaps = 0
        var readyTries = 0
        var lastTextTap = 0L
        var lastOcr = enteredAt
        // 活动模式专用：是否“真的离开过活动页”。
        // 打完会回到活动页，所以“又看到挑战按钮”本身就意味着这场结束了 ——
        // 但必须要求先离开过，否则开战没点进去时会凭空记一场（假场次）。
        var leftEventPage = mode != Mode.EVENT || eventBattleVerified
        eventBattleVerified = false
        var noChallengeOcr = 0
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
                return RoundOutcome.COMPLETE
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
            // 至少给战斗加载 3 秒：开战成功判据已经验证过，但万一验证本身被
            // 异常帧骗过，也不能在点完挑战的 0.9 秒内就把“还在活动页”算成打完。
            if (mode == Mode.EVENT && now - enteredAt >= 3_000 && now - lastPageCheck >= 900) {
                lastPageCheck = now
                if (findEventChallenge() != null) {
                    if (leftEventPage) {
                        Logs.add("已回到活动页，这场算完成")
                        return RoundOutcome.COMPLETE
                    }
                }
                // 注意：模板认不到 ≠ 已经离开活动页。
                // 活动每期换皮，模板本来就经常认不到（日志里的
                // 「按文字认到挑战按钮」就是模板失手）。以前这里一认不到
                // 就把 leftEventPage 置真，于是下一轮 OCR 只要在活动页上看到
                // 「挑战」二字，就立刻「已回到活动页，这场算完成」—— 开战
                // 根本没点进去也白记一场。现在“离开过”统一交给下面 OCR：
                // 必须确认挑战按钮（模板或文字）真的不在了，才允许置真。
            }

            if (now - lastOcr >= OCR_GAP_MS && now - enteredAt >= 3_000) {
                lastOcr = now
                val hits = rawHits()
                // 被误触开的资料面板：点旁边关掉，接着等
                if (hits.any { isProfileText(it.text) }) {
                    closeProfileIfAny(hits)
                    continue
                }
                // 五倍确认框 / 五倍道具框：这是误触底栏「五倍」出来的。
                // 绝不能被当成“已回到活动页”，先关掉再继续。
                if (isFiveTimesDialog(hits)) {
                    closeFiveTimesDialog(hits)
                    continue
                }
                // 阵容准备页：点了底栏「阵容」或是某些活动挑战后要先点「准备」。
                // 这里补一层兜底，正常路径在 startBattleByIcon 里已经处理。
                if (mode == Mode.EVENT) {
                    val ready = findReadyButton(hits)
                    if (ready != null && isLineupPrepScreen(hits)) {
                        if (readyTries >= 2) {
                            Logs.add("准备界面反反复复出现，先回去重新找挑战")
                            return RoundOutcome.NOT_STARTED
                        }
                        readyTries++
                        Logs.add("还停在准备界面，点“准备”继续")
                        Human.delay(Tuning.preChallenge(mode))
                        tap(ready)
                        when (awaitPrepScreenGone(8_000)) {
                            PrepGone.MAIN -> {
                                Logs.add("点准备后又回到了活动页，这场没开，重新来")
                                return RoundOutcome.NOT_STARTED
                            }
                            PrepGone.STILL -> {
                                Logs.add("“准备”没点动，等下一轮再看")
                                continue
                            }
                            PrepGone.LEFT -> {
                                // 已经确认准备页消失 = 确实离开过活动页/准备页，
                                // 后面再看到挑战按钮就可以算这一场结束。
                                leftEventPage = true
                                noChallengeOcr = 0
                                Logs.add("准备后进入战斗，继续等结算")
                                continue
                            }
                        }
                    }
                }
                // 回到活动页（文字版兜底）：
                // 判据必须是“挑战按钮”本身，而不是活动页上某个固定词。
                // 活动每期换皮，模板可能认不到，所以“模板/文字都看不到挑战”
                // 才算真的离开过；并且要连续两轮 OCR 都看不到，避免一帧抖动。
                if (mode == Mode.EVENT) {
                    val challengeText = findEventChallengeText(hits)
                    if (challengeText != null) {
                        noChallengeOcr = 0
                        // 按钮还在 = 还在活动页。只有确实离开过才允许算完成。
                        if (leftEventPage && promptHit(hits) == null) {
                            Logs.add("已回到活动页（按文字认到挑战按钮），这场算完成")
                            return RoundOutcome.COMPLETE
                        }
                    } else {
                        noChallengeOcr++
                        if (noChallengeOcr >= 2 && !isEventPageText(hits) &&
                            (isBattleFrame(hits) || promptHit(hits) != null)) leftEventPage = true
                        // 注意：这里**不再**用“队伍预设/奖励预览”等页面词兜底完成。
                        // 那些词在开战失败的活动页上也有；一旦挑战按钮 OCR 认不到，
                        // 就会把“根本没开”的一轮当成打完。宁可停，也不虚报一场。
                        // 直接回活动页、没有结算屏的情况由下面的 winDone + 严格准备页判据兜住。
                    }
                }
                // 有的活动打完直接回活动页，没有结算屏：看到准备页就当这场结束。
                // 这里必须用严格版：宽松版只要出现“挑战”两个字就算准备页，
                // 而结算界面右下角那行“点击屏幕继续”附近很容易被 OCR 拼出“挑战”，
                // 一误判就直接算完成，等于把**没结算的这场**当成打完了。
                if (winDone && isPrepPageStrict(hits)) {
                    Logs.add("打完直接回到准备页，这场算完成")
                    return RoundOutcome.COMPLETE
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
                        val next = textTaps + 1
                        Human.delay(if (next <= 1) Tuning.winClickMs else Tuning.settleClickMs(mode))
                        lastTextTap = now
                        if (next <= 1) {
                            // 第一屏（胜利）：点一次就够，接着等结算。
                            // 渠道服这行字在右下角、官服在中间，位置不固定；
                            // 所以不点这行字本身，改点底部安全带，哪一屏都能推进。
                            //
                            // 【关键】停顿之后必须**再 OCR 一次**确认这行字还在。
                            // 胜利屏一闪而过，停顿里如果已经切回活动页，再按旧坐标
                            // 点下去就可能正好压在活动页底栏的「阵容/五倍/自动/纸人」上
                            //（渠道服这句字就在右下角）。确认不了宁可不点。
                            val again = promptHit(runCatching { rawHits() }.getOrDefault(emptyList()))
                            if (again == null) {
                                Logs.add("准备点“点击屏幕继续”时这屏已经切走了，不点")
                                continue
                            }
                            textTaps = next
                            promptStreak = 0
                            Logs.add("看到“${again.text}”，点它（第 $next 次）")
                            status = "胜利→继续"
                            notifyUpdate()
                            // 别直接点那行字：渠道服这行字正好在右下角，和活动页底栏
                            // 的「五倍/自动/纸人」重叠；哪怕 OCR 刚确认过，切屏瞬间也可能
                            // 落到底栏上。改点底部安全带（整屏可点，点哪儿都算继续）。
                            Human.tapIn(Regions.advanceZone(), Capture.overlayRect)
                            winDone = true
                            continue
                        }
                        // 第二屏（结算）：点完要确认真的推进了
                        promptStreak = 0
                        textTaps = next
                        Logs.add("看到“${prompt.text}”，点它（第 $next 次）")
                        status = "结算→继续"
                        notifyUpdate()
                        settleAndConfirm()
                        confirmTeamContinue()
                        return RoundOutcome.COMPLETE
                    }
                }
            }
            delay(Tuning.pollMs.random().toLong())
        }
        return RoundOutcome.FAILED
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
                // 【关键】第一次盲点之前也要确认“真的还在结算/胜利屏”。
                //
                // 用户实测：结算页消失得比识别快，这一下盲点就落到刚回来的
                // 活动页底栏上，点开阵容/五倍/喂食小纸人，然后整轮卡住。
                // 福袋在 → 直接点；福袋不在 → 再 OCR 看看到底是什么界面，
                // 已经回到活动页/准备页/五倍弹窗就立刻收手。
                val bag = findIcons().second
                if (bag == null) {
                    val guardHits = runCatching { rawHits() }.getOrDefault(emptyList())
                    // 先看“点击屏幕继续”：结算/胜利屏上即使奖励里有“挑战券”之类
                    // 的字，也仍然是结算屏，不能因为 isEventPageText 就收手。
                    val guardPrompt = promptHit(guardHits)
                    if (guardPrompt == null) {
                        if (isFiveTimesDialog(guardHits)) {
                            closeFiveTimesDialog(guardHits)
                            return
                        }
                        val onStartPage = if (mode == Mode.EVENT) {
                            findEventChallengeText(guardHits) != null || isEventPageText(guardHits)
                        } else {
                            findChallengeText(guardHits) != null
                        }
                        if (onStartPage) {
                            Logs.add("结算盲点前发现已经回到活动页，取消这一下")
                            return
                        }
                        if (findReadyButton(guardHits) != null && isLineupPrepScreen(guardHits)) {
                            Logs.add("结算盲点前发现停在准备页，取消这一下")
                            return
                        }
                        Logs.add("结算盲点前看不到福袋也看不到提示，先不点")
                        return
                    }
                }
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
                if (isFiveTimesDialog(hits)) {
                    closeFiveTimesDialog(hits)
                    return
                }
                val prompt = promptHit(hits)
                val bagStill = findIcons().second != null
                if (prompt == null && !bagStill) {
                    // 结算页已经走了，这场就是完成了，别再点
                    return
                }
                Human.tapIn(Regions.advanceZone(), Capture.overlayRect)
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
            when (winThenSettle()) {
                RoundOutcome.COMPLETE -> {}
                RoundOutcome.NOT_STARTED -> continue
                RoundOutcome.FAILED -> {
                    if (running) finish("等不到结算界面，已停止")
                    return
                }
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

    /** 一场战斗的结果：打完了 / 根本没打（停在准备页又退回了活动页）/ 超时失败 */
    private enum class RoundOutcome { COMPLETE, NOT_STARTED, FAILED }

    /** 活动页当前看到的是什么 */
    private sealed class EventView {
        data class Challenge(val rect: Rect, val fromTemplate: Boolean) : EventView()
        data class Ready(val rect: Rect) : EventView()
        object InBattle : EventView()
        object Unknown : EventView()
    }

    /** 点了挑战之后，等来的结果 */
    private sealed class TapWait {
        object Gone : TapWait()
        object Dialog : TapWait()
        data class Ready(val rect: Rect) : TapWait()
        object StillOnEvent : TapWait()
        object Timeout : TapWait()
    }

    /** 点完“准备”之后，准备界面变成了什么 */
    private enum class PrepGone { MAIN, LEFT, STILL }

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
        val roi = Regions.eventChallengeSearchFrac(bmp.width, bmp.height)
        val hit = IconMatch.findMulti(small, tpl, roi, Tuning.ICON_THRESHOLD_EVENT) ?: return@withContext null
        if (!Regions.isEventChallengeCenter(hit.rect.centerX(), hit.rect.centerY(), bmp.width, bmp.height)) {
            return@withContext null
        }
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
     * 爬塔：认挑战图标/文字 → 点 → 确认真的进战斗了。
     *
     * 模板和 OCR 都可定位；点击后同时盯按钮和活动页词，不能只凭模板断定离场。
     */
    private suspend fun startBattleByIcon(): Boolean {
        eventBattleVerified = false
        var readyTries = 0
        for (attempt in 1..6) {
            if (!running) return false
            status = "找开战"
            notifyUpdate()
            // 第一次给足时间；重试时缩短，避免弹窗一直被当成“在等按钮”干等 40 秒
            val wait = if (attempt == 1) Tuning.CHALLENGE_TIMEOUT_MS else 12_000L
            when (val view = awaitEventView(wait, Tuning.preChallenge(mode))) {
                is EventView.Challenge -> {
                    status = "开战"
                    notifyUpdate()
                    if (!tapEventChallenge(view, attempt)) {
                        delay(500)
                        continue
                    }
                    when (val result = waitAfterChallengeTap()) {
                        TapWait.Gone -> {
                            eventBattleVerified = true
                            Logs.add("挑战按钮已从画面消失，确认进战斗")
                            return true
                        }
                        TapWait.Dialog -> {
                            // 五倍框已经在 waitAfterChallengeTap 里关掉了
                            Logs.add("挑战没开起来，被弹窗挡住了，重试")
                            continue
                        }
                        is TapWait.Ready -> {
                            if (readyTries >= 2) {
                                Logs.add("点挑战后反复进准备页，先停一下")
                                return false
                            }
                            readyTries++
                            Logs.add("点挑战后进入准备页，点“准备”继续")
                            when (tapReadyAndWait(result.rect)) {
                                PrepGone.LEFT -> {
                                    eventBattleVerified = true
                                    return true
                                }
                                PrepGone.MAIN -> {
                                    Logs.add("点准备后又回到活动页，重新找挑战")
                                    continue
                                }
                                PrepGone.STILL -> Logs.add("“准备”没点动，稍后重试")
                            }
                        }
                        TapWait.StillOnEvent -> Logs.add("挑战页仍在，重新定位后重试（第 $attempt 次）")
                        TapWait.Timeout -> Logs.add("点击后未确认进战斗，重新识别（第 $attempt 次）")
                    }
                }
                is EventView.Ready -> {
                    if (readyTries >= 2) {
                        Logs.add("准备界面一直过不去，先停一下")
                        return false
                    }
                    readyTries++
                    Logs.add("当前在阵容准备页，点“准备”开战")
                    when (tapReadyAndWait(view.rect)) {
                        PrepGone.LEFT -> {
                            eventBattleVerified = true
                            return true
                        }
                        PrepGone.MAIN -> {
                            Logs.add("点准备后还是活动页，重新找挑战")
                            continue
                        }
                        PrepGone.STILL -> Logs.add("“准备”没点动，稍后重试")
                    }
                }
                EventView.InBattle -> {
                    eventBattleVerified = true
                    Logs.add("认到战斗或继续提示，接着等结算")
                    return true
                }
                EventView.Unknown -> {
                    Logs.add("没认到活动的挑战按钮")
                    return false
                }
            }
        }
        Logs.add("挑战试了多次还没进战斗，先停一下")
        return false
    }

    /**
     * 在活动页 / 准备页 / 战斗页之间等一个可操作的信号。
     * 模板和 OCR 都会用；OCR 同时负责关掉资料面板和五倍弹窗。
     */
    private suspend fun awaitEventView(timeoutMs: Long, beforeChallenge: IntRange): EventView {
        val end = System.currentTimeMillis() + timeoutMs
        var lastOcr = 0L
        var pausePending = true
        while (running && System.currentTimeMillis() < end) {
            val now = System.currentTimeMillis()
            if (now - lastOcr >= OCR_GAP_MS) {
                lastOcr = now
                val hits = runCatching { rawHits() }.getOrDefault(emptyList())
                if (hits.any { isProfileText(it.text) }) {
                    closeProfileIfAny(hits)
                    continue
                }
                if (isFiveTimesDialog(hits)) {
                    closeFiveTimesDialog(hits)
                    continue
                }
                val ready = findReadyButton(hits)
                if (ready != null && isLineupPrepScreen(hits)) {
                    Logs.add("按文字认到准备按钮 ${ready.centerX()},${ready.centerY()}")
                    return EventView.Ready(ready)
                }
                val text = findEventChallengeText(hits)
                val icon = findEventChallenge()
                if (icon != null || text != null) {
                    if (pausePending) {
                        pausePending = false
                        delay(Human.delayMs(beforeChallenge))
                        // 等待可能切屏，下一轮重新取图和 OCR，不用旧按钮框。
                        lastOcr = 0L
                        continue
                    }
                    if (icon != null) return EventView.Challenge(icon, fromTemplate = true)
                    if (text != null) return EventView.Challenge(text, fromTemplate = false)
                }
                if (icon == null && text == null && !isEventPageText(hits) &&
                    (isBattleFrame(hits) || promptHit(hits) != null)) {
                    return EventView.InBattle
                }
            }
            delay(Tuning.pollMs.random().toLong())
        }
        return EventView.Unknown
    }

    /** 挑战只点菱形内部；模板框可能包含背景，OCR 框可能只是字的一部分。 */
    private suspend fun tapEventChallenge(view: EventView.Challenge, attempt: Int): Boolean {
        Regions.sync()
        val w = Regions.screenW
        val h = Regions.screenH
        val short = minOf(w, h)
        val x = view.rect.centerX()
        val y = view.rect.centerY()
        if (!Regions.isEventChallengeCenter(x, y, w, h)) return false
        // 重试在按钮上半部小幅换点，不向下碰体力/门票，也不向左碰底栏。
        val dx = (short * 0.012f).toInt()
        val dy = (short * 0.024f).toInt()
        val aimX = x + when (attempt % 3) { 2 -> dx; 0 -> -dx; else -> 0 }
        val aimY = y - if (attempt == 1 && view.fromTemplate) 0 else dy
        val jitter = (short * 0.004f).toInt().coerceAtLeast(2)
        val box = Rect(aimX - jitter, aimY - jitter, aimX + jitter + 1, aimY + jitter + 1)
        val (px, py) = Human.pointIn(box)
        // 不用 tapIn：如果浮窗挡住按钮，不能把点击悄悄移到按钮外面。
        val stroke = Rect(px - 4, py - 4, px + 5, py + 5)
        if (!Regions.forClick().contains(stroke) ||
            Capture.overlayRect?.let { Rect.intersects(it, stroke) } == true) {
            Logs.add("挑战落点被遮挡或超出可点击范围，请移开悬浮窗后重试")
            return false
        }
        val source = if (view.fromTemplate) "图标" else "文字"
        val ok = AutoAccessibilityService.click(px, py, Human.pressMs())
        Logs.add("挑战[$source] $px,$py ${if (ok) "已派发" else "手势未完成"}")
        return ok
    }

    /** 仍在活动页要连续两次确认再重试；无有效帧/无识别结果不能单独当作开战。 */
    private suspend fun waitAfterChallengeTap(timeoutMs: Long = 9_000): TapWait {
        val end = System.currentTimeMillis() + timeoutMs
        var onEvent = 0
        var offEvent = 0
        delay(850)
        while (running && System.currentTimeMillis() < end) {
            val hits = rawHits()
            if (hits.any { isProfileText(it.text) }) {
                closeProfileIfAny(hits)
                return TapWait.Dialog
            }
            if (isFiveTimesDialog(hits)) {
                closeFiveTimesDialog(hits)
                return TapWait.Dialog
            }
            val ready = findReadyButton(hits)
            if (ready != null && isLineupPrepScreen(hits)) {
                Logs.add("挑战点开后进入准备页")
                return TapWait.Ready(ready)
            }
            if (findEventChallenge() != null || findEventChallengeText(hits) != null || isEventPageText(hits)) {
                offEvent = 0
                if (++onEvent >= 2) return TapWait.StillOnEvent
            } else {
                onEvent = 0
                offEvent = if (hits.isEmpty()) 0 else offEvent + 1
                if (isBattleFrame(hits) || promptHit(hits) != null || offEvent >= 2) return TapWait.Gone
            }
            delay(1_250)
        }
        return TapWait.Timeout
    }

    /** 点“准备”，再判断是回到活动页、进了战斗，还是根本没动 */
    private suspend fun tapReadyAndWait(rect: Rect): PrepGone {
        Human.delay(Tuning.preChallenge(mode))
        tap(rect)
        return awaitPrepScreenGone(10_000)
    }

    /**
     * 等准备页消失。
     *
     * 不能只看“准备按钮没了”：有的加载页也会把按钮藏起来。
     * 所以优先看活动页的挑战按钮/文字有没有回来（MAIN），
     * 连续确认准备元素真的消失才算进战斗（LEFT）。
     */
    private suspend fun awaitPrepScreenGone(timeoutMs: Long): PrepGone {
        val start = System.currentTimeMillis()
        var lastOcr = 0L
        var ocrRuns = 0
        var quiet = 0
        var mainStrikes = 0
        while (running && System.currentTimeMillis() - start < timeoutMs) {
            delay(400)
            if (findEventChallenge() != null) return PrepGone.MAIN
            val now = System.currentTimeMillis()
            if (now - lastOcr < OCR_GAP_MS) continue
            lastOcr = now
            ocrRuns++
            val hits = runCatching { rawHits() }.getOrDefault(emptyList())
            if (hits.any { isProfileText(it.text) }) {
                closeProfileIfAny(hits)
                continue
            }
            if (isFiveTimesDialog(hits)) {
                closeFiveTimesDialog(hits)
                continue
            }
            // 准备页自己的字先判：活动页的“队伍预设/挑战”在这里也可能被 OCR 读到，
            // 不能因为看到这些字就误判成已经回到活动页。
            val ready = findReadyButton(hits)
            if (ready != null && isLineupPrepScreen(hits)) {
                quiet = 0
                mainStrikes = 0
                continue
            }
            if (findEventChallengeText(hits) != null || isEventPageText(hits)) {
                mainStrikes++
                if (mainStrikes >= 2) return PrepGone.MAIN
                continue
            }
            mainStrikes = 0
            if (ready == null) {
                if (++quiet >= 2) return PrepGone.LEFT
            } else {
                quiet = 0
            }
        }
        return PrepGone.STILL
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

    /** 活动只认热区内的完整“挑战”或相邻的两个单字，不能拿孤立的“战”定位。 */
    private fun findEventChallengeText(hits: List<Hit>): Rect? {
        Regions.sync()
        val w = Regions.screenW
        val h = Regions.screenH
        val short = minOf(w, h)
        val near = hits.filter {
            val r = it.rect
            Regions.isEventChallengeCenter(r.centerX(), r.centerY(), w, h) &&
                r.width() <= short * 0.16f && r.height() <= short * 0.17f
        }
        near.firstOrNull { it.text == "挑战" }?.let { return Rect(it.rect) }
        for (first in near.filter { it.text == "挑" }) {
            for (second in near.filter { it.text == "战" }) {
                val dx = second.rect.centerX() - first.rect.centerX()
                val dy = second.rect.centerY() - first.rect.centerY()
                val horizontal = dx > 0 && dx <= short * 0.075f && kotlin.math.abs(dy) <= short * 0.022f
                val vertical = dy > 0 && dy <= short * 0.075f && kotlin.math.abs(dx) <= short * 0.022f
                if (horizontal || vertical) return Rect(first.rect).apply { union(second.rect) }
            }
        }
        return null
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
        // 整块就带“挑战”的，直接用。
        // 必须限制在靠右的按钮上：有些活动页右下角同一行还有“协战 / 队伍预设 /
        // 式神录”，OCR 一旦把这些字和“挑战”并成一块，框的中心会落到左边，
        // 点下去正好压到式神录/纸人上。
        near.firstOrNull {
            val t = it.text.replace(" ", "")
            t.contains("挑战") && !t.contains("次数") && !t.contains("自动") &&
                !t.contains("协战") &&
                it.rect.centerX() > w * 0.82f &&
                it.rect.width() < w * 0.20f
        }?.let { return Rect(it.rect) }

        // 拆成单字的：把右下角相邻的“挑”“战”框并起来。
        // 必须排除“协战 / 备战 / 观战 / 挑战次数 / 自动挑战”，
        // 否则“协战”会和“挑战”并成一大块，按钮就永远认不出来。
        val parts = near.filter {
            val t = it.text.replace(" ", "")
            (t.contains("挑") || t.contains("战")) &&
                !t.contains("协") && !t.contains("备") && !t.contains("观") &&
                !t.contains("次数") && !t.contains("自动") &&
                t.length <= 2
        }.sortedBy { it.rect.centerX() }
        if (parts.isEmpty()) return null
        val groups = mutableListOf<Rect>()
        for (p in parts) {
            val last = groups.lastOrNull()
            if (last != null && closeEnough(last, p.rect, w, h)) last.union(p.rect)
            else groups.add(Rect(p.rect))
        }
        // 取最靠右、尺寸像按钮的那一组
        return groups.filter {
            it.width() < w * 0.18f && it.height() < h * 0.30f
        }.maxByOrNull { it.centerX() }
    }

    /** 两个字是不是紧挨着（竖排/横排都算），用来拼“挑战” */
    private fun closeEnough(a: Rect, b: Rect, w: Int, h: Int): Boolean {
        val padX = (w * 0.06f).toInt()
        val padY = (h * 0.08f).toInt()
        return a.left - padX <= b.right && b.left <= a.right + padX &&
            a.top - padY <= b.bottom && b.top <= a.bottom + padY
    }

    /**
     * 找阵容准备页右下角的“准备”大按钮。
     *
     * 用户截图里它只在右下（x≈0.91W, y≈0.87H），所以限定右下区域，
     * 避免把页面中间的“准备中/准备战斗”之类误当成按钮。
     */
    private fun findReadyButton(hits: List<Hit>): Rect? {
        val w = Regions.screenW
        val h = Regions.screenH
        return hits.filter {
            val t = it.text.replace(" ", "")
            t.contains("准备") && !t.contains("取消") &&
                it.rect.centerX() > w * 0.68f &&
                it.rect.centerY() > h * 0.50f &&
                it.rect.width() < w * 0.30f &&
                it.rect.height() < h * 0.20f
        }.maxByOrNull { it.rect.width().toLong() * it.rect.height() }?.rect
    }

    /**
     * 阵容准备页（点了活动页底栏「阵容」，或某些活动挑战后先弹出来的那屏）。
     *
     * 判据：右下有“准备”大按钮，并且页面上有“点击式神区域进行配置”这类
     * 只可能出现在编队页的字。活动页也有“队伍预设/加成”，所以不能拿它们当判据。
     */
    private fun isLineupPrepScreen(hits: List<Hit>): Boolean {
        if (hits.isEmpty()) return false
        if (findReadyButton(hits) == null) return false
        val texts = hits.map { it.text.replace(" ", "") }
        // 最强证据：编队页底部那句“点击式神区域进行配置”
        if (texts.any {
            it.contains("点击式神") || it.contains("式神区域") ||
                it.contains("进行配置") || it.contains("上阵") ||
                it.contains("配置阵容")
        }) {
            return true
        }
        // 兜底：有“准备”大按钮，同时没有战斗 HUD / 活动页 / 挑战按钮，
        // 也没有“点击屏幕继续”。避免底部提示被裁掉时认不出准备页。
        // 这里不再要求 !isPrepPage：编队页偶尔也会出现“倍率/剩余”字样，
        // 但“右下角准备大按钮 + 没有挑战按钮”已经足够具体。
        return !isBattleFrame(hits) &&
            !isEventPageText(hits) &&
            findEventChallengeText(hits) == null &&
            promptHit(hits) == null
    }

    /**
     * 五倍确认弹窗 / 五倍道具弹窗。
     *
     * 只认弹窗里的完整句子，绝不认活动页那个孤零零的「五倍」按钮，
     * 否则每次刷活动都会被判成弹窗，反而把正常流程按返回退掉。
     */
    private fun isFiveTimesDialog(hits: List<Hit>): Boolean {
        if (hits.isEmpty()) return false
        val texts = hits.map { it.text.replace(" ", "") }
        return texts.any { t ->
            t.contains("勾选后") || t.contains("每次挑战将消耗") ||
                t.contains("消耗此物")
            // **不能只认“结界卷轴/五倍”**：活动页奖励预览和结算奖励里
            // 都可能出现“结界卷轴·五倍（剩余420个）”，只凭道具名就按返回
            // 会把活动页/结算界面退掉。必须命中弹窗正文。
        }
    }

    /**
     * 关掉五倍弹窗：
     *   · 有「取消」就点取消（鬼兵演习那种勾玉确认框）；
     *   · 没有取消（罪狱试炼的五倍道具框）才按系统返回。
     *
     * 这里按返回是安全的：调用前已经用弹窗里的整句文字确认过，不是盲按。
     */
    private suspend fun closeFiveTimesDialog(hits: List<Hit>): Boolean {
        val w = Regions.screenW
        val h = Regions.screenH
        val cancel = hits.filter {
            val t = it.text.replace(" ", "")
            t.contains("取消") &&
                it.rect.centerX() > w * 0.28f && it.rect.centerX() < w * 0.72f &&
                it.rect.centerY() > h * 0.38f
        }.minByOrNull { it.rect.centerX() }?.rect
        if (cancel != null) {
            Logs.add("误触了五倍确认框，点“取消”关掉")
            Human.delay(300..650)
            Human.tapIn(cancel, Capture.overlayRect)
            delay(500)
            return true
        }
        Logs.add("误触了五倍道具框，按返回关掉")
        runCatching { AutoAccessibilityService.back() }
        delay(800)
        return true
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
     * 只看**每期都不会变的框架词**。底栏的“自动”在活动页也会出现，
     * 所以不能先用 isBattleFrame 排除。也不能把奖励里的“挑战券”当成活动页。
     * 活动名（契灵讨伐之类）每期都换，绝不能写进来，否则换一期就失效。
     *
     * 注意：调用点必须先确认是 EVENT 模式。「组队」「挑战」在御魂房间也有，
     * 但那边走的是另一条判断路径，不会走到这里。
     */
    private fun isEventPageText(hits: List<Hit>): Boolean {
        return hits.any {
            val t = it.text
            t.contains("奖励预览") || t.contains("必定双倍掉落") ||
                t.contains("次数奖励") || t.contains("讨伐次数") ||
                t.contains("队伍预设") || t.contains("牌札加成") ||
                (t.startsWith("剩余") && t.contains("次") && t.any(Char::isDigit))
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
        // 这里绝不再做“点完再补一下”：挑战/准备/结算按钮点下去，界面常常瞬间
        // 就切走了，120ms 后的补点会落到新界面上，实测误触过「阵容 / 五倍 / 自动 / 纸人」。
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
