package com.yysauto.ui

import android.content.Context
import android.util.TypedValue

/** 从当前主题里取颜色（白天/黑夜各一套，定义在 values/themes.xml） */
object Palette {

    fun of(ctx: Context, attr: Int): Int {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) ctx.resources.getColor(tv.resourceId, ctx.theme)
            else tv.data
        } else {
            0xFF888888.toInt()
        }
    }
}
