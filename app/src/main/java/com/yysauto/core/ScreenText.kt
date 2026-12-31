package com.yysauto.core

/** “自动”也印在挑战入口的底栏上，不能凭它确认单刷开战。 */
internal fun isBattleHudText(label: String, allowBareAuto: Boolean): Boolean {
    val text = label.replace(" ", "")
    return (allowBareAuto && text == "自动") || text.contains("倍速") ||
        text.contains("妖术") || text.contains("自动战斗") || text.contains("鬼火")
}

/** 活动和御魂单刷入口的正向标识；不拿结算奖励里的“挑战券”当入口。 */
internal fun isChallengePageText(label: String): Boolean {
    val text = label.replace(" ", "")
    return listOf("奖励预览", "掉落预览", "必定双倍掉落", "次数奖励", "讨伐次数",
        "队伍预设", "牌札加成").any { text.contains(it) } ||
        (text.contains("掉落") && text.contains("御魂")) ||
        (text.startsWith("剩余") && text.contains("次") && text.any(Char::isDigit))
}
