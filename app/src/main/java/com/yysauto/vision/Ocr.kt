package com.yysauto.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.tasks.await

/** 一条识别结果，坐标已还原到真实屏幕 */
data class Hit(val text: String, val rect: Rect)

/**
 * 离线中文 OCR（ML Kit 内置模型）。只用来找按钮文字，找不到就退回到上次位置。
 */
object Ocr {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 识别并返回文字块。scale 为采集图相对真实屏幕的比例。
     */
    suspend fun scan(bmp: Bitmap, scale: Float): List<Hit> {
        val inv = if (scale <= 0f) 1f else 1f / scale
        val text = runCatching { recognizer.process(InputImage.fromBitmap(bmp, 0)).await() }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<Hit>(24)
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                if (r.width() < 12 || r.height() < 10) continue
                val label = line.text.replace(" ", "").replace("\n", "").trim()
                if (label.isEmpty()) continue
                out += Hit(
                    label,
                    Rect(
                        (r.left * inv).toInt(),
                        (r.top * inv).toInt(),
                        (r.right * inv).toInt(),
                        (r.bottom * inv).toInt()
                    )
                )
            }
        }
        return out
    }

    fun close() {
        runCatching { recognizer.close() }
    }
}
