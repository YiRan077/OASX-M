package com.yysauto.util

import android.util.Log

/**
 * 简易日志：内存环形缓冲 + 监听器（悬浮窗用它刷新）。
 */
object Logs {
    private const val TAG = "yysauto"
    private const val CAP = 120
    private val buf = ArrayDeque<String>()
    private val listeners = mutableListOf<(List<String>) -> Unit>()

    fun add(line: String) {
        Log.i(TAG, line)
        synchronized(buf) {
            buf.addLast(line)
            while (buf.size > CAP) buf.removeFirst()
            val snapshot = buf.toList()
            listeners.forEach { it(snapshot) }
        }
    }

    fun snapshot(): List<String> = synchronized(buf) { buf.toList() }

    fun clear() = synchronized(buf) { buf.clear() }

    fun listen(l: (List<String>) -> Unit) {
        synchronized(buf) { listeners += l }
    }

    fun unlisten(l: (List<String>) -> Unit) {
        synchronized(buf) { listeners -= l }
    }
}
