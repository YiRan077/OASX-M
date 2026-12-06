package com.yysauto.util

import android.content.Context
import android.content.SharedPreferences
import com.yysauto.core.Rhythm

/**
 * 只保留最少的设置：上次用的模式、上次输入的次数。
 */
object Prefs {
    private const val FILE = "yys_auto"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var Context.mode: String
        get() = sp(this).getString("mode", Mode.DEFAULT) ?: Mode.DEFAULT
        set(v) = sp(this).edit().putString("mode", v).apply()

    var Context.count: Int
        get() = sp(this).getInt("count", 30)
        set(v) = sp(this).edit().putInt("count", v).apply()

    var Context.debugOverlay: Boolean
        get() = sp(this).getBoolean("debug", true)
        set(v) = sp(this).edit().putBoolean("debug", v).apply()

    /** 白天模式（false = 黑夜，默认） */
    var Context.light: Boolean
        get() = sp(this).getBoolean("light", false)
        set(v) = sp(this).edit().putBoolean("light", v).apply()

    /**
     * 节奏设置。逐项存（缺哪项就用默认值），
     * 这样以后加减参数不会把用户已经调好的东西读坏。
     */
    var Context.rhythm: Rhythm
        get() = sp(this).let { p ->
            val d = Rhythm.DEFAULT
            Rhythm(
                preMin = p.getInt("r_pre_lo", d.preMin),
                preMax = p.getInt("r_pre_hi", d.preMax),
                winMin = p.getInt("r_win_lo", d.winMin),
                winMax = p.getInt("r_win_hi", d.winMax),
                settleMin = p.getInt("r_set_lo", d.settleMin),
                settleMax = p.getInt("r_set_hi", d.settleMax),
                captainRestMin = p.getInt("r_crest_lo", d.captainRestMin),
                captainRestMax = p.getInt("r_crest_hi", d.captainRestMax),
                restEveryMin = p.getInt("r_every_lo", d.restEveryMin),
                restEveryMax = p.getInt("r_every_hi", d.restEveryMax),
                restMin = p.getInt("r_rest_lo", d.restMin),
                restMax = p.getInt("r_rest_hi", d.restMax)
            )
        }
        set(r) = sp(this).edit()
            .putInt("r_pre_lo", r.preMin).putInt("r_pre_hi", r.preMax)
            .putInt("r_win_lo", r.winMin).putInt("r_win_hi", r.winMax)
            .putInt("r_set_lo", r.settleMin).putInt("r_set_hi", r.settleMax)
            .putInt("r_crest_lo", r.captainRestMin).putInt("r_crest_hi", r.captainRestMax)
            .putInt("r_every_lo", r.restEveryMin).putInt("r_every_hi", r.restEveryMax)
            .putInt("r_rest_lo", r.restMin).putInt("r_rest_hi", r.restMax)
            .apply()
}

object Mode {
    const val EVENT = "event"
    const val OROCHI_CAPTAIN = "orochi_captain"
    const val OROCHI_MEMBER = "orochi_member"
    const val DEFAULT = EVENT

    fun label(mode: String): String = when (mode) {
        EVENT -> "当期爬塔"
        OROCHI_CAPTAIN -> "御魂·队长"
        OROCHI_MEMBER -> "御魂·队员"
        else -> "未知"
    }
}
