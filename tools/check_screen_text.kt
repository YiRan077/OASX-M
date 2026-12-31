package com.yysauto.core

/** Run with ScreenText.kt on a JVM; these cases don't depend on Android or OCR. */
fun main() {
    check(!isBattleHudText("自动", allowBareAuto = false))
    check(isBattleHudText("自动", allowBareAuto = true))
    for (label in listOf("自动战斗", "2倍速", "妖术", "鬼火")) {
        check(isBattleHudText(label, allowBareAuto = false)) { label }
    }
    for (label in listOf("掉落预览", "掉落4-6星御魂", "奖励预览", "必定双倍掉落", "剩余2008次")) {
        check(isChallengePageText(label)) { label }
    }
    for (label in listOf("御魂", "挑战券×6", "点击屏幕继续", "自动")) {
        check(!isChallengePageText(label)) { label }
    }
    println("Screen text regression: PASS")
}
