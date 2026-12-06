package com.yysauto.capture

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer

/**
 * 录屏取帧。内部按长边缩放，减少 OCR 开销；点击坐标会按 scale 还原。
 */
class ScreenGrabber {

    @Volatile
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var dpi: Int = 320

    @Volatile
    var width: Int = 0
        private set

    @Volatile
    var height: Int = 0
        private set

    /** 采集图相对真实屏幕的缩放比（真实 = 采集 / scale） */
    @Volatile
    var scale: Float = 1f
        private set

    fun start(projection: MediaProjection, realW: Int, realH: Int, dpi: Int) {
        stop()

        val (capW, capH) = targetSize(realW, realH)
        applySize(realW, capW, capH)

        val t = HandlerThread("grabber").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h

        val r = newReader(capW, capH, h)
        reader = r

        display = projection.createVirtualDisplay(
            "yys-capture",
            capW, capH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, h
        )
        this.dpi = dpi
    }

    /**
     * 横竖屏切换：Android 15 不允许在同一个 MediaProjection 上再建一次虚拟屏，
     * 只能改尺寸 + 换 surface。
     */
    fun resize(realW: Int, realH: Int) {
        val d = display ?: return
        val h = handler ?: return
        val (capW, capH) = targetSize(realW, realH)
        applySize(realW, capW, capH)

        val old = reader
        val r = newReader(capW, capH, h)
        reader = r
        latest = null
        runCatching { d.setSurface(r.surface) }
        runCatching { d.resize(capW, capH, dpi) }
        runCatching { old?.close() }
    }

    private fun targetSize(realW: Int, realH: Int): Pair<Int, Int> {
        val longSide = maxOf(realW, realH)
        val s = if (longSide > MAX_SIDE) MAX_SIDE.toFloat() / longSide else 1f
        return (realW * s).toInt().coerceAtLeast(2) to (realH * s).toInt().coerceAtLeast(2)
    }

    private fun applySize(realW: Int, capW: Int, capH: Int) {
        scale = capW.toFloat() / realW
        width = capW
        height = capH
    }

    private fun newReader(capW: Int, capH: Int, h: Handler): ImageReader {
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ ir ->
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                img.use { latest = toBitmap(it) }
            } catch (_: Throwable) {
            }
        }, h)
        return r
    }

    @Volatile
    var latest: Bitmap? = null

    private fun toBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer: ByteBuffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val bmp = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        bmp.copyPixelsFromBuffer(buffer)
        return if (rowPadding == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, image.width, image.height)
    }

    /** 取当前帧（已缩放到 OCR 尺寸）；共享对象，不要 recycle */
    fun grab(): Bitmap? = latest

    fun stop() {
        runCatching { display?.release() }
        display = null
        runCatching { reader?.close() }
        reader = null
        thread?.quitSafely()
        thread = null
        handler = null
        latest = null
    }

    companion object {
        /** OCR 输入长边上限 */
        const val MAX_SIDE = 1280
    }
}
