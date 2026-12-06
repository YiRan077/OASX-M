package com.yysauto.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import com.yysauto.MainActivity
import com.yysauto.R
import com.yysauto.capture.ScreenGrabber
import com.yysauto.util.Logs

/**
 * 录屏前台服务：持有 MediaProjection 与取帧器。
 * Android 14+ 必须先 startForeground(type=mediaProjection) 再 getMediaProjection。
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) {
            // 被系统重启时授权令牌已经失效，只能请用户重新点一次
            runCatching { startAsForeground() }
            Logs.add("录屏会话已失效，请重新点“开始”")
            stopSelf()
            return START_NOT_STICKY
        }

        startAsForeground()

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull()
        if (mp == null) {
            Logs.add("获取录屏会话失败，请重新授权")
            stopSelf()
            return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Logs.add("录屏已停止")
                stopSelf()
            }
        }, null)

        val (w, h, dpi) = screenMetrics()
        com.yysauto.core.Regions.update(w, h)
        Capture.grabber.start(mp, w, h, dpi)
        Capture.running = true
        keepAwake()
        Logs.add("录屏已开启 ${w}x${h}")
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (projection == null) return
        // 转屏只能改虚拟屏尺寸，同一个 MediaProjection 不能重复 createVirtualDisplay
        val (w, h, _) = screenMetrics()
        com.yysauto.core.Regions.update(w, h)
        Capture.grabber.resize(w, h)
        Logs.add("屏幕方向变化，重新取帧 ${w}x${h}")
    }

    private fun screenMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        if (dm.widthPixels == 0 || dm.heightPixels == 0) {
            val m = resources.displayMetrics
            return Triple(m.widthPixels, m.heightPixels, m.densityDpi)
        }
        return Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
    }

    private fun keepAwake() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            "yysauto:screen"
        ).apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "运行状态", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("正在识别画面")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    override fun onDestroy() {
        Capture.running = false
        runCatching { projection?.stop() }
        projection = null
        Capture.grabber.stop()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.yysauto.stop"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "yys_run"
        private const val NOTIF_ID = 11

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java)
                .putExtra(EXTRA_CODE, code)
                .putExtra(EXTRA_DATA, data)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}

/** 全局取帧句柄 */
object Capture {
    val grabber = ScreenGrabber()

    @Volatile
    var running: Boolean = false

    @Volatile
    var overlayRect: android.graphics.Rect? = null
}

